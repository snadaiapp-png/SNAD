#!/usr/bin/env python3
"""Targeted same-job integration: real provisioner + scoped restore engine.

No production secrets or endpoints. Uses only generated fixture data.
An independently approved production target identity policy is still required.
"""
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
from urllib.parse import quote

import g1_fullscope_restore_pipeline as pipeline
import g1_snapshot_integrity as integrity
import g1_executable_catalog as catalog
import test_fullscope_rehearsal as fixture

PG_BIN = "/usr/lib/postgresql/17/bin"
HERE = Path(__file__).resolve().parent


def require(condition, token):
    if not condition:
        raise SystemExit(token)


def test_snapshot_integrity(src, tgt, root):
    # Only synthetic local fixtures. A concurrent source commit occurs AFTER
    # exporting the snapshot and BEFORE pg_dump. Verify what was actually
    # restored, not merely what the source query returned.
    scope = ["snapshot_fixture"]
    salt = integrity.fresh_salt()
    pipeline.sql(src, """
        CREATE SCHEMA snapshot_fixture;
        CREATE TABLE snapshot_fixture.rows (id int, payload text, raw bytea, tags text[]);
        INSERT INTO snapshot_fixture.rows VALUES
          (1, NULL, decode('00ff','hex'), ARRAY['x','y']),
          (2, '', NULL, ARRAY['x,y',NULL]),
          (3, E'line\nbreak', decode('20','hex'), ARRAY['"','\\']),
          (3, E'line\nbreak', decode('20','hex'), ARRAY['"','\\']);
        CREATE TABLE snapshot_fixture.empty (id int);
        CREATE TABLE snapshot_fixture.parts (id int, value text) PARTITION BY RANGE (id);
        CREATE TABLE snapshot_fixture.part1 PARTITION OF snapshot_fixture.parts FOR VALUES FROM (0) TO (10);
        INSERT INTO snapshot_fixture.parts VALUES (1,'partition');
        CREATE SEQUENCE snapshot_fixture.counter START 11;
        SELECT nextval('snapshot_fixture.counter');
    """)
    # Reject an unreviewed type before any serialization. No row data needed.
    pipeline.sql(src, "CREATE TYPE snapshot_fixture.custom_state AS ENUM ('fixture'); "
                      "CREATE TABLE snapshot_fixture.unsupported (v snapshot_fixture.custom_state)")
    try:
        with integrity.exported(src) as (snap, _):
            try:
                integrity.collect(snap, scope, salt)
            except SystemExit as exc:
                require(str(exc) == "INTEGRITY_UNREVIEWED_TYPE_UNSUPPORTED",
                        "SNAPSHOT_UNREVIEWED_TYPE_WRONG_FAILURE")
            else:
                raise SystemExit("SNAPSHOT_UNREVIEWED_TYPE_ACCEPTED")
        print("SNAPSHOT_UNREVIEWED_TYPE_REJECTED=PASS")
    finally:
        pipeline.sql(src, "DROP TABLE snapshot_fixture.unsupported; DROP TYPE snapshot_fixture.custom_state")
    # Actual pg_dump must be stopped by the kernel file-size limit.
    capped = root / "capped-test.dump"
    result = subprocess.run(["/usr/bin/prlimit", "--fsize=64:64", "--", "pg_dump",
                             "-Fc", "--schema=snapshot_fixture", "-f", str(capped)],
                            env=src["env"], capture_output=True, timeout=30)
    require(result.returncode != 0 and (not capped.exists() or capped.stat().st_size <= 64),
            "SNAPSHOT_ARCHIVE_LIMIT_NOT_ENFORCED")
    capped.unlink(missing_ok=True)
    print("SNAPSHOT_REAL_ARCHIVE_SIZE_LIMIT=PASS")
    archive = root / "snapshot-test.dump"
    try:
        with integrity.exported(src) as (snap, _):
            before = integrity.collect(snap, scope, salt)
            pipeline.sql(src, "UPDATE snapshot_fixture.rows SET payload='concurrent change' WHERE id=1")
            require(integrity.collect(snap, scope, salt) == before, "SNAPSHOT_CONCURRENT_WRITE_LEAKED")
            pipeline.must(["pg_dump", "-Fc", "--schema=snapshot_fixture",
                           "--snapshot=" + snap["snapshot"], "-f", str(archive)],
                          "SNAPSHOT_FIXTURE_DUMP_FAILED", env=src["env"])
        with integrity.exported(src) as (now, _):
            after = integrity.collect(now, scope, salt)
        require(before["rows"] != after["rows"], "SNAPSHOT_CONCURRENT_WRITE_NOT_OBSERVED")
        pipeline.must(["pg_restore", "--exit-on-error", "--no-owner", "--no-acl",
                       "-d", tgt["dbname"], str(archive)],
                      "SNAPSHOT_FIXTURE_RESTORE_FAILED", env=tgt["env"])
        def read_target():
            with integrity.exported(tgt) as (read, _):
                return integrity.collect(read, scope, salt)

        report = integrity.compare(before, read_target())
        require(report["rows_compared"] == 5 and report["tables_compared"] == 3,
                "SNAPSHOT_PARTITION_OR_DUPLICATE_COUNT_WRONG")
        print("SNAPSHOT_CONCURRENT_COMMIT_EXCLUDED_FROM_REAL_DUMP=PASS")

        def expect_mismatch(token):
            try:
                integrity.compare(before, read_target())
            except SystemExit as exc:
                require(str(exc) == token, "SNAPSHOT_WRONG_FAILURE_TOKEN")
            else:
                raise SystemExit("SNAPSHOT_MUTATION_NOT_DETECTED")

        pipeline.sql(tgt, "UPDATE snapshot_fixture.rows SET payload='same-count mutation' WHERE id=1")
        expect_mismatch("INTEGRITY_ROW_CONTENT_MISMATCH")
        pipeline.sql(tgt, "UPDATE snapshot_fixture.rows SET payload=NULL WHERE id=1")
        integrity.compare(before, read_target())
        print("SNAPSHOT_SAME_COUNT_CONTENT_MUTATION=PASS")
        pipeline.sql(tgt, "DELETE FROM snapshot_fixture.rows WHERE ctid IN (SELECT ctid FROM snapshot_fixture.rows WHERE id=3 LIMIT 1)")
        expect_mismatch("INTEGRITY_EXACT_ROW_COUNT_MISMATCH")
        pipeline.sql(tgt, "INSERT INTO snapshot_fixture.rows SELECT * FROM snapshot_fixture.rows WHERE id=3 LIMIT 1")
        integrity.compare(before, read_target())
        print("SNAPSHOT_DUPLICATE_MULTIPLICITY_AND_DELETE=PASS")
        pipeline.sql(tgt, "SELECT nextval('snapshot_fixture.counter')")
        expect_mismatch("INTEGRITY_SEQUENCE_OBSERVATION_MISMATCH")
        print("SNAPSHOT_NON_MVCC_SEQUENCE_MISMATCH=PASS")
    finally:
        archive.unlink(missing_ok=True)
        pipeline.sql(tgt, "DROP SCHEMA IF EXISTS snapshot_fixture CASCADE")
        pipeline.sql(src, "DROP SCHEMA IF EXISTS snapshot_fixture CASCADE")
    pipeline.assert_target_empty(tgt)


def main():
    require(len(sys.argv) == 3, "INTEGRATION_ARGUMENTS_INVALID")
    root = Path(sys.argv[1]).resolve()
    target_id = sys.argv[2]
    require(target_id.isdecimal(), "INTEGRATION_TARGET_ID_INVALID")
    require(root.parent == Path("/tmp") and root.name.startswith("g1-target."),
            "INTEGRATION_ROOT_INVALID")
    require((root / "data" / "PG_VERSION").read_text().strip() == "17",
            "INTEGRATION_TARGET_VERSION_INVALID")
    for key in ("PRODUCTION_DATABASE_URL", "ISOLATED_RESTORE_DATABASE_URL",
                "G1_SOURCE_DATABASE_URL", "G1_TARGET_DATABASE_URL"):
        require(not os.environ.get(key), "INTEGRATION_PRODUCTION_CONNECTION_FORBIDDEN")
    for key in tuple(os.environ):
        if key.startswith("PG") or key.startswith("G1_APPROVED_"):
            os.environ.pop(key)
    os.environ["PATH"] = PG_BIN + ":/usr/bin:/bin"
    os.environ["PYTHONDONTWRITEBYTECODE"] = "1"
    os.umask(0o077)

    # Target was created by the real #1574 SCRAM provisioner.
    raw = (root / "pgpass").read_text(encoding="utf-8").strip().split(":")
    require(len(raw) == 5 and raw[:4] == ["127.0.0.1", "55439", "*", "g1_restore_admin"],
            "INTEGRATION_LOCAL_CREDENTIAL_INVALID")
    target = ("postgresql://g1_restore_admin:" + quote(raw[4], safe="")
              + "@127.0.0.1:55439/postgres?sslmode=disable")
    source_root = root / "source-fixture"
    source_root.mkdir(mode=0o700)
    data = source_root / "data"
    sock = source_root / "sock"
    sock.mkdir(mode=0o700)
    started = False
    complete = False
    try:
        subprocess.run(["initdb", "-D", str(data), "-U", fixture.ADMIN,
                        "--auth=trust", "-E", "UTF8", "--locale=C"],
                       check=True, capture_output=True)
        subprocess.run(["pg_ctl", "-D", str(data), "-o",
                        f"-p {fixture.PG_PORT} -k {sock} -c listen_addresses=127.0.0.1",
                        "-l", str(source_root / "server.log"), "-w", "-t", "30", "start"],
                       check=True, capture_output=True)
        started = True
        fixture.build_synthetic_source()
        fixture.sql("""CREATE FUNCTION public.g1_review_fixture() RETURNS integer
            LANGUAGE sql SECURITY DEFINER SET search_path=pg_catalog AS 'SELECT 1';
            REVOKE EXECUTE ON FUNCTION public.g1_review_fixture() FROM PUBLIC;
            GRANT EXECUTE ON FUNCTION public.g1_review_fixture() TO sanad;
            GRANT audit_writer TO sanad WITH ADMIN FALSE, INHERIT FALSE, SET FALSE;""",
            db="syn_source")
        source = fixture.local_url("syn_source") + "?sslmode=disable"
        src = pipeline.parse_db_url(source, "synthetic source", sslmode="disable")
        tgt = pipeline.parse_db_url(target, "synthetic target", sslmode="disable")
        # This is a synthetic assertion, NOT a protected approval. The
        # production guard remains unchanged and still requires its own ID.
        os.environ["G1_APPROVED_TARGET_SYSTEM_ID"] = target_id
        require(pipeline.assert_isolated_target_cluster(src, tgt) == "DISTINCT_AND_APPROVED",
                "INTEGRATION_CLUSTER_SEPARATION_FAILED")
        pipeline.assert_target_empty(tgt)
        test_snapshot_integrity(src, tgt, source_root)
        require(fixture.sql("SELECT count(*) FROM auth.users", db="syn_source")
                .stdout.decode().strip() == "1", "INTEGRATION_EXCLUDED_FIXTURE_MISSING")

        def run_case(name, scope, expected_token=None):
            work = source_root / name
            evidence = source_root / (name + ".json")
            env = dict(os.environ, G1_SOURCE_DATABASE_URL=source,
                       G1_TARGET_DATABASE_URL=target)
            if scope is None:
                env.pop("G1_APPROVED_DUMP_SCHEMAS", None)
            else:
                env["G1_APPROVED_DUMP_SCHEMAS"] = scope
            proc = subprocess.run(
                [sys.executable, str(HERE / "g1_fullscope_restore_pipeline.py"),
                 "--mode", "synthetic", "--scoped-dump", "--workdir", str(work),
                 "--evidence", str(evidence), "--expected-flyway", "20261111.1"],
                env=env, capture_output=True)
            if expected_token:
                require(proc.returncode != 0 and expected_token.encode() in proc.stderr
                        and not (work / "production.dump").exists()
                        and not evidence.exists(), "INTEGRATION_NEGATIVE_GUARD_FAILED:" + name)
                pipeline.assert_target_empty(tgt)
                return None
            if proc.returncode != 0 or not evidence.is_file():
                # Emit only the pipeline's structured failure token, never raw DB text.
                lines = proc.stderr.decode("utf-8", errors="replace").splitlines()
                token = lines[-1].split(":", 1)[0] if lines else ""
                if not re.fullmatch(r"[A-Z][A-Z0-9_]{3,80}", token):
                    token = "UNCLASSIFIED"
                raise SystemExit("INTEGRATION_SCOPED_RESTORE_FAILED:" + token)
            return json.loads(evidence.read_text(encoding="utf-8"))

        run_case("missing-approval", None, "DUMP_SCOPE_APPROVAL_MISSING_OR_INVALID")
        run_case("invalid-managed-scope", "public,audit,auth",
                 "DUMP_SCOPE_APPROVAL_MISSING_OR_INVALID")
        run_case("catalog-mismatch", "public", "DUMP_SCOPE_CATALOG_MISMATCH")
        # Exercise the database-wide large-object fail-closed guard.
        fixture.sql("SELECT lo_create(0)", db="syn_source")
        run_case("large-object", "public,audit", "DUMP_SCOPE_LARGE_OBJECTS_REQUIRE_REVIEW")
        fixture.sql("SELECT lo_unlink(oid) FROM pg_largeobject_metadata", db="syn_source")

        result = run_case("scoped-restore", "public,audit")
        require(result["row_integrity"]["result"] == "MATCH"
                and result["row_integrity"]["row_counts"] == "EXACT"
                and result["source_snapshot"]["snapshot_observed_utc"],
                "INTEGRATION_SNAPSHOT_INTEGRITY_UNVERIFIED")
        print("SCOPED_PIPELINE_TRANSACTION_CONSISTENT_INTEGRITY=PASS")
        age = result["snapshot_age"]
        phases = result["timings_seconds"]
        require(age["method"] == "MONOTONIC_BEFORE_EXPORT_TO_VERIFIED_TARGET"
                and age["upper_bound_seconds_at_verification"] > 0
                and not age["durable_rpo_certified"]
                and age["upper_bound_seconds_at_verification"] == phases["rto_total_measured"],
                "INTEGRATION_SNAPSHOT_AGE_EVIDENCE_INVALID")
        require(all(phases[key] >= 0 for key in ("snapshot_handshake_upper_bound",
                "source_pre_dump_checks_and_integrity", "pg_dump", "archive_size_and_hash",
                "source_catalog_capture", "target_preparation", "restore",
                "target_owner_normalization", "verify", "archive_cleanup")),
                "INTEGRATION_PHASE_EVIDENCE_INVALID")
        require(abs(sum(phases[key] for key in ("snapshot_handshake_upper_bound",
                "source_pre_dump_checks_and_integrity", "pg_dump", "archive_size_and_hash",
                "source_catalog_capture", "target_preparation", "restore",
                "target_owner_normalization", "verify")) - phases["rto_total_measured"]) < 0.001,
                "INTEGRATION_PHASE_TOTAL_MISMATCH")
        print("SCOPED_PIPELINE_MONOTONIC_PHASE_AND_SNAPSHOT_AGE_EVIDENCE=PASS")
        print(json.dumps({"timings_seconds": phases, "snapshot_age": age}, sort_keys=True))
        require(result["archive_scope"]["selection"] == "explicit_schema_allowlist_at_dump"
                and result["archive_scope"]["schema_count"] == 2
                and result["toc_dropped"]["platform_schema_object"] == 0,
                "INTEGRATION_ARCHIVE_SCOPE_UNVERIFIED")
        for key in ("rls_parity", "grants_parity", "ownership_parity", "default_acl_parity"):
            require(result[key]["result"] == "EXACT", "INTEGRATION_PARITY_FAILED:" + key)
        require(pipeline.sql(tgt, "SELECT count(*) FROM pg_auth_members am "
                                  "JOIN pg_roles m ON m.oid=am.member "
                                  "JOIN pg_roles g ON g.oid=am.roleid "
                                  "WHERE m.rolname='sanad' AND g.rolname='audit_writer'") == "1",
                "INTEGRATION_ROLE_MEMBERSHIP_NOT_RESTORED")
        print("SCOPED_ROLE_MEMBERSHIP_PARITY=PASS")
        require(result["executable_catalog"]["routine_trigger_schema_acl_extension_parity"] == "EXACT"
                and result["executable_catalog"]["application_membership_options"] == "MATCH_NORMALIZED_GRANTOR",
                "INTEGRATION_EXECUTABLE_CATALOG_MISSING")
        scope = ["public","audit"]
        with integrity.exported(src) as (snap, _):
            src_exec, src_roles = catalog.executable(snap,scope),catalog.role_catalog(snap)
        approved = {"executable_catalog_sha256":catalog.digest(src_exec),
                    "role_catalog_sha256":catalog.digest(src_roles)}
        review = catalog.review(src_exec,src_roles,approved)
        require(review["security_definer_count"] == 1
                and review["definer_public_execute"] == 0
                and review["definer_without_explicit_search_path"] == 0,
                "INTEGRATION_DEFINER_REVIEW_INCOMPLETE")

        def reject_target(token):
            try:
                with integrity.exported(tgt) as (snap, _):
                    catalog.verify(src_exec,src_roles,catalog.executable(snap,scope),catalog.role_catalog(snap))
            except SystemExit as exc:
                require(str(exc) == token, "INTEGRATION_CATALOG_FAILURE_TOKEN_WRONG")
            else:
                raise SystemExit("INTEGRATION_CATALOG_MUTATION_ACCEPTED")

        pipeline.sql(tgt, "GRANT EXECUTE ON FUNCTION public.g1_review_fixture() TO PUBLIC")
        reject_target("RECOVERY_EXECUTABLE_OR_SCHEMA_ACL_PARITY_MISMATCH")
        pipeline.sql(tgt, "REVOKE EXECUTE ON FUNCTION public.g1_review_fixture() FROM PUBLIC")
        pipeline.sql(tgt, "ALTER FUNCTION public.g1_review_fixture() RESET search_path")
        reject_target("RECOVERY_EXECUTABLE_OR_SCHEMA_ACL_PARITY_MISMATCH")
        pipeline.sql(tgt, "ALTER FUNCTION public.g1_review_fixture() SET search_path=pg_catalog")
        pipeline.sql(tgt, "GRANT audit_writer TO sanad WITH SET TRUE")
        reject_target("RECOVERY_ROLE_MEMBERSHIP_OPTION_MISMATCH")
        pipeline.sql(tgt, "GRANT audit_writer TO sanad WITH SET FALSE")
        with integrity.exported(tgt) as (snap, _):
            catalog.verify(src_exec,src_roles,catalog.executable(snap,scope),catalog.role_catalog(snap))
        pipeline.sql(src, "ALTER FUNCTION public.g1_review_fixture() RESET search_path")
        try:
            with integrity.exported(src) as (snap, _):
                catalog.review(catalog.executable(snap,scope),catalog.role_catalog(snap),approved)
        except SystemExit as exc:
            require(str(exc) == "RECOVERY_SIGNED_EXECUTABLE_CATALOG_SHA256_MISMATCH",
                    "INTEGRATION_SIGNED_CATALOG_FAILURE_TOKEN_WRONG")
        else:
            raise SystemExit("INTEGRATION_CHANGED_SOURCE_CATALOG_ACCEPTED")
        finally:
            pipeline.sql(src, "ALTER FUNCTION public.g1_review_fixture() SET search_path=pg_catalog")
        print("SCOPED_REAL_DEFINER_ACL_SEARCH_PATH_MEMBERSHIP_AND_REVIEW_MUTATIONS=PASS")
        # A real catalog-only role, not the privileged restore fixture reader.
        import g1_catalog_review_intake as intake
        from test_g1_recovery_policy import RecoveryPolicyTests
        fixture.sql("CREATE ROLE g1_metadata_fixture LOGIN; "
                    "GRANT EXECUTE ON FUNCTION pg_catalog.pg_control_system() TO g1_metadata_fixture;",
                    db="syn_source")
        metadata_env = dict(src["env"], PGUSER="g1_metadata_fixture",
                            PGOPTIONS="-c default_transaction_read_only=on -c search_path=pg_catalog")
        metadata_env.pop("PGPASSWORD",None)
        metadata_conn = {"env":metadata_env}
        # Fixture-only diagnostic: the shared production query helper suppresses
        # stderr. Preserve the original failure and expose the real SQLSTATE on
        # this explicitly synthetic local source, never on a production source.
        original_query = integrity.query
        def diagnosed_query(conn, statement):
            try:
                return original_query(conn, statement)
            except SystemExit as exc:
                if str(exc) == "SNAPSHOT_QUERY_FAILED" and conn.get("env",{}).get("PGUSER") == "g1_metadata_fixture":
                    probe = subprocess.run(integrity.import_args(conn,statement)[:1] +
                        ["-v","VERBOSITY=verbose"] + integrity.import_args(conn,statement)[1:],
                        env=integrity.env_for(conn),capture_output=True,text=True,timeout=30)
                    print("METADATA_FIXTURE_FAILED_QUERY=" + " ".join(statement.split())[:1600],flush=True)
                    print("METADATA_FIXTURE_POSTGRES_ERROR=" + probe.stderr[:2000],flush=True)
                raise
        integrity.query = diagnosed_query
        signing = RecoveryPolicyTests("test_valid_signature_and_run_binding")
        RecoveryPolicyTests.setUpClass()
        try:
            signing.setUp()
            signing.policy.update(source_host=src["host"],source_port=int(src["port"]),
                                  source_database=src["dbname"],
                                  source_system_id=pipeline.sql(src,"SELECT system_identifier::text FROM pg_control_system()"),
                                  schemas=scope)
            request = {**signing.policy,"source_user":"g1_metadata_fixture"}
            # A fixture-only local trust connection is deliberately not TLS;
            # the production CLI always requires verify-full.
            bundle = intake.collect(metadata_conn,request,require_tls=False,enforce_window=False)
            # Exercise the V2 backend guard against a real PostgreSQL 17
            # snapshot; this local fixture is NOT a Supavisor network proxy.
            pooler_fixture_request = {**request, "version": 2,
                "connection_mode": "SUPAVISOR_SESSION",
                "connection_host": "aws-0-eu-central-1.pooler.supabase.com",
                "connection_user": "g1_metadata_fixture.abcdefghijklmnopqrst"}
            transport_bundle = intake.collect(metadata_conn,pooler_fixture_request,
                                               require_tls=False,enforce_window=False)
            require(transport_bundle["summary"]["source_host"] == request["source_host"]
                    and transport_bundle["summary"]["metadata_reader"] == request["source_user"]
                    and transport_bundle["summary"]["connection_user"] ==
                        pooler_fixture_request["connection_user"]
                    and transport_bundle["summary"]["connection_host"] ==
                        pooler_fixture_request["connection_host"]
                    and transport_bundle["summary"]["executable_catalog_sha256"] ==
                        bundle["summary"]["executable_catalog_sha256"]
                    and transport_bundle["summary"]["role_catalog_sha256"] ==
                        bundle["summary"]["role_catalog_sha256"],
                    "INTAKE_TRANSPORT_SUMMARY_OR_DIGEST_MISMATCH")
            for wrong in ({"source_user":pooler_fixture_request["connection_user"]},
                          {"source_system_id":"1"}):
                try:
                    intake.collect(metadata_conn,{**pooler_fixture_request,**wrong},
                                   require_tls=False,enforce_window=False)
                except SystemExit as exc:
                    require(str(exc)=="CATALOG_INTAKE_SESSION_IDENTITY_MISMATCH",
                            "INTAKE_BACKEND_IDENTITY_DENIAL_WRONG_TOKEN")
                else:
                    raise SystemExit("INTAKE_WRONG_BACKEND_IDENTITY_ACCEPTED")
            print("SCOPED_METADATA_REAL_PG17_BACKEND_IDENTITY_GUARD=PASS")
            with integrity.exported(src) as (snap,_):
                require(bundle["summary"]["executable_catalog_sha256"] ==
                        catalog.digest(catalog.executable(snap,scope)) and
                        bundle["summary"]["role_catalog_sha256"] ==
                        catalog.digest(catalog.role_catalog(snap)),
                        "INTAKE_READER_CANONICAL_DIGEST_MISMATCH")
            try:
                integrity.query(metadata_conn,"SELECT * FROM public.tenants")
            except SystemExit as exc:
                require(str(exc)=="SNAPSHOT_QUERY_FAILED","INTAKE_READ_DENIAL_WRONG_TOKEN")
            else:
                raise SystemExit("INTAKE_READER_APPLICATION_ROWS_ACCESSIBLE")
            try:
                intake.collect(metadata_conn,request,require_tls=True,enforce_window=False)
            except SystemExit as exc:
                require(str(exc)=="CATALOG_INTAKE_SESSION_IDENTITY_MISMATCH","INTAKE_TLS_DENIAL_WRONG_TOKEN")
            else:
                raise SystemExit("INTAKE_UNENCRYPTED_CONNECTION_ACCEPTED")
            for key in ("executable_catalog_sha256","role_catalog_sha256"):
                signing.policy[key] = bundle["summary"][key]
            signing.sign()
            result_v4=intake.verify_v4(bundle,signing.env,signing.now)
            require(result_v4["result"]=="V4_SIGNATURE_AND_CATALOG_BINDING_VALID_NOT_AUTHORIZATION"
                    and not result_v4["restore_authorized"],"INTAKE_V4_RESULT_INVALID")
            # Grant a single column read: the real metadata-only guard must fail.
            fixture.sql("GRANT SELECT(name) ON public.tenants TO g1_metadata_fixture",db="syn_source")
            try:
                intake.collect(metadata_conn,request,require_tls=False,enforce_window=False)
            except SystemExit as exc:
                require(str(exc)=="CATALOG_INTAKE_APPLICATION_TABLE_PRIVILEGE","INTAKE_PRIVILEGE_DENIAL_WRONG_TOKEN")
            else:
                raise SystemExit("INTAKE_COLUMN_READ_PRIVILEGE_ACCEPTED")
            finally:
                fixture.sql("REVOKE SELECT(name) ON public.tenants FROM g1_metadata_fixture",db="syn_source")
            # Ensure the corrected type-filtered query still rejects real
            # sequence rights; fixtures contain tables, indexes and TOAST too.
            fixture.sql("GRANT USAGE ON SEQUENCE public.system_events_id_seq TO g1_metadata_fixture",db="syn_source")
            try:
                intake.collect(metadata_conn,request,require_tls=False,enforce_window=False)
            except SystemExit as exc:
                require(str(exc)=="CATALOG_INTAKE_APPLICATION_SEQUENCE_PRIVILEGE","INTAKE_SEQUENCE_DENIAL_WRONG_TOKEN")
            else:
                raise SystemExit("INTAKE_SEQUENCE_PRIVILEGE_ACCEPTED")
            finally:
                fixture.sql("REVOKE USAGE ON SEQUENCE public.system_events_id_seq FROM g1_metadata_fixture",db="syn_source")
            restored_bundle=intake.collect(metadata_conn,request,require_tls=False,enforce_window=False)
            require(restored_bundle["summary"]["executable_catalog_sha256"]==bundle["summary"]["executable_catalog_sha256"]
                    and restored_bundle["summary"]["role_catalog_sha256"]==bundle["summary"]["role_catalog_sha256"],
                    "INTAKE_SEQUENCE_REVOKE_RECOVERY_MISMATCH")
            print("SCOPED_METADATA_SEQUENCE_PRIVILEGE_REJECTED_AND_REVOKE_RECOVERED=PASS")
        finally:
            integrity.query = original_query
            RecoveryPolicyTests.tearDownClass()
            fixture.sql("REVOKE EXECUTE ON FUNCTION pg_catalog.pg_control_system() FROM g1_metadata_fixture; "
                        "DROP ROLE g1_metadata_fixture;",db="syn_source")
        print("SCOPED_METADATA_ONLY_READER_REAL_CATALOG_HASHES_AND_V4_SIGNATURE=PASS")
        print("SCOPED_METADATA_READER_COLUMN_ACCESS_AND_NON_TLS_REJECTED=PASS")

        require(pipeline.sql(tgt, "SELECT count(*) FROM public.tenants") == "2",
                "INTEGRATION_RESTORED_ROWS_MISMATCH")
        require(pipeline.sql(tgt, "SELECT count(*) FROM pg_namespace "
                                  "WHERE nspname IN ('auth','storage','extensions')") == "0",
                "INTEGRATION_PLATFORM_SCHEMA_RESTORED")
        require(result["teardown"]["archive_destroyed"] is True,
                "INTEGRATION_ARCHIVE_TEARDOWN_FAILED")
        complete = True
    finally:
        if started or (data / "postmaster.pid").exists():
            subprocess.run(["pg_ctl", "-D", str(data), "-m", "fast", "-w", "-t", "30", "stop"],
                           check=True, capture_output=True)
        require(not (data / "postmaster.pid").exists(), "INTEGRATION_SOURCE_STILL_RUNNING")
        shutil.rmtree(source_root)
        require(not source_root.exists(), "INTEGRATION_SOURCE_RESIDUE")
    require(complete, "INTEGRATION_INCOMPLETE")
    print("SAME_JOB_SCOPED_EPHEMERAL_INTEGRATION=PASS_NOT_G1_CERTIFIED")


if __name__ == "__main__":
    main()
