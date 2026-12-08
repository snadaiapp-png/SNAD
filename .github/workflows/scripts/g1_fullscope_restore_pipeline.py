#!/usr/bin/env python3
# ==============================================================================
# G1 full-scope isolated restore pipeline (G1-CHG-101).
#
# Single source of truth used by BOTH:
#   * the synthetic rehearsal (pull_request / workflow_dispatch mode=synthetic,
#     no secrets, no production access) — proves pipeline correctness,
#   * the protected full-scope rehearsal (workflow_dispatch mode=fullscope,
#     environment: Production, two protected secrets) — performs the actual
#     production read-only dump into an explicit isolated restore target.
#
# SECURITY PROPERTIES (each enforced in code, proven by the synthetic suite):
#   P1  Synthetic mode REFUSES to run when any production secret variable is
#       present in the environment, and REFUSES any URL that contains the
#       production project ref. There is no code path from pull_request to
#       production data.
#   P2  Source identity binding (fullscope only): the source URL host/username
#       must contain the exact production project ref, otherwise abort.
#   P3  Restore target MUST NOT be the production project (hard guard on
#       host+username) and MUST be an empty database (no user relations), so
#       an existing dataset can never be overwritten or merged into.
#   P4  Role manifest is generated from the source catalog pg_roles /
#       pg_auth_members (metadata only). Password hashes are never read
#       (pg_roles masks rolpassword; pg_authid is never queried) and never
#       emitted; every generated role is NOLOGIN. A committed manifest override
#       exists for environments where catalog reads are denied — it is refused
#       if it contains password material.
#   P5  Secrets are consumed only inside the step that runs this script; they
#       are never printed, exported or uploaded. Logs carry object names only
#       (data values suppressed).
#   P6  The production archive lives only in a 0711 runner work directory, is
#       unlinked best-effort in teardown (NOT secure erased), and is never uploaded.
#       Artifacts contain redacted JSON metadata only.
#   P7  Fail-closed: every anomaly aborts with a unique uppercase token and
#       non-zero exit; the run can only end PASS with full parity evidence.
#
# NOT_A_DURABLE_BACKUP / NOT_G1_CERTIFIED: a PASS from this pipeline is a
# rehearsal result. It never authorizes production writes, migration, or
# release, and never certifies custody/key ownership workstreams.
# ==============================================================================

import argparse
import contextlib
import g1_snapshot_integrity as integrity
import hashlib
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime, timezone
from urllib.parse import urlsplit, parse_qs, unquote

PRODUCTION_PROJECT_REF = 'tkbrvupemreqabwzdpyq'

# Supabase managed-platform schemas: not restorable on a target that is not the
# same managed platform; excluded from the full-scope scope. Reviewer-approved
# list — changes to this list require PR review (documented in the PR body).
PLATFORM_EXCLUDED_SCHEMAS = {
    'auth', 'storage', 'extensions', 'vault', 'net', 'graphql', 'graphql_public',
    'supabase_functions', 'pgsodium', 'pgsodium_keys', 'cron', 'realtime',
    '_realtime', '_analytics', '_supabase', 'supabase_admin',
}

SYSTEM_SCHEMAS = {'pg_catalog', 'information_schema', 'pg_toast'}
REDACT_DB_ERRORS = False


def fail(token, detail=''):
    # Production diagnostics are token-only; database errors can include data.
    raise SystemExit(token if not detail or REDACT_DB_ERRORS else f'{token}: {detail}')


def run(args, env=None, capture=False, check=True):
    return subprocess.run(args, env=env, check=check,
                          stdout=subprocess.PIPE if capture else subprocess.DEVNULL,
                          stderr=subprocess.PIPE)


def must(args, token, env=None, capture=False):
    r = run(args, env=env, capture=capture, check=False)
    if r.returncode != 0:
        err = (r.stderr or b'').decode('utf-8', 'replace')
        shown = [l[:200] for l in err.splitlines()
                 if l.startswith(('pg_restore: error:', 'pg_dump: error:', 'psql:', 'vacuumdb: error:',
                                  'ERROR'))
                 and 'DETAIL' not in l and 'CONTEXT' not in l and 'HINT' not in l][:10]
        for l in shown:
            if not REDACT_DB_ERRORS:
                print(f'{token}_DETAIL:', l)
        fail(token)
    return r


def parse_db_url(raw, what, sslmode='require'):
    if raw.startswith('jdbc:'):
        raw = raw[5:]
    p = urlsplit(raw)
    if p.scheme not in ('postgresql', 'postgres'):
        fail('INVALID_CONNECTION_SCHEME', what)
    host = p.hostname or ''
    u = unquote(p.username or '')
    q = parse_qs(p.query)
    if not u:
        u = q.get('user', [''])[0]
    password = unquote(p.password or '') or q.get('password', [''])[0]
    dbname = unquote((p.path or '/postgres').lstrip('/')) or 'postgres'
    if not (host and u and password):
        fail('INCOMPLETE_DATABASE_CONNECTION', what)
    if 'sslmode' in q:
        sslmode = q['sslmode'][0]
    env = os.environ.copy()
    env.update(PGHOST=host, PGPORT=str(p.port or 5432), PGUSER=u, PGPASSWORD=password,
               PGDATABASE=dbname, PGSSLMODE=sslmode, PGCONNECT_TIMEOUT='15')
    return {'env': env, 'host': host, 'user': u, 'port': str(p.port or 5432),
            'dbname': dbname, 'url': raw}


def sql(conn, query):
    if conn.get('snapshot'):
        return integrity.query(conn, query)
    r = run(['psql', '-X', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-c', query],
            env=conn['env'], capture=True, check=False)
    if r.returncode != 0:
        err = r.stderr.decode('utf-8', 'replace').splitlines()
        shown = [l[:200] for l in err if l.startswith('psql:')][-3:]
        for l in shown:
            if not REDACT_DB_ERRORS:
                print('SQL_ERROR:', l)
        fail('SQL_QUERY_FAILED')
    return r.stdout.decode('utf-8', 'replace').strip()


# ---------------------------------------------------------------- synthetic guards
def synthetic_precheck(mode, source_raw, target_raw):
    if mode != 'synthetic':
        return
    for var in ('PRODUCTION_DATABASE_URL', 'ISOLATED_RESTORE_DATABASE_URL'):
        if os.environ.get(var):
            fail('SECRETS_FORBIDDEN_IN_SYNTHETIC_MODE', var)
    if PRODUCTION_PROJECT_REF in (source_raw or '') or PRODUCTION_PROJECT_REF in (target_raw or ''):
        fail('PRODUCTION_REF_FORBIDDEN_IN_SYNTHETIC_MODE')


# ---------------------------------------------------------------- guards (both modes)
def connection_guards(mode, src, tgt):
    if mode == 'fullscope':
        if PRODUCTION_PROJECT_REF not in src['host'] and PRODUCTION_PROJECT_REF not in src['user']:
            fail('PRODUCTION_IDENTITY_NOT_MATCHED')
    if PRODUCTION_PROJECT_REF in tgt['host'] or PRODUCTION_PROJECT_REF in tgt['user']:
        fail('RESTORE_TARGET_MUST_NOT_BE_PRODUCTION')
    if tgt['url'] == src['url']:
        fail('RESTORE_TARGET_MUST_DIFFER_FROM_SOURCE')


def scoped_dump_args(src, archive):
    """Require explicit scope approval BEFORE copying data to an archive."""
    raw = os.environ.get('G1_APPROVED_DUMP_SCHEMAS', '')
    names = raw.split(',') if raw else []
    if (not names or 'public' not in names or len(set(names)) != len(names)
            or any(not re.fullmatch(r'[a-z_][a-z0-9_]*', n)
                   or n.startswith('pg_') or n in PLATFORM_EXCLUDED_SCHEMAS
                   or n in SYSTEM_SCHEMAS for n in names)):
        fail('DUMP_SCOPE_APPROVAL_MISSING_OR_INVALID')
    excluded = "','".join(sorted(PLATFORM_EXCLUDED_SCHEMAS | SYSTEM_SCHEMAS))
    actual = set(sql(src, "SELECT nspname FROM pg_namespace "
                     f"WHERE nspname NOT IN ('{excluded}') "
                     "AND nspname !~ '^pg_' ORDER BY 1").splitlines())
    if actual != set(names):
        fail('DUMP_SCOPE_CATALOG_MISMATCH')
    # Large objects are database-wide rather than schema-owned. Do not
    # silently omit them from an asserted application-scope recovery.
    if sql(src, 'SELECT count(*) FROM pg_largeobject_metadata') != '0':
        fail('DUMP_SCOPE_LARGE_OBJECTS_REQUIRE_REVIEW')
    args = ['pg_dump', '-Fc', '--strict-names', '--no-large-objects']
    args += [f'--schema={n}' for n in sorted(names)]
    args += ['-f', archive]
    return args, {'selection': 'explicit_schema_allowlist_at_dump',
                  'schema_count': len(names), 'large_objects': 'none_at_preflight'}


def assert_target_empty(tgt):
    n = sql(tgt,
            "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
            "WHERE c.relkind IN ('r','p','S','v','m','f') AND n.nspname NOT IN "
            "('pg_catalog','information_schema','pg_toast')")
    if n != '0':
        fail('TARGET_NOT_EMPTY', f'{n} pre-existing user relations in target database')


# Security catalog parity: policy expression/role/command and default ACL metadata.
# Raw definitions remain in chmod(0600) temporary files, not in public evidence.
def _catalog_json_rows(conn, query):
    return sorted(json.dumps(json.loads(r), sort_keys=True, separators=(",", ":"))
                  for r in sql(conn, query).splitlines() if r.strip())


def _policy_rows(conn, excluded):
    return _catalog_json_rows(
        conn, "SELECT to_jsonb(p)::text FROM pg_policies p "
              f"WHERE p.schemaname NOT IN ('{excluded}') ORDER BY 1")


def _default_acl_rows(conn, excluded):
    q = ("SELECT jsonb_build_object("
         "'owner',pg_get_userbyid(d.defaclrole),'schema',coalesce(n.nspname,''),"
         "'type',d.defaclobjtype,"
         "'grantee',CASE WHEN a.grantee=0 THEN 'PUBLIC' ELSE pg_get_userbyid(a.grantee) END,"
         "'grantor',pg_get_userbyid(a.grantor),"
         "'privilege',a.privilege_type,'grantable',a.is_grantable)::text "
         "FROM pg_default_acl d LEFT JOIN pg_namespace n ON n.oid=d.defaclnamespace "
         "CROSS JOIN LATERAL aclexplode(d.defaclacl) AS a "
         f"WHERE n.nspname IS NULL OR n.nspname NOT IN ('{excluded}') ORDER BY 1")
    return _catalog_json_rows(conn, q)


def assert_isolated_target_cluster(src, tgt):
    # Fullscope must not accept the same server through a hostname alias or
    # a second database. Require a distinct PostgreSQL system identifier and
    # target identifier explicitly approved by a protected GitHub env variable.
    ids=[]
    for label, c in (('source',src),('target',tgt)):
        r=run(['psql','-X','-A','-t','-v','ON_ERROR_STOP=1','-c',
               'SELECT system_identifier::text FROM pg_control_system()'],
              env=c['env'],capture=True,check=False)
        if r.returncode != 0:
            fail('CLUSTER_IDENTITY_UNVERIFIED',label)
        value=r.stdout.decode('utf-8','replace').strip()
        if not value.isdecimal():
            fail('CLUSTER_IDENTITY_UNVERIFIED',label)
        ids.append(value)
    if ids[0] == ids[1]:
        fail('RESTORE_TARGET_SAME_CLUSTER')
    approved=os.environ.get('G1_APPROVED_TARGET_SYSTEM_ID','').strip()
    if not approved:
        fail('RESTORE_TARGET_CLUSTER_APPROVAL_MISSING')
    if ids[1] != approved:
        fail('RESTORE_TARGET_CLUSTER_ID_MISMATCH')
    return 'DISTINCT_AND_APPROVED'

# ---------------------------------------------------------------- source catalog capture (metadata only)
def capture_source_catalog(src, workdir):
    excl = "','".join(sorted(PLATFORM_EXCLUDED_SCHEMAS | SYSTEM_SCHEMAS))

    rls_q = ("SELECT n.nspname||'.'||c.relname||'|'||c.relrowsecurity::int||'|'||c.relforcerowsecurity::int||'|'||"
             "(SELECT count(*) FROM pg_policies p WHERE p.schemaname=n.nspname AND p.tablename=c.relname) "
             "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
             f"WHERE c.relkind IN ('r','p') AND n.nspname NOT IN ('{excl}') ORDER BY 1")
    policies = _policy_rows(src, excl)
    default_acl = _default_acl_rows(src, excl)
    rls = {}
    for line in sql(src, rls_q).splitlines():
        name, sec, force, npol = line.split('|')
        rls[name] = {'rowsecurity': sec == '1', 'forcerowsecurity': force == '1', 'policies': int(npol)}

    # Grants: (schema.object) -> set of grantee:privilege (metadata only).
    # relacl NULL (no grants) yields zero aclexplode rows (strict SRF).
    # Grants TO THE OWNER ITSELF are intrinsic owner privileges and are
    # normalized away (pg_dump round-trips default-owner ACLs as no-op), so
    # parity compares only grants to other roles.
    grants_q = ("SELECT n.nspname||'.'||c.relname, coalesce(r.rolname,'PUBLIC'), a.privilege_type, "
                "pg_get_userbyid(c.relowner) "
                "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                "CROSS JOIN aclexplode(c.relacl) a "
                "LEFT JOIN pg_roles r ON r.oid=a.grantee "
                f"WHERE c.relkind IN ('r','p','S','v','m') AND n.nspname NOT IN ('{excl}')")
    grants = {}
    for line in sql(src, grants_q).splitlines():
        if not line.strip():
            continue
        try:
            obj, grantee, priv, owner = line.split('|', 3)
        except ValueError:
            continue
        if grantee == owner:
            continue
        grants.setdefault(obj, set()).add(f'{grantee}:{priv}')

    counts_q = ("SELECT n.nspname||'.'||c.relname||'|'||greatest(c.reltuples::bigint,0) "
                "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                f"WHERE c.relkind IN ('r','p') AND n.nspname NOT IN ('{excl}') ORDER BY 1")
    counts = {}
    for line in sql(src, counts_q).splitlines():
        name, est = line.rsplit('|', 1)
        counts[name] = int(est)

    owners_q = ("SELECT n.nspname||'.'||c.relname||'|'||pg_get_userbyid(c.relowner) "
                "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                f"WHERE c.relkind IN ('r','p','S','v','m','f') AND n.nspname NOT IN ('{excl}') ORDER BY 1")
    owners = {}
    for line in sql(src, owners_q).splitlines():
        obj, own = line.rsplit('|', 1)
        owners[obj] = own

    schemas_q = ("SELECT n.nspname||'|'||pg_get_userbyid(n.nspowner) FROM pg_namespace n "
                 f"WHERE n.nspname NOT IN ('{excl}') ORDER BY 1")
    schemas = {}
    for line in sql(src, schemas_q).splitlines():
        name, own = line.split('|')
        schemas[name] = own

    cat = {'rls': rls, 'policies': policies, 'default_acl': default_acl,
           'grants': {k: sorted(v) for k, v in grants.items()},
           'counts': counts, 'owners': owners, 'schemas': schemas}
    path = os.path.join(workdir, 'source_catalog.json')
    with open(path, 'w') as f:
        json.dump(cat, f, indent=1, sort_keys=True)
    os.chmod(path, 0o600)
    return cat


# ---------------------------------------------------------------- roles manifest
def build_roles_manifest(src, workdir, manifest_override):
    """Generate a sanitized NOLOGIN manifest from source pg_roles/pg_auth_members.

    No password material is read or emitted (pg_roles masks rolpassword; we
    never query pg_authid). Existing target roles are skipped at apply time.
    """
    if manifest_override:
        if not os.path.isfile(manifest_override):
            fail('ROLES_MANIFEST_UNAVAILABLE', manifest_override)
        with open(manifest_override, 'r', encoding='utf-8') as f:
            sql_text = f.read()
        if re.search(r'(?i)password\s', sql_text):
            fail('ROLES_MANIFEST_CONTAINS_PASSWORD_MATERIAL')
        approved_commands = (
            r'CREATE ROLE "[^"]+" NOLOGIN;',
            r'GRANT "[^"]+" TO "[^"]+";'
        )
        for raw_line in sql_text.splitlines():
            stmt = raw_line.strip()
            if not stmt or stmt.startswith('--'):
                continue
            if not any(re.fullmatch(pat, stmt) for pat in approved_commands):
                fail('ROLES_MANIFEST_SQL_NOT_ALLOWED')
        return sql_text, {'source': 'committed_manifest_allowlisted'}

    roles_query = (
                     "SELECT rolname||'|'||rolsuper::int||'|'||rolcreaterole::int||'|'||rolcreatedb::int||'|'||"
                     "rolreplication::int||'|'||rolbypassrls::int "
                     "FROM pg_roles WHERE rolname NOT LIKE 'pg\\_%' ORDER BY 1")
    roles_raw = run(integrity.import_args(src, roles_query) if src.get('snapshot') else
                    ['psql', '-X', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-c', roles_query],
                    env=integrity.env_for(src) if src.get('snapshot') else src['env'], capture=True, check=False)
    if roles_raw.returncode != 0:
        fail('ROLES_CATALOG_READ_FAILED')
    stmts, role_names = [], []
    for line in roles_raw.stdout.decode('utf-8', 'replace').splitlines():
        if not line.strip() or '|' not in line:
            continue
        name = line.split('|', 1)[0]
        if not name or '"' in name or '\n' in name:
            fail('UNSUPPORTED_ROLE_IDENTIFIER')
        stmts.append(f'CREATE ROLE "{name}" NOLOGIN;')
        role_names.append(name)
    # Memberships: one concatenated output column, hence ORDER BY 1.
    # Never silently continue when reading the role graph fails.
    membership_query = (
                    "SELECT DISTINCT m.rolname||'|'||g.rolname FROM pg_auth_members am "
                    "JOIN pg_roles m ON m.oid=am.member JOIN pg_roles g ON g.oid=am.roleid "
                    "WHERE m.rolname NOT LIKE 'pg\\_%' AND g.rolname NOT LIKE 'pg\\_%' ORDER BY 1")
    memb_raw = run(integrity.import_args(src, membership_query) if src.get('snapshot') else
                   ['psql', '-X', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-c', membership_query],
                   env=integrity.env_for(src) if src.get('snapshot') else src['env'], capture=True, check=False)
    if memb_raw.returncode != 0:
        if not REDACT_DB_ERRORS:
            # This path runs on generated synthetic fixtures; production is token-only.
            for line in memb_raw.stderr.decode('utf-8', 'replace').splitlines():
                if line.startswith('ERROR:'):
                    print('ROLE_MEMBERSHIP_QUERY_ERROR:', line[:200])
        fail('ROLE_MEMBERSHIP_CATALOG_READ_FAILED')
    for line in memb_raw.stdout.decode('utf-8', 'replace').splitlines():
        if not line.strip():
            continue
        if line.count('|') != 1:
            fail('UNSUPPORTED_ROLE_IDENTIFIER')
        member, granted = line.split('|', 1)
        if not member or not granted or '"' in member or '"' in granted:
            fail('UNSUPPORTED_ROLE_IDENTIFIER')
        stmts.append(f'GRANT "{granted}" TO "{member}";')
    if not role_names:
        fail('ROLES_MANIFEST_UNAVAILABLE', 'source catalog returned no roles')
    text = '-- G1-CHG-101 sanitized roles manifest (NOLOGIN, no password material)\n' + '\n'.join(stmts) + '\n'
    path = os.path.join(workdir, 'roles_manifest.sql')
    with open(path, 'w', encoding='utf-8') as f:
        f.write(text)
    os.chmod(path, 0o600)
    return text, {'source': 'catalog_generated', 'roles': len(role_names)}


def apply_roles_manifest(tgt, manifest_sql, workdir):
    """Apply manifest on target. Roles already present on the target (postgres,
    supabase_admin, platform roles on a Supabase-family target, or any overlap)
    are SKIPPED — their passwords, login flags and settings are never touched.
    Returns counts for evidence."""
    existing = {r for r in sql(tgt, 'SELECT rolname FROM pg_roles').splitlines() if r}
    lines = []
    skipped = 0
    for line in manifest_sql.splitlines():
        m = re.match(r'^CREATE ROLE "([^"]+)" NOLOGIN;$', line)
        if m and m.group(1) in existing:
            lines.append(f'-- skipped (already exists on target): {m.group(1)}')
            skipped += 1
            continue
        m = re.match(r'^GRANT "([^"]+)" TO "([^"]+)";$', line)
        if m and (m.group(1) not in existing and m.group(2) not in existing):
            # role will be created below; grant stays
            lines.append(line)
            continue
        if m and m.group(1) in existing and m.group(2) in existing:
            lines.append(line)   # idempotent: re-grant emits NOTICE, not ERROR
            continue
        lines.append(line)
    path = os.path.join(workdir, 'roles_apply.sql')
    with open(path, 'w', encoding='utf-8') as f:
        f.write('\n'.join(lines) + '\n')
    os.chmod(path, 0o600)
    r = run(['psql', '-X', '-v', 'ON_ERROR_STOP=1', '-d', tgt['dbname'], '-f', path],
            env=tgt['env'], capture=True, check=False)
    if r.returncode != 0:
        err = r.stderr.decode('utf-8', 'replace')
        shown = [l[:200] for l in err.splitlines()
                 if 'ERROR' in l and 'DETAIL' not in l and 'CONTEXT' not in l][:10]
        for l in shown:
            if not REDACT_DB_ERRORS:
                print('ROLES_APPLY_ERROR:', l)
        fail('ROLES_APPLY_FAILED')
    created = int(sql(tgt, 'SELECT count(*) FROM pg_roles'))
    return {'applied': 'ok', 'roles_skipped_existing': skipped,
            'target_role_count_after': created}


# ---------------------------------------------------------------- TOC processing
MULTI_DESC = ('TABLE DATA ', 'MATERIALIZED VIEW DATA ', 'MATERIALIZED VIEW ',
              'FK CONSTRAINT ', 'DEFAULT PRIVILEGES', 'DEFAULT ACL', 'LARGE OBJECT ',
              'SEQUENCE OWNED BY ', 'SEQUENCE SET ', 'PUBLICATION TABLE ',
              'ROW SECURITY ', 'EVENT TRIGGER ', 'TEXT SEARCH ',
              'OPERATOR CLASS ', 'OPERATOR FAMILY ')

_source_role_names_cache = set()


def parse_toc(archive):
    r = run(['pg_restore', '-l', archive], capture=True, check=False)
    if r.returncode != 0:
        fail('ARCHIVE_CORRUPT', 'pg_restore -l failed')
    return r.stdout.decode('utf-8', 'replace')


def classify_toc(toc_text, kept_schemas, target_roles, ext_allowlist):
    """Full-scope classifier: keep every user-scope object incl. ACL/DEFAULT ACL
    and ROW SECURITY; drop only platform schemas, non-allowlisted extensions
    (+ their comments) and ACL entries referencing source roles absent from the
    target."""
    kept, dropped = [], {'extension_not_allowlisted': 0, 'platform_schema_object': 0,
                         'acl_unknown_role': 0, 'system_object': 0,
                         'database_level_object': 0, 'schema_public_target_exists': 0}
    role_set = set(target_roles)
    for line in toc_text.splitlines():
        if not line.strip() or line.lstrip().startswith(';') or ';' not in line:
            kept.append(line)
            continue
        fields = line.split(';', 1)[1].split()
        k = 0
        while k < len(fields) and fields[k].isdigit():
            k += 1
        if k >= len(fields):
            kept.append(line)
            continue
        desc = ' '.join(fields[k:])
        typ, after = '', []
        for pref in MULTI_DESC:
            if desc.startswith(pref):
                typ = pref.strip()
                after = desc[len(pref):].split()
                break
        if not typ:
            w = desc.split()
            typ = w[0] if w else ''
            after = w[1:]
        ns = after[0] if after else '-'
        rest = after[1:] if len(after) > 1 else []

        if typ == 'EXTENSION':
            tag = rest[0] if rest else ''
            if tag in ext_allowlist:
                kept.append(line)
            else:
                dropped['extension_not_allowlisted'] += 1
            continue
        if typ == 'COMMENT' and ns == '-' and len(rest) >= 2 and rest[0] == 'EXTENSION':
            # COMMENT ON EXTENSION <name>: drop when the extension is not
            # allowlisted (it will not exist on the target).
            if rest[1] not in ext_allowlist:
                dropped['extension_not_allowlisted'] += 1
                continue
            kept.append(line)
            continue
        if typ == 'SCHEMA':
            # TOC: SCHEMA <ns|-> <schema-name> <owner> — ns is '-', tag is name.
            tag = rest[0] if rest else ''
            if tag == 'public':
                # exists on any fresh target database; owner normalized later
                dropped['schema_public_target_exists'] += 1
            elif tag in PLATFORM_EXCLUDED_SCHEMAS:
                dropped['platform_schema_object'] += 1
            elif tag in SYSTEM_SCHEMAS:
                dropped['system_object'] += 1
            else:
                kept.append(line)          # user schema incl. non-public ones
            continue
        if typ in ('ACL', 'DEFAULT PRIVILEGES', 'DEFAULT ACL'):
            if ns == '-' and rest and rest[0] == 'DATABASE':
                dropped['database_level_object'] += 1
                continue
            unknown = [t for t in rest if t in _source_role_names_cache and t not in role_set]
            if unknown:
                dropped['acl_unknown_role'] += 1
                continue
            kept.append(line)
            continue
        if ns == '-':
            # Database-level entries (COMMENT ON DATABASE etc.): drop on a
            # managed isolated target (name/settings may differ).
            if rest and rest[0] == 'DATABASE':
                dropped['database_level_object'] += 1
                continue
            kept.append(line)
            continue
        if ns in PLATFORM_EXCLUDED_SCHEMAS:
            dropped['platform_schema_object'] += 1
            continue
        if ns in SYSTEM_SCHEMAS:
            dropped['system_object'] += 1
            continue
        if ns in kept_schemas:
            kept.append(line)
            continue
        dropped['platform_schema_object'] += 1
    return kept, dropped


def write_toc(kept, workdir):
    path = os.path.join(workdir, 'toc.fullscope')
    with open(path, 'w', encoding='utf-8') as f:
        f.write('\n'.join(kept) + '\n')
    os.chmod(path, 0o644)   # object names only; safe for the restore process
    return path


# ---------------------------------------------------------------- restore
def restore(tgt, archive, toc_path, ext_allowlist):
    # 1) Pre-create allowlisted extensions (proven btree_gist pattern — the
    #    application's EXCLUDE USING gist constraints require it).
    for ext in ext_allowlist:
        must(['psql', '-X', '-v', 'ON_ERROR_STOP=1', '-d', tgt['dbname'],
              '-c', f'CREATE EXTENSION IF NOT EXISTS "{ext}"'],
             'EXTENSION_PRECREATE_FAILED', env=tgt['env'], capture=True)
    # 2) Restore WITHOUT --no-owner/--no-acl (this is the full-scope point).
    #    Serial restore keeps failure determinism with --exit-on-error.
    r = run(['pg_restore', '--exit-on-error', '--no-tablespaces',
             '-p', tgt['port'], '-h', tgt['host'], '-U', tgt['user'],
             '-L', toc_path, '-d', tgt['dbname'], archive],
            env=tgt['env'], capture=False, check=False)
    if r.returncode:
        err = r.stderr.decode('utf-8', 'replace')
        shown = [l[:240] for l in err.splitlines()
                 if l.startswith('pg_restore: error:')
                 and not l.startswith(('pg_restore: error: DETAIL', 'pg_restore: error: CONTEXT',
                                       'pg_restore: error: HINT'))][:10]
        print('RESTORE_ERROR_SUMMARY (object names only; data values suppressed):')
        for l in shown:
            if not REDACT_DB_ERRORS:
                print(l)
        fail('RESTORE_FAILED')


# ---------------------------------------------------------------- parity verification
def _histogram(d):
    h = {}
    for v in d.values():
        h[v] = h.get(v, 0) + 1
    return h


def verify(tgt, cat, evidence, count_tolerance=0.10):
    # flyway parity
    head = sql(tgt, "SELECT version FROM public.flyway_schema_history WHERE success AND version IS NOT NULL "
                    "ORDER BY installed_rank DESC LIMIT 1")
    if head != evidence['source_flyway']:
        fail('RESTORED_FLYWAY_MISMATCH', f'restored={head}')
    evidence['restored_flyway'] = head

    # invalid indexes must be zero
    invalid = sql(tgt, 'SELECT count(*) FROM pg_index WHERE NOT indisvalid')
    if invalid != '0':
        fail('INVALID_INDEXES_PRESENT', invalid)
    evidence['invalid_indexes'] = 0

    # FK validation across ALL kept schemas (identifiers quoted by format %I)
    excl_list = "','".join(sorted(PLATFORM_EXCLUDED_SCHEMAS | SYSTEM_SCHEMAS))
    fk_q = ("SELECT format('ALTER TABLE %I.%I VALIDATE CONSTRAINT %I', n.nspname, c.relname, con.conname) "
            "FROM pg_constraint con JOIN pg_class c ON c.oid=con.conrelid "
            f"JOIN pg_namespace n ON n.oid=c.relnamespace WHERE con.contype='f' AND n.nspname NOT IN ('{excl_list}') "
            'ORDER BY 1')
    stmts = [s for s in sql(tgt, fk_q).splitlines() if s.strip()]
    for stmt in stmts:
        r = run(['psql', '-X', '-v', 'ON_ERROR_STOP=1', '-d', tgt['dbname'], '-c', stmt],
                env=tgt['env'], capture=True, check=False)
        if r.returncode != 0:
            fail('FK_VALIDATION_FAILED', stmt[:120])
    evidence['fk_constraints_validated'] = len(stmts)

    # RLS parity (fail-closed; relation names only on mismatch)
    rls_q = ("SELECT n.nspname||'.'||c.relname||'|'||c.relrowsecurity::int||'|'||c.relforcerowsecurity::int||'|'||"
             "(SELECT count(*) FROM pg_policies p WHERE p.schemaname=n.nspname AND p.tablename=c.relname) "
             "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
             f"WHERE c.relkind IN ('r','p') AND n.nspname NOT IN ('{excl_list}') ORDER BY 1")
    restored_rls = {}
    for line in sql(tgt, rls_q).splitlines():
        name, sec, force, npol = line.split('|')
        restored_rls[name] = {'rowsecurity': sec == '1', 'forcerowsecurity': force == '1', 'policies': int(npol)}
    rls_diff = [k for k in set(cat['rls']) | set(restored_rls)
                if restored_rls.get(k) != cat['rls'].get(k)]
    policies_after = _policy_rows(tgt, excl_list)
    policy_diff = set(cat['policies']) ^ set(policies_after)
    if rls_diff or policy_diff:
        print('RLS_PARITY_MISMATCH (table flags):', len(rls_diff),
              '(policy definitions):', len(policy_diff))
        fail('RLS_PARITY_MISMATCH')
    evidence['rls_parity'] = {'tables_compared': len(cat['rls']),
                              'policy_definitions_compared': len(cat['policies']),
                              'result': 'EXACT'}

    # Grants parity (tuple sets per relation; fail-closed). Owner-self grants
    # are intrinsic and normalized away on both sides.
    grants_q = ("SELECT n.nspname||'.'||c.relname, coalesce(r.rolname,'PUBLIC'), a.privilege_type, "
                "pg_get_userbyid(c.relowner) "
                "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                "CROSS JOIN aclexplode(c.relacl) a "
                "LEFT JOIN pg_roles r ON r.oid=a.grantee "
                f"WHERE c.relkind IN ('r','p','S','v','m') AND n.nspname NOT IN ('{excl_list}')")
    restored_grants = {}
    for line in sql(tgt, grants_q).splitlines():
        if not line.strip():
            continue
        try:
            obj, grantee, priv, owner = line.split('|', 3)
        except ValueError:
            continue
        if grantee == owner:
            continue
        restored_grants.setdefault(obj, set()).add(f'{grantee}:{priv}')
    g_diff = [k for k in set(cat['grants']) | set(restored_grants)
              if restored_grants.get(k, set()) != set(cat['grants'].get(k, []))]
    if g_diff:
        print('GRANTS_PARITY_MISMATCH (relation names only):', ', '.join(sorted(g_diff)[:20]))
        fail('GRANTS_PARITY_MISMATCH', f'{len(g_diff)} relations differ')
    evidence['grants_parity'] = {'relations_compared': len(set(cat['grants']) | set(restored_grants)), 'result': 'EXACT'}

    restored_default_acl = _default_acl_rows(tgt, excl_list)
    default_acl_diff = set(cat['default_acl']) ^ set(restored_default_acl)
    if default_acl_diff:
        print('DEFAULT_ACL_PARITY_MISMATCH (entry count):', len(default_acl_diff))
        fail('DEFAULT_ACL_PARITY_MISMATCH')
    evidence['default_acl_parity'] = {'entries_compared': len(cat['default_acl']), 'result': 'EXACT'}

    # Ownership parity (fail-closed)
    owners_q = ("SELECT n.nspname||'.'||c.relname||'|'||pg_get_userbyid(c.relowner) "
                "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                f"WHERE c.relkind IN ('r','p','S','v','m','f') AND n.nspname NOT IN ('{excl_list}') ORDER BY 1")
    restored_owners = {}
    for line in sql(tgt, owners_q).splitlines():
        obj, own = line.rsplit('|', 1)
        restored_owners[obj] = own
    o_diff = [k for k in cat['owners'] if restored_owners.get(k) != cat['owners'][k]]
    evidence['ownership_parity'] = {
        'objects_compared': len(cat['owners']),
        'mismatches': len(o_diff),
        'result': 'EXACT' if not o_diff else 'MISMATCH',
        'owner_histogram_source': _histogram(cat['owners']),
    }
    if o_diff:
        print('OWNERSHIP_PARITY_MISMATCH (relation names only):', ', '.join(sorted(o_diff)[:20]))
        fail('OWNERSHIP_PARITY_MISMATCH', f'{len(o_diff)} relations differ')

    # Estimated row-count parity (planner estimates; ESTIMATED semantics)
    counts_q = ("SELECT n.nspname||'.'||c.relname||'|'||greatest(c.reltuples::bigint,0) "
                "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                f"WHERE c.relkind IN ('r','p') AND n.nspname NOT IN ('{excl_list}') ORDER BY 1")
    restored_counts = {}
    for line in sql(tgt, counts_q).splitlines():
        name, est = line.rsplit('|', 1)
        restored_counts[name] = int(est)
    deltas, missing = [], 0
    for name, src_est in cat['counts'].items():
        tgt_est = restored_counts.get(name)
        if tgt_est is None:
            deltas.append({'table': name, 'kind': 'MISSING_ON_TARGET'})
            missing += 1
            continue
        if src_est == 0 and tgt_est == 0:
            continue
        base = max(abs(src_est), abs(tgt_est), 1)
        if abs(src_est - tgt_est) / base > count_tolerance:
            deltas.append({'table': name, 'kind': 'ESTIMATE_DELTA',
                           'source_estimate': src_est, 'restored_estimate': tgt_est})
    evidence['count_parity'] = {'method': 'planner_estimates', 'tables_compared': len(cat['counts']),
                                'out_of_tolerance': sum(1 for d in deltas if d['kind'] == 'ESTIMATE_DELTA'),
                                'missing_on_target': missing, 'tolerance': count_tolerance}
    if missing:
        fail('COUNT_PARITY_MISSING_TABLES', f'{missing} tables')

    r = run(['vacuumdb', '--analyze', '--all'], env=tgt['env'], capture=True, check=False)
    if r.returncode != 0:
        fail('ANALYZE_FAILED')
    return deltas


# ---------------------------------------------------------------- teardown
def teardown(workdir):
    removed = 0
    for name in ('production.dump', 'roles_manifest.sql', 'roles_apply.sql',
                 'source_catalog.json', 'toc.fullscope'):
        p = os.path.join(workdir, name)
        if os.path.exists(p):
            try:
                # Best-effort unlink, not cryptographic secure erase on cloud media.
                os.remove(p)
                removed += 1
            except OSError:
                pass
    attested = not any(os.path.exists(os.path.join(workdir, n)) for n in
                       ('production.dump', 'roles_manifest.sql', 'roles_apply.sql'))
    return {'files_removed_best_effort': removed, 'archive_destroyed': attested,
            'secure_erase_certified': False}


# ---------------------------------------------------------------- main
def main(argv=None, authorized_local=None):
    global REDACT_DB_ERRORS
    ap = argparse.ArgumentParser()
    ap.add_argument('--scoped-dump', action='store_true', help='exercise protected dump scope in synthetic integration')
    ap.add_argument('--mode', choices=['synthetic', 'fullscope'], required=True)
    ap.add_argument('--workdir', required=True)
    ap.add_argument('--evidence', required=True)
    ap.add_argument('--expected-flyway', required=True)
    ap.add_argument('--roles-manifest-ref', default='')
    ap.add_argument('--extensions-allowlist', default='btree_gist,pgcrypto')
    args = ap.parse_args(argv)
    REDACT_DB_ERRORS = args.mode == 'fullscope'

    if authorized_local is None:
        src_raw = os.environ.get('G1_SOURCE_DATABASE_URL', '')
        tgt_raw = os.environ.get('G1_TARGET_DATABASE_URL', '')
        if not src_raw or not tgt_raw:
            fail('MISSING_CONNECTION_VARIABLES')

        synthetic_precheck(args.mode, src_raw, tgt_raw)
        sslmode = 'disable' if args.mode == 'synthetic' else 'require'
        src = parse_db_url(src_raw, 'source', sslmode=sslmode)
        tgt = parse_db_url(tgt_raw, 'target', sslmode=sslmode)
        connection_guards(args.mode, src, tgt)
        target_isolation = ('SYNTHETIC_SAME_CLUSTER_ALLOWED' if args.mode == 'synthetic'
                            else assert_isolated_target_cluster(src, tgt))
    else:
        # Only the protected, signature-verifying launcher supplies this
        # in-process context. No CLI switch or generated "approved target ID".
        if args.mode != 'fullscope':
            fail('AUTHORIZED_LOCAL_MODE_INVALID')
        src, tgt = authorized_local['source'], authorized_local['target']
        connection_guards(args.mode, src, tgt)
        source_id = sql(src, 'SELECT system_identifier::text FROM pg_control_system()')
        target_id = sql(tgt, 'SELECT system_identifier::text FROM pg_control_system()')
        if (source_id != authorized_local['source_system_id']
                or target_id != authorized_local['local_system_id']
                or not target_id.isdecimal() or source_id == target_id
                or tgt['host'] != '127.0.0.1' or tgt['port'] != '55439'):
            fail('AUTHORIZED_LOCAL_CLUSTER_IDENTITY_MISMATCH')
        target_isolation = 'DISTINCT_LOCAL_ID_VERIFIED_UNDER_SIGNED_PROCEDURE'

    # Reject managed or otherwise non-empty targets *before* accessing source
    # data for a backup. Repeat immediately before the restore to fail closed
    # if anything appeared while source catalog and archive were collected.
    assert_target_empty(tgt)

    os.makedirs(args.workdir, exist_ok=True)
    workdir = os.path.abspath(args.workdir)
    os.chmod(workdir, 0o711)

    t_backup_start = time.monotonic()
    t_snapshot_requested = t_backup_start
    ext_allowlist = [e.strip() for e in args.extensions_allowlist.split(',') if e.strip()]

    scoped = args.mode == 'fullscope' or args.scoped_dump
    snapshot_meta = None
    source_integrity = None
    salt = integrity.fresh_salt() if scoped else None
    source_context = integrity.exported(src) if scoped else contextlib.nullcontext((src, None))
    # All scoped source reads and pg_dump share the live exported transaction.
    # Global role metadata and sequences have additional non-MVCC limitations.
    with source_context as (source_read, snapshot_meta):
        t_snapshot_ready = time.monotonic()
        head = sql(source_read, "SELECT version FROM public.flyway_schema_history WHERE success AND version IS NOT NULL "
                                "ORDER BY installed_rank DESC LIMIT 1")
        if head != args.expected_flyway:
            fail('FLYWAY_HEAD_MISMATCH', f'source={head} expected={args.expected_flyway}')
        archive = os.path.join(workdir, 'production.dump')
        dump_args, scope_info = (scoped_dump_args(source_read, archive) if scoped else
                                 (['pg_dump', '-Fc', '-f', archive],
                                  {'selection': 'legacy_synthetic_only'}))
        if scoped:
            schemas = os.environ['G1_APPROVED_DUMP_SCHEMAS'].split(',')
            source_integrity = integrity.collect(source_read, schemas, salt)
            dump_args += ['--snapshot=' + source_read['snapshot']]
        t_dump_start = time.monotonic()
        must(dump_args, 'BACKUP_FAILED', env=source_read['env'], capture=False)
        t_dump_end = time.monotonic()
        if os.path.getsize(archive) == 0:
            fail('EMPTY_BACKUP')
        if authorized_local is not None and os.path.getsize(archive) > authorized_local['max_archive_bytes']:
            fail('AUTHORIZED_ARCHIVE_SIZE_LIMIT_EXCEEDED')
        with open(archive, 'rb') as stream:
            sha = hashlib.file_digest(stream, 'sha256').hexdigest()
        backup_utc = datetime.now(timezone.utc).isoformat(timespec='seconds')
        t_backup_end = time.monotonic()

        cat = capture_source_catalog(source_read, workdir)
        manifest_sql, manifest_meta = build_roles_manifest(source_read, workdir, args.roles_manifest_ref)
        _source_role_names_cache.clear()
        _source_role_names_cache.update(
            r for r in sql(source_read, "SELECT rolname FROM pg_roles WHERE rolname NOT LIKE 'pg\\_%' ORDER BY 1").splitlines() if r)
        if scoped and source_integrity['sequences'] != integrity.sequence_observations(source_read, source_integrity['inventory']):
            fail('INTEGRITY_SEQUENCE_CHANGED_DURING_SOURCE_CAPTURE')
    t_catalog_end = time.monotonic()

    # ---- target preparation ----
    assert_target_empty(tgt)
    apply_roles_meta = apply_roles_manifest(tgt, manifest_sql, workdir)
    target_roles = [r for r in sql(tgt, 'SELECT rolname FROM pg_roles ORDER BY 1').splitlines() if r]
    kept_schemas = set(cat['schemas']) - PLATFORM_EXCLUDED_SCHEMAS   # includes 'public'

    # ---- TOC + restore ----
    toc_text = parse_toc(archive)
    kept, dropped = classify_toc(toc_text, kept_schemas, target_roles, ext_allowlist)
    if scoped and dropped['platform_schema_object']:
        fail('DUMP_SCOPE_UNEXPECTED_PLATFORM_OBJECT')
    toc_path = write_toc(kept, workdir)
    t_restore_start = time.monotonic()
    restore(tgt, archive, toc_path, ext_allowlist)
    t_restore_end = time.monotonic()

    # Normalize schema ownership to source values (public exists on the target
    # with a platform-default owner; user schemas come with their dump owner).
    target_schemas = {r for r in sql(tgt, 'SELECT nspname FROM pg_namespace').splitlines() if r}
    norm_stmts = [f'ALTER SCHEMA "{s}" OWNER TO "{own}"'
                  for s, own in cat['schemas'].items()
                  if s in target_schemas and own in target_roles]
    if norm_stmts:
        must(['psql', '-X', '-v', 'ON_ERROR_STOP=1', '-d', tgt['dbname'],
              '-c', ';'.join(norm_stmts)], 'SCHEMA_OWNER_NORMALIZATION_FAILED',
             env=tgt['env'], capture=True)

    # ---- verification ----
    t_verify_start = time.monotonic()
    evidence = {
        'result': 'FULL_SCOPE_RESTORE_REHEARSAL_PASS_NOT_G1_CERTIFIED',
        'mode': args.mode,
        'source_flyway': head,
        'target_cluster_independence': target_isolation,
        'archive_scope': scope_info,
        'archive_sha256': sha,
        'archive_size_bytes': os.path.getsize(archive),
        'backup_utc': backup_utc,
        'timings_seconds': {
            'backup': round(t_backup_end - t_backup_start, 6),
            'snapshot_handshake_upper_bound': round(t_snapshot_ready - t_snapshot_requested, 6),
            'source_pre_dump_checks_and_integrity': round(t_dump_start - t_snapshot_ready, 6),
            'pg_dump': round(t_dump_end - t_dump_start, 6),
            'archive_size_and_hash': round(t_backup_end - t_dump_end, 6),
            'target_preparation': round(t_restore_start - t_catalog_end, 6),
            'source_catalog_capture': round(t_catalog_end - t_backup_end, 6),
            'restore': round(t_restore_end - t_restore_start, 6),
            'target_owner_normalization': round(t_verify_start - t_restore_end, 6),
        },
        'rpo_anchor': ('source snapshot observation; not a durable recovery point' if scoped else
                       'backup_utc (completion of legacy synthetic dump)'),
        'source_snapshot': snapshot_meta,
        'rto_measurement_scope': 'dump->restore->verify wall clock on isolated target',
        'roles_manifest': manifest_meta,
        'roles_apply': apply_roles_meta,
        'toc_kept_entries': len(kept),
        'toc_dropped': dropped,
        'extensions_allowlist': ext_allowlist,
        'excluded_platform_schemas': sorted(PLATFORM_EXCLUDED_SCHEMAS),
        'limitations': [
            'metadata-only evidence; no row data leaves the runner',
            ('scoped row multiset uses canonical PostgreSQL text and salted SHA-256; sequences are separately observed, not MVCC' if scoped else
             'legacy synthetic row-count parity uses planner estimates (ESTIMATED, 10% tolerance)'),
            'platform schema exclusions are reviewer-approved and may change only via PR review',
            'not a durable backup; custody and key ownership are separate workstreams',
            'PASS is NOT a G1 certification and authorizes no production action',
        ],
    }
    if scoped:
        with integrity.exported(tgt) as (target_read, _):
            restored_integrity = integrity.collect(target_read, schemas, salt)
            evidence['row_integrity'] = integrity.compare(source_integrity, restored_integrity)
    deltas = verify(tgt, cat, evidence)
    evidence['count_estimate_deltas_sample'] = deltas[:20]
    t_verify_end = time.monotonic()
    evidence['timings_seconds']['verify'] = round(t_verify_end - t_verify_start, 6)
    evidence['timings_seconds']['rto_total_measured'] = round(t_verify_end - t_backup_start, 6)
    if scoped:
        # Measured on one runner clock, NOT by subtracting source wall clock.
        # Before-export request to verified target is a conservative upper
        # bound on snapshot age at verification, not business data-loss RPO.
        age = t_verify_end - t_snapshot_requested
        evidence['snapshot_age'] = {
            'upper_bound_seconds_at_verification': round(age, 6),
            'method': 'MONOTONIC_BEFORE_EXPORT_TO_VERIFIED_TARGET',
            'durable_rpo_certified': False,
        }
        if authorized_local is not None and age > authorized_local['max_snapshot_age_seconds']:
            fail('AUTHORIZED_SNAPSHOT_AGE_LIMIT_EXCEEDED')

    t_archive_cleanup_start = time.monotonic()
    td = teardown(workdir)
    evidence['timings_seconds']['archive_cleanup'] = round(time.monotonic() - t_archive_cleanup_start, 6)
    if authorized_local is not None and not td['archive_destroyed']:
        fail('AUTHORIZED_ARCHIVE_CLEANUP_FAILED')
    evidence['teardown'] = td
    with open(args.evidence, 'w') as f:
        json.dump(evidence, f, indent=2)
    os.chmod(args.evidence, 0o600)

    print('FULL_SCOPE_RESTORE_REHEARSAL=PASS_NOT_G1_CERTIFIED')
    print('RTO_MEASURED_SECONDS=' + str(evidence['timings_seconds']['rto_total_measured']))
    print('G1_SECURITY_HOLD=ACTIVE')
    print('PRODUCTION_RELEASE=NO-GO')
    print('PAYMENTS=OFF')


if __name__ == '__main__':
    main()
