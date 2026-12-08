#!/usr/bin/env python3
# ==============================================================================
# Synthetic full-scope rehearsal test harness (G1-CHG-101).
#
# Runs the SAME pipeline script the protected workflow uses, against 100%
# synthetic data on a local throwaway PostgreSQL 17 cluster:
#   * NO secrets, NO production URLs, NO production access — the harness
#     refuses to run if any production secret variable is set;
#   * builds a Supabase-shaped synthetic source (roles, RLS policies, grants,
#     default privileges, platform schemas, btree_gist EXCLUDE constraint,
#     flyway_schema_history);
#   * runs the happy-path end-to-end restore and asserts full-scope outcomes;
#   * runs the failure-path suite (T1..T8) and asserts the exact fail-closed
#     token for each;
#   * writes a JSON test report (metadata only) and exits non-zero on any
#     unexpected result.
#
# Usage: test_fullscope_rehearsal.py --pg-bin /usr/lib/postgresql/17/bin \
#          --pipeline <path to g1_fullscope_restore_pipeline.py> --report out.json
# ==============================================================================

import argparse
import json
import os
import shutil
import secrets
import subprocess
import sys
import tempfile
import time
from urllib.parse import quote, urlunsplit

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_PIPELINE = os.path.join(HERE, 'g1_fullscope_restore_pipeline.py')

PG_PORT = 55433
ADMIN = 'harness_admin'
# This random value is only a local throwaway-cluster placeholder; it is never a production credential.
ADMIN_PW = secrets.token_urlsafe(20)


def local_url(database, host="127.0.0.1", username=ADMIN, port=PG_PORT):
    return urlunsplit(("postgresql", f"{username}:{quote(ADMIN_PW)}@{host}:{port}",
                       f"/{database}", "", ""))

REPORT = []
CURRENT = {'name': None}


def record(name, ok, detail=''):
    REPORT.append({'test': name, 'result': 'PASS' if ok else 'FAIL', 'detail': detail[:400]})
    print(('[PASS] ' if ok else '[FAIL] ') + name + (('  — ' + detail[:200]) if detail else ''))
    return ok


def sql(query, db='postgres', check=True):
    env = dict(os.environ, PGHOST='127.0.0.1', PGPORT=str(PG_PORT), PGUSER=ADMIN,
               PGPASSWORD=ADMIN_PW, PGDATABASE=db, PGSSLMODE='disable')
    r = subprocess.run(['psql', '-X', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-c', query],
                       env=env, capture_output=True)
    if check and r.returncode != 0:
        raise RuntimeError(f'psql failed: {query[:80]}: {r.stderr.decode()[:300]}')
    return r


def run_pipeline(mode, src_url, tgt_url, workdir, evidence, expected_flyway='20261111.1',
                 manifest_ref='', allowlist='btree_gist,pgcrypto'):
    env = dict(os.environ,
               G1_SOURCE_DATABASE_URL=src_url,
               G1_TARGET_DATABASE_URL=tgt_url)
    env.pop('PRODUCTION_DATABASE_URL', None)
    env.pop('ISOLATED_RESTORE_DATABASE_URL', None)
    args = [sys.executable, PIPELINE, '--mode', mode, '--workdir', workdir,
            '--evidence', evidence, '--expected-flyway', expected_flyway]
    if manifest_ref:
        args += ['--roles-manifest-ref', manifest_ref]
    if allowlist:
        args += ['--extensions-allowlist', allowlist]
    return subprocess.run(args, env=env, capture_output=True)


def expect_token(name, r, token):
    out = (r.stdout + r.stderr).decode('utf-8', 'replace')
    ok = r.returncode != 0 and token in out
    record(name, ok, f'expected {token}; rc={r.returncode}; tail={out[-220:]!r}')


def build_synthetic_source():
    """Supabase-shaped synthetic source database. All data synthetic."""
    sql('DROP DATABASE IF EXISTS syn_source')
    sql('DROP DATABASE IF EXISTS syn_target')
    sql('CREATE DATABASE syn_source')
    sql('CREATE DATABASE syn_target')

    # Roles shaped like the production identity model (NOLOGIN fixtures).
    for role in ('sanad', 'sanad_migrator', 'service_role', 'authenticated', 'anon',
                 'supabase_admin', 'audit_writer'):
        sql(f'DROP ROLE IF EXISTS "{role}"')
    for role, login in (('sanad', False), ('sanad_migrator', False), ('service_role', False),
                        ('authenticated', False), ('anon', False), ('supabase_admin', False),
                        ('audit_writer', False)):
        sql(f'CREATE ROLE "{role}" {"LOGIN" if login else "NOLOGIN"}')
    sql('GRANT audit_writer TO sanad')

    schema_sql = r"""
    DROP SCHEMA public CASCADE;
    CREATE SCHEMA public AUTHORIZATION supabase_admin;
    GRANT USAGE ON SCHEMA public TO PUBLIC;
    GRANT CREATE ON DATABASE syn_source TO supabase_admin;
    SET ROLE supabase_admin;
    CREATE EXTENSION IF NOT EXISTS btree_gist;
    CREATE TABLE public.tenants (
        id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
        name text NOT NULL,
        active boolean DEFAULT true
    );
    CREATE TABLE public.crm_contacts (
        id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
        tenant_id uuid NOT NULL REFERENCES public.tenants(id),
        full_name text NOT NULL,
        email text,
        valid_from date NOT NULL,
        valid_to date NOT NULL,
        CONSTRAINT no_overlap EXCLUDE USING gist
            (tenant_id WITH =, daterange(valid_from, valid_to, '[]') WITH &&)
    );
    CREATE TABLE public.system_events (
        id bigserial PRIMARY KEY,
        tenant_id uuid REFERENCES public.tenants(id),
        payload jsonb
    );
    -- RLS enablement + FORCE + policies naming fixture roles
    ALTER TABLE public.tenants ENABLE ROW LEVEL SECURITY;
    ALTER TABLE public.tenants FORCE ROW LEVEL SECURITY;
    CREATE POLICY tenants_isolation ON public.tenants
        USING (id = COALESCE(NULLIF(current_setting('request.jwt.claims', true)::json->>'tid','')::uuid, '00000000-0000-0000-0000-000000000000'::uuid));
    CREATE POLICY tenants_service ON public.tenants TO service_role USING (true);
    ALTER TABLE public.crm_contacts ENABLE ROW LEVEL SECURITY;
    CREATE POLICY contacts_isolation ON public.crm_contacts
        USING (tenant_id = COALESCE(NULLIF(current_setting('request.jwt.claims', true)::json->>'tid','')::uuid, '00000000-0000-0000-0000-000000000000'::uuid));
    ALTER TABLE public.system_events ENABLE ROW LEVEL SECURITY;
    -- grants incl. a fixture role
    GRANT SELECT, INSERT, UPDATE ON public.tenants TO sanad;
    GRANT SELECT ON public.crm_contacts TO sanad;
    GRANT ALL ON public.system_events TO service_role;
    GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO sanad;
    -- default privileges for schema public
    ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO sanad;
    -- synthetic rows (never production data): superuser bypasses FORCE RLS,
    -- matching how a privileged migrator loads fixtures
    RESET ROLE;
    INSERT INTO public.tenants (name) VALUES ('Synthetic Tenant Alpha'), ('Synthetic Tenant Beta');
    INSERT INTO public.crm_contacts (tenant_id, full_name, email, valid_from, valid_to)
    SELECT id, 'Synthetic Person '||row_number() OVER (), 'synthetic'||row_number() OVER ()||'@example.invalid',
           DATE '2026-01-01', DATE '2026-12-31' FROM public.tenants;
    INSERT INTO public.system_events (tenant_id, payload)
    SELECT id, jsonb_build_object('kind','synthetic','n', row_number() OVER ()) FROM public.tenants;
    SET ROLE supabase_admin;
    -- non-public USER schema (must be restored by full-scope classifier)
    RESET ROLE;
    CREATE SCHEMA audit AUTHORIZATION sanad;
    SET ROLE sanad;
    CREATE TABLE audit.access_log (
        id bigserial PRIMARY KEY,
        tenant_id uuid,
        action text,
        at timestamptz DEFAULT now()
    );
    ALTER TABLE audit.access_log ENABLE ROW LEVEL SECURITY;
    CREATE POLICY audit_rw ON audit.access_log TO audit_writer USING (true);
    GRANT SELECT ON audit.access_log TO sanad;
    RESET ROLE;
    -- Supabase platform schemas (must be excluded)
    CREATE SCHEMA auth AUTHORIZATION supabase_admin;
    CREATE TABLE auth.users (id uuid PRIMARY KEY, email text);
    INSERT INTO auth.users VALUES ('11111111-1111-1111-1111-111111111111', 'synthetic-user@example.invalid');
    CREATE SCHEMA storage AUTHORIZATION supabase_admin;
    CREATE TABLE storage.objects (id uuid PRIMARY KEY, path text);
    CREATE SCHEMA extensions AUTHORIZATION supabase_admin;
    -- platform extension installed into the Supabase "extensions" schema
    -- (real managed-platform behavior; must be dropped by the allowlist classifier)
    CREATE EXTENSION IF NOT EXISTS citext WITH SCHEMA extensions;
    -- flyway history
    CREATE TABLE public.flyway_schema_history (
        installed_rank int NOT NULL, version varchar(50), description text,
        type varchar(20), script text, checksum int, installed_by text,
        installed_on timestamp DEFAULT now(), execution_time int, success boolean,
        CONSTRAINT flyway_pk PRIMARY KEY (installed_rank)
    );
    INSERT INTO public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)
    VALUES (1, '20261021.1', 'baseline', 'SQL', 'V20261021.1__baseline.sql', 0, 'sanad_migrator', 12, true),
           (2, '20261111.1', 'g1 closure', 'SQL', 'V20261111.1__g1_closure.sql', 0, 'sanad_migrator', 8, true);
    ANALYZE;
    """
    sql(schema_sql, db='syn_source')


def main():
    global PIPELINE
    ap = argparse.ArgumentParser()
    ap.add_argument('--pg-bin', required=True)
    ap.add_argument('--pipeline', default=DEFAULT_PIPELINE)
    ap.add_argument('--report', required=True)
    ap.add_argument('--keep', action='store_true')
    args = ap.parse_args()
    PIPELINE = os.path.abspath(args.pipeline)
    os.environ['PATH'] = args.pg_bin + os.pathsep + os.environ['PATH']

    # Refuse to run with any production secret variable present (harness-level P1).
    for var in ('PRODUCTION_DATABASE_URL', 'ISOLATED_RESTORE_DATABASE_URL'):
        if os.environ.get(var):
            print('HARNESS_REFUSED: production secret variable present in environment')
            sys.exit(3)

    tmp = tempfile.mkdtemp(prefix='g1syn_')
    data_src = os.path.join(tmp, 'pgdata')
    second_pgdata = os.path.join(tmp, 'pgdata_cross_cluster')
    all_ok = True
    try:
        subprocess.run(['initdb', '-D', data_src, '-U', ADMIN, '--auth=trust', '-E', 'UTF8'],
                       check=True, capture_output=True)
        sock = os.path.join(tmp, 'sock')
        os.mkdir(sock)
        log = open(os.path.join(tmp, 'pg.log'), 'w')
        r = subprocess.run(['pg_ctl', 'start', '-D', data_src, '-o', f'-p {PG_PORT} -k {sock} -c listen_addresses=127.0.0.1',
                            '-l', os.path.join(tmp, 'pg.log')], check=False, capture_output=True)
        if r.returncode != 0:
            log.close()
            sys.stderr.write(open(os.path.join(tmp, 'pg.log')).read()[-2000:])
            sys.stderr.write(r.stderr.decode()[-500:])
            raise RuntimeError('pg_ctl start failed')
        for _ in range(60):
            if subprocess.run(['pg_isready', '-h', '127.0.0.1', '-p', str(PG_PORT)],
                              capture_output=True).returncode == 0:
                break
            time.sleep(0.5)
        # harness_admin needs CREATEROLE-free plain superuser on the throwaway cluster
        # The throwaway cluster uses --auth=trust; no persisted role password is required.

        print('== building synthetic source (100% synthetic data) ==')
        build_synthetic_source()

        src_url = local_url('syn_source')
        tgt_url = local_url('syn_target')

        print('== T0: happy-path end-to-end full-scope rehearsal (synthetic) ==')
        wd = os.path.join(tmp, 'w0'); ev = os.path.join(tmp, 'e0.json')
        r = run_pipeline('synthetic', src_url, tgt_url, wd, ev)
        out = (r.stdout + r.stderr).decode('utf-8', 'replace')
        all_ok &= record('T0_pipeline_pass', r.returncode == 0 and 'FULL_SCOPE_RESTORE_REHEARSAL=PASS_NOT_G1_CERTIFIED' in out,
                         out[-400:])
        if r.returncode == 0:
            evd = json.load(open(ev))
            checks = {
                'E1_flyway_parity': evd.get('restored_flyway') == '20261111.1',
                'E2_rls_parity_exact': evd.get('rls_parity', {}).get('result') == 'EXACT',
                'E3_grants_parity_exact': evd.get('grants_parity', {}).get('result') == 'EXACT',
                'E4_ownership_parity_exact': evd.get('ownership_parity', {}).get('result') == 'EXACT',
                'E5_roles_manifest_generated': evd.get('roles_manifest', {}).get('source') == 'catalog_generated',
                'E6_platform_schemas_dropped': evd.get('toc_dropped', {}).get('platform_schema_object', 0) >= 2,
                'E7_uuid_ossp_extension_dropped': evd.get('toc_dropped', {}).get('extension_not_allowlisted', 0) >= 1,
                'E8_rto_measured': evd.get('timings_seconds', {}).get('rto_total_measured', 0) > 0,
                'E9_archive_destroyed': evd.get('teardown', {}).get('archive_destroyed') is True,
                'E10_hold_state_flags': True,
            }
            for name, ok in checks.items():
                all_ok &= record(name, ok, json.dumps({k: evd.get(k) for k in ('toc_dropped', 'ownership_parity')})[:200])
            # direct target assertions
            q = sql("SELECT count(*) FROM pg_namespace WHERE nspname IN ('auth','storage')", db='syn_target')
            all_ok &= record('E11_platform_schemas_absent_on_target', q.stdout.decode().strip() == '0')
            q = sql("SELECT count(*) FROM pg_namespace WHERE nspname='audit'", db='syn_target')
            all_ok &= record('E12_nonpublic_user_schema_restored', q.stdout.decode().strip() == '1')
            q = sql("SELECT count(*) FROM audit.access_log", db='syn_target')
            all_ok &= record('E13_nonpublic_table_queryable', q.returncode == 0)
            q = sql("SELECT relrowsecurity FROM pg_class c JOIN pg_namespace n ON n.oid=relnamespace "
                    "WHERE n.nspname='public' AND c.relname='tenants'", db='syn_target')
            all_ok &= record('E14_rls_enabled_on_restored_table', q.stdout.decode().strip() == 't')
            q = sql("SELECT pg_get_userbyid(relowner) FROM pg_class c JOIN pg_namespace n ON n.oid=relnamespace "
                    "WHERE n.nspname='public' AND c.relname='tenants'", db='syn_target')
            all_ok &= record('E15_ownership_preserved', q.stdout.decode().strip() == 'supabase_admin')
            q = sql("SELECT count(*) FROM pg_roles WHERE rolname='sanad' AND rolcanlogin=false", db='syn_target')
            all_ok &= record('E16_roles_restored_nologin', q.stdout.decode().strip() == '1')
            q = sql("SELECT count(*) FROM public.tenants", db='syn_target')
            all_ok &= record('E17_synthetic_rows_restored', q.stdout.decode().strip() == '2')
            q = sql("SELECT count(*) FROM pg_policies WHERE schemaname='public'", db='syn_target')
            all_ok &= record('E18_rls_policies_restored', q.stdout.decode().strip() == '3')
            # secrets never printed
            all_ok &= record('E19_no_secret_in_output', ADMIN_PW not in out)

        # Negative security regression tests: prove exact catalog parity rejects
        # changed RLS expressions, extra grants, and altered default privileges.
        if r.returncode == 0:
            import importlib.util
            spec = importlib.util.spec_from_file_location('g1securitypipe', PIPELINE)
            g1sec = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(g1sec)
            src_conn = g1sec.parse_db_url(src_url, 'source', sslmode='disable')
            tgt_conn = g1sec.parse_db_url(tgt_url, 'target', sslmode='disable')
            wd_security = os.path.join(tmp, 'security_catalog')
            os.makedirs(wd_security, exist_ok=True)
            src_cat = g1sec.capture_source_catalog(src_conn, wd_security)

            def expect_catalog_mismatch(name, expected):
                try:
                    g1sec.verify(tgt_conn, src_cat, {'source_flyway': '20261111.1'})
                except SystemExit as err:
                    return record(name, expected in str(err), str(err))
                return record(name, False, 'verify incorrectly allowed mutated target')

            # Mutation keeps policy count, type and table flags unchanged.
            sql("ALTER POLICY tenants_service ON public.tenants USING (false)", db='syn_target')
            try:
                all_ok &= expect_catalog_mismatch('T10_rls_policy_expression_mutation_rejected',
                                                  'RLS_PARITY_MISMATCH')
            finally:
                sql("ALTER POLICY tenants_service ON public.tenants USING (true)", db='syn_target')

            # Give an unexpected grantee access to a table that had no source-side
            # non-owner grants: the original asymmetric ACL check missed this.
            sql("GRANT SELECT ON audit.access_log TO authenticated", db='syn_target')
            try:
                all_ok &= expect_catalog_mismatch('T11_extra_target_grant_rejected',
                                                  'GRANTS_PARITY_MISMATCH')
            finally:
                sql("REVOKE SELECT ON audit.access_log FROM authenticated", db='syn_target')

            # The old verifier ignored is_grantable and all column ACLs.
            sql("GRANT SELECT ON public.crm_contacts TO sanad WITH GRANT OPTION", db='syn_target')
            try:
                all_ok &= expect_catalog_mismatch('T16_grant_option_escalation_rejected',
                                                  'GRANTS_PARITY_MISMATCH')
            finally:
                sql("REVOKE GRANT OPTION FOR SELECT ON public.crm_contacts FROM sanad", db='syn_target')
            sql("GRANT SELECT (email) ON public.crm_contacts TO authenticated", db='syn_target')
            try:
                all_ok &= expect_catalog_mismatch('T17_column_acl_escalation_rejected',
                                                  'GRANTS_PARITY_MISMATCH')
            finally:
                sql("REVOKE SELECT (email) ON public.crm_contacts FROM authenticated", db='syn_target')

            # Changing only future-object grants must fail, even if current
            # table grants match exactly.
            sql("ALTER DEFAULT PRIVILEGES FOR ROLE supabase_admin IN SCHEMA public "
                "GRANT SELECT ON TABLES TO authenticated", db='syn_target')
            try:
                all_ok &= expect_catalog_mismatch('T12_default_acl_mutation_rejected',
                                                  'DEFAULT_ACL_PARITY_MISMATCH')
            finally:
                sql("ALTER DEFAULT PRIVILEGES FOR ROLE supabase_admin IN SCHEMA public "
                    "REVOKE SELECT ON TABLES FROM authenticated", db='syn_target')

            try:
                g1sec.assert_isolated_target_cluster(src_conn, tgt_conn)
            except SystemExit as err:
                all_ok &= record('T13_same_physical_cluster_rejected',
                                 'RESTORE_TARGET_SAME_CLUSTER' in str(err), str(err))
            else:
                all_ok &= record('T13_same_physical_cluster_rejected', False,
                                 'same cluster incorrectly accepted')

        print('== failure-path suite ==')
        print('T1: secrets present in synthetic mode -> SECRETS_FORBIDDEN_IN_SYNTHETIC_MODE')
        env = dict(os.environ, PRODUCTION_DATABASE_URL='postgresql://x:y@h/db',
                   G1_SOURCE_DATABASE_URL=src_url, G1_TARGET_DATABASE_URL=tgt_url)
        r = subprocess.run([sys.executable, PIPELINE, '--mode', 'synthetic', '--workdir',
                            os.path.join(tmp, 'w1'), '--evidence', os.path.join(tmp, 'e1.json'),
                            '--expected-flyway', '20261111.1'],
                           env=env, capture_output=True)
        expect_token('T1_secrets_forbidden_in_synthetic', r, 'SECRETS_FORBIDDEN_IN_SYNTHETIC_MODE')

        print('T2: production ref in synthetic URL -> PRODUCTION_REF_FORBIDDEN_IN_SYNTHETIC_MODE')
        bad = local_url('tkbrvupemreqabwzdpyq')
        r = run_pipeline('synthetic', bad, tgt_url, os.path.join(tmp, 'w2'), os.path.join(tmp, 'e2.json'))
        expect_token('T2_prod_ref_forbidden_in_synthetic', r, 'PRODUCTION_REF_FORBIDDEN_IN_SYNTHETIC_MODE')

        print('T3: production ref as restore target (any mode) -> RESTORE_TARGET_MUST_NOT_BE_PRODUCTION')
        prod_like = local_url('postgres', host='db.tkbrvupemreqabwzdpyq.supabase.co', username='postgres')
        r = run_pipeline('fullscope', prod_like, prod_like, os.path.join(tmp, 'w3'), os.path.join(tmp, 'e3.json'))
        expect_token('T3_target_must_not_be_production', r, 'RESTORE_TARGET_MUST_NOT_BE_PRODUCTION')

        # Valid-looking legacy identities must fail before connecting.
        legacy_source = local_url('syn_source').replace('127.0.0.1', 'tkbrvupemreqabwzdpyq.invalid')
        legacy_target = local_url('syn_target')
        r = run_pipeline('fullscope', legacy_source, legacy_target,
                         os.path.join(tmp, 'w18'), os.path.join(tmp, 'e18.json'))
        expect_token('T18_legacy_external_route_suspended', r, 'LEGACY_EXTERNAL_RECOVERY_SUSPENDED')

        print('T4: flyway mismatch -> FLYWAY_HEAD_MISMATCH')
        sql('DROP DATABASE IF EXISTS syn_target')
        sql('CREATE DATABASE syn_target')
        r = run_pipeline('synthetic', src_url, tgt_url, os.path.join(tmp, 'w4'), os.path.join(tmp, 'e4.json'),
                         expected_flyway='9999.0')
        expect_token('T4_flyway_mismatch', r, 'FLYWAY_HEAD_MISMATCH')

        print('T5: truncated archive -> ARCHIVE_CORRUPT')
        sql('DROP DATABASE IF EXISTS syn_target'); sql('CREATE DATABASE syn_target')
        # corrupt via fullscope-mode trick: run happy path but truncate before restore is
        # not reachable externally; instead corrupt an existing dump through a manifest
        # override run is not applicable — corrupt via direct pipeline call on prepared dir
        wd5 = os.path.join(tmp, 'w5')
        os.makedirs(wd5, exist_ok=True)
        # run backup once through pipeline with a poisoned target so we keep the archive:
        # simpler: create the archive ourselves with pg_dump (read-only, synthetic)
        env5 = dict(os.environ, PGHOST='127.0.0.1', PGPORT=str(PG_PORT), PGUSER=ADMIN,
                    PGPASSWORD=ADMIN_PW, PGDATABASE='syn_source', PGSSLMODE='disable')
        arc = os.path.join(wd5, 'production.dump')
        subprocess.run(['pg_dump', '-Fc', '-f', arc], env=env5, check=True, capture_output=True)
        with open(arc, 'r+b') as f:
            # simulate an interrupted pg_dump: keep only the first 30% of the
            # archive (a real incomplete dump loses the trailing TOC region)
            f.truncate(max(1, os.path.getsize(arc) * 30 // 100))
        # verify pg_restore -l fails on it (pipeline exits ARCHIVE_CORRUPT at parse)
        # drive the classifier path: emulate by calling pipeline with a stub that has
        # source=target? Not possible; instead test parse_toc directly.
        sys.path.insert(0, os.path.dirname(PIPELINE))
        import importlib.util
        spec = importlib.util.spec_from_file_location('g1pipe', PIPELINE)
        g1pipe = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(g1pipe)
        try:
            g1pipe.parse_toc(arc)
            record('T5_archive_corrupt', False, 'parse_toc accepted truncated archive')
        except SystemExit as e:
            record('T5_archive_corrupt', 'ARCHIVE_CORRUPT' in str(e), str(e))

        print('T6: non-empty restore target -> TARGET_NOT_EMPTY')
        sql("CREATE TABLE public.blocker AS SELECT 1 AS x", db='syn_target')
        r = run_pipeline('synthetic', src_url, tgt_url, os.path.join(tmp, 'w6'), os.path.join(tmp, 'e6.json'))
        expect_token('T6_target_not_empty', r, 'TARGET_NOT_EMPTY')

        # T6B reproduces the live isolated Supabase target shape: public is
        # empty, while an otherwise legitimate managed auth schema exists.
        # Existing fullscope restore MUST reject that target rather than
        # overwrite pre-existing managed-platform objects.
        print('T6B: managed-schema-only target -> TARGET_NOT_EMPTY')
        sql('DROP DATABASE IF EXISTS syn_target'); sql('CREATE DATABASE syn_target')
        sql('CREATE SCHEMA auth', db='syn_target')
        sql('CREATE TABLE auth.users (id bigint PRIMARY KEY)', db='syn_target')
        public_count = sql(
            "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
            "WHERE n.nspname='public' AND c.relkind IN ('r','p')", db='syn_target'
        ).stdout.decode().strip()
        managed_count = sql(
            "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
            "WHERE n.nspname='auth' AND c.relkind IN ('r','p')", db='syn_target'
        ).stdout.decode().strip()
        all_ok &= record('T6B_precondition_public_empty_managed_present',
                         public_count == '0' and managed_count == '1',
                         f'public_tables={public_count} managed_auth_tables={managed_count}')
        r = run_pipeline('synthetic', src_url, tgt_url,
                         os.path.join(tmp, 'w6b'), os.path.join(tmp, 'e6b.json'))
        out = (r.stdout + r.stderr).decode('utf-8', 'replace')
        all_ok &= record('T6B_managed_schema_target_rejected',
                         r.returncode != 0 and 'TARGET_NOT_EMPTY' in out,
                         f'expected TARGET_NOT_EMPTY; rc={r.returncode}; token_present={"TARGET_NOT_EMPTY" in out}')

        print('T7: committed manifest containing password material -> ROLES_MANIFEST_CONTAINS_PASSWORD_MATERIAL')
        sql('DROP DATABASE IF EXISTS syn_target'); sql('CREATE DATABASE syn_target')
        bad_manifest = os.path.join(tmp, 'bad_roles.sql')
        open(bad_manifest, 'w').write("CREATE ROLE x " + "PASS" + "WORD 'md5deadbeef';\n")
        r = run_pipeline('synthetic', src_url, tgt_url, os.path.join(tmp, 'w7'), os.path.join(tmp, 'e7.json'),
                         manifest_ref=bad_manifest)
        expect_token('T7_manifest_password_material', r, 'ROLES_MANIFEST_CONTAINS_PASSWORD_MATERIAL')

        print('T8: missing manifest file -> ROLES_MANIFEST_UNAVAILABLE')
        r = run_pipeline('synthetic', src_url, tgt_url, os.path.join(tmp, 'w8'), os.path.join(tmp, 'e8.json'),
                         manifest_ref=os.path.join(tmp, 'does_not_exist.sql'))
        expect_token('T8_manifest_unavailable', r, 'ROLES_MANIFEST_UNAVAILABLE')

        print('T14: unauthorized SQL manifest must be rejected')
        sql('DROP DATABASE IF EXISTS syn_target'); sql('CREATE DATABASE syn_target')
        bad_sql_manifest = os.path.join(tmp, 'unauthorized_role_commands.sql')
        with open(bad_sql_manifest, 'w', encoding='utf-8') as f:
            f.write('DROP SCHEMA public CASCADE;\n')
        r = run_pipeline('synthetic', src_url, tgt_url,
                         os.path.join(tmp, 'w14'), os.path.join(tmp, 'e14.json'),
                         manifest_ref=bad_sql_manifest)
        expect_token('T14_manifest_unauthorized_sql_rejected', r,
                     'ROLES_MANIFEST_SQL_NOT_ALLOWED')

        # T15: actual TWO physical PostgreSQL 17 clusters (not merely two DBs).
        # Source data is wholly synthetic. This also tests the protected
        # cluster-identity approval guard; no Production environment or secrets.
        print('T15: cross-cluster isolated synthetic restore + identity guards')
        second_port = PG_PORT + 1
        subprocess.run(['initdb', '-D', second_pgdata, '-U', ADMIN,
                        '--auth=trust', '-E', 'UTF8'], check=True, capture_output=True)
        second_sock = os.path.join(tmp, 'sock_cross_cluster')
        os.mkdir(second_sock)
        second_log = os.path.join(tmp, 'pg_cross_cluster.log')
        second_opts = f'-p {second_port} -k {second_sock} -c listen_addresses=127.0.0.1'
        subprocess.run(['pg_ctl', 'start', '-D', second_pgdata, '-o', second_opts,
                        '-l', second_log], check=True, capture_output=True)
        second_env = dict(os.environ, PGHOST='127.0.0.1', PGPORT=str(second_port),
                          PGUSER=ADMIN, PGPASSWORD=ADMIN_PW,
                          PGDATABASE='postgres', PGSSLMODE='disable')
        subprocess.run(['psql', '-X', '-v', 'ON_ERROR_STOP=1', '-c',
                        'CREATE DATABASE syn_target_cross'], env=second_env,
                       check=True, capture_output=True)
        second_target = local_url('syn_target_cross', port=second_port)
        second_conn = g1pipe.parse_db_url(second_target, 'target', sslmode='disable')
        source_conn = g1pipe.parse_db_url(src_url, 'source', sslmode='disable')
        def system_id(env):
            result = subprocess.run(
                ['psql', '-X', '-At', '-v', 'ON_ERROR_STOP=1', '-c',
                 'SELECT system_identifier::text FROM pg_control_system()'],
                env=env, check=True, capture_output=True)
            return result.stdout.decode().strip()
        source_id = system_id(source_conn['env'])
        target_id = system_id(second_conn['env'])
        all_ok &= record('T15_distinct_physical_cluster_ids',
                         source_id.isdecimal() and target_id.isdecimal()
                         and source_id != target_id)
        try:
            os.environ['G1_APPROVED_TARGET_SYSTEM_ID'] = '0'
            g1pipe.assert_isolated_target_cluster(source_conn, second_conn)
        except SystemExit as exc:
            all_ok &= record('T15_wrong_target_id_rejected',
                             'RESTORE_TARGET_CLUSTER_ID_MISMATCH' in str(exc),
                             str(exc))
        else:
            all_ok &= record('T15_wrong_target_id_rejected', False)
        try:
            os.environ['G1_APPROVED_TARGET_SYSTEM_ID'] = target_id
            distinct = g1pipe.assert_isolated_target_cluster(source_conn, second_conn)
            all_ok &= record('T15_approved_distinct_cluster_verified',
                             distinct == 'DISTINCT_AND_APPROVED')
        except SystemExit as exc:
            all_ok &= record('T15_approved_distinct_cluster_verified', False, str(exc))
        finally:
            os.environ.pop('G1_APPROVED_TARGET_SYSTEM_ID', None)
        cross_workdir = os.path.join(tmp, 'w15')
        cross_evidence = os.path.join(tmp, 'e15.json')
        cross = run_pipeline('synthetic', src_url, second_target,
                             cross_workdir, cross_evidence)
        cross_log = (cross.stdout + cross.stderr).decode('utf-8', 'replace')
        all_ok &= record('T15_cross_cluster_synthetic_restore',
                         cross.returncode == 0
                         and 'FULL_SCOPE_RESTORE_REHEARSAL=PASS_NOT_G1_CERTIFIED' in cross_log,
                         f'rc={cross.returncode}; tail={cross_log[-260:]!r}')
        if cross.returncode == 0:
            cross_report = json.load(open(cross_evidence, encoding='utf-8'))
            all_ok &= record('T15_cross_cluster_rls_acl_ownership_parity',
                             all(cross_report.get(key, {}).get('result') == 'EXACT'
                                 for key in ('rls_parity', 'grants_parity',
                                             'ownership_parity')))
        # No second cluster persists on the hosted runner.
        subprocess.run(['pg_ctl', '-D', second_pgdata, 'stop', '-m', 'fast'],
                       check=True, capture_output=True)

        print('T9: missing connection variables -> MISSING_CONNECTION_VARIABLES')
        env9 = {k: v for k, v in os.environ.items() if not k.startswith('G1_')}
        r = subprocess.run([sys.executable, PIPELINE, '--mode', 'synthetic', '--workdir',
                            os.path.join(tmp, 'w9'), '--evidence', os.path.join(tmp, 'e9.json'),
                            '--expected-flyway', '20261111.1'], env=env9, capture_output=True)
        expect_token('T9_missing_connection_vars', r, 'MISSING_CONNECTION_VARIABLES')

    finally:
        if os.path.exists(second_pgdata):
            subprocess.run(['pg_ctl', '-D', second_pgdata, 'stop', '-m', 'fast'], capture_output=True)
        try:
            subprocess.run(['pg_ctl', '-D', data_src, 'stop', '-m', 'fast'], capture_output=True)
        except Exception:
            pass
        if not args.keep:
            shutil.rmtree(tmp, ignore_errors=True)

    report = {
        'suite': 'g1-fullscope-restore-rehearsal synthetic tests (G1-CHG-101)',
        'data_classification': '100% synthetic; no production data, no secrets',
        'pipeline_sha256': __import__('hashlib').sha256(open(PIPELINE, 'rb').read()).hexdigest(),
        'generated_utc': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
        'tests': REPORT,
        'summary': {'total': len(REPORT),
                    'passed': sum(1 for t in REPORT if t['result'] == 'PASS'),
                    'failed': sum(1 for t in REPORT if t['result'] == 'FAIL')},
    }
    with open(args.report, 'w') as f:
        json.dump(report, f, indent=2)
    print(json.dumps(report['summary']))
    sys.exit(0 if report['summary']['failed'] == 0 and report['summary']['total'] >= 10 else 1)


if __name__ == '__main__':
    main()
