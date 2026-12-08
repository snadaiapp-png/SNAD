#!/usr/bin/env python3
"""Protected candidate: restore an independently authorized source into the
already-provisioned private PG17 target. No credentials in argv or artifacts.
No direct invocation is authorized by a successful CI test.
"""
import contextlib
import hashlib
import io
import json
import os
import pwd
import re
import resource
import subprocess
import sys
import time
from pathlib import Path
from urllib.parse import urlsplit, parse_qs, unquote, quote

import g1_fullscope_restore_pipeline as pipeline
from g1_recovery_policy import load_policy, decode, require, PolicyError


def verify_target(root, local_id, account):
    require(root.parent == Path("/tmp") and root.name.startswith("g1-target.")
            and re.fullmatch(r"[0-9]+", local_id), "RECOVERY_TARGET_CONTEXT_INVALID")
    require(root.stat().st_uid == os.getuid() and root.stat().st_mode & 0o777 == 0o711,
            "RECOVERY_TARGET_ROOT_PERMISSION_INVALID")
    private = root / "private"
    target_root = root / "target"
    require(re.fullmatch(r"g1pg[a-f0-9]{12}", account), "RECOVERY_TARGET_ACCOUNT_INVALID")
    target_uid = pwd.getpwnam(account).pw_uid
    require(target_uid not in (0, os.getuid()) and private.stat().st_uid == os.getuid()
            and private.stat().st_mode & 0o777 == 0o700
            and target_root.stat().st_uid == target_uid and target_root.stat().st_mode & 0o777 == 0o700,
            "RECOVERY_OS_IDENTITY_ISOLATION_INVALID")
    def restricted(*args):
        return subprocess.check_output(["sudo", "-n", "-u", account, "env", "-i",
                                        "PATH=/usr/lib/postgresql/17/bin:/usr/bin:/bin",
                                        "LC_ALL=C", "setpriv", "--no-new-privs", *args], text=True, stderr=subprocess.DEVNULL,
                                       env={"PATH": "/usr/bin:/bin:/usr/sbin:/sbin", "LC_ALL": "C"})
    pid = restricted("head", "-n1", str(target_root / "data" / "postmaster.pid")).strip()
    require(re.fullmatch(r"[1-9][0-9]*", pid) and Path("/proc", pid).stat().st_uid == target_uid,
            "RECOVERY_POSTMASTER_UID_MISMATCH")
    status = Path("/proc", pid, "status").read_text()
    require(re.search(r"^NoNewPrivs:\s*1\s*$", status, re.M)
            and re.search(r"^Seccomp:\s*2\s*$", status, re.M),
            "RECOVERY_TARGET_EXECUTION_RESTRICTIONS_MISSING")
    # Kernel filter mode alone does not prove the expected policy. The live
    # backend probe checks the specific filesystem and socket denials.
    subprocess.run([sys.executable, str(Path(__file__).with_name("g1_sandbox_probe.py")),
                    str(root), account], check=True, timeout=40,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                   env={"PATH":"/usr/bin:/bin","LC_ALL":"C"})
    # Recheck the effective top-of-chain rules immediately before source access.
    for executable, expected in (
        ("iptables", [
            f"-A OUTPUT -m owner --uid-owner {target_uid} -m conntrack --ctstate ESTABLISHED -j ACCEPT",
            f"-A OUTPUT -m owner --uid-owner {target_uid} -j REJECT --reject-with icmp-port-unreachable",
        ]),
        ("ip6tables", [
            f"-A OUTPUT -m owner --uid-owner {target_uid} -j REJECT --reject-with icmp6-port-unreachable",
        ]),
    ):
        rules = subprocess.check_output(["sudo", "-n", executable, "-w", "-S", "OUTPUT"],
                                        text=True, stderr=subprocess.DEVNULL).splitlines()
        actual = [rule for rule in rules if rule.startswith("-A OUTPUT ")]
        require(actual[:len(expected)] == expected, "RECOVERY_TARGET_EGRESS_RULES_MISMATCH")
    mount = subprocess.check_output(["findmnt", "-n", "-o", "FSTYPE,OPTIONS",
                                     "--mountpoint", str(root)], text=True).strip().split()
    require(len(mount) == 2 and mount[0] == "tmpfs"
            and {"noswap", "nodev", "nosuid", "noexec"} <= set(mount[1].split(",")),
            "RECOVERY_TARGET_STORAGE_INVALID")
    require(len(Path("/proc/swaps").read_text().splitlines()) == 1,
            "RECOVERY_HOST_SWAP_ACTIVE_OR_UNKNOWN")
    require(resource.getrlimit(resource.RLIMIT_CORE)[0] == 0, "RECOVERY_CORE_DUMP_ENABLED")
    require(restricted("cat", str(target_root / "data" / "PG_VERSION")).strip() == "17",
            "RECOVERY_TARGET_VERSION_INVALID")
    ctl = restricted("/usr/lib/postgresql/17/bin/pg_controldata", str(target_root / "data"))
    match = re.search(r"^Database system identifier:\s*(\d+)\s*$", ctl, re.M)
    require(match is not None and match.group(1) == local_id,
            "RECOVERY_LOCAL_SYSTEM_IDENTIFIER_MISMATCH")


def main():
    if len(sys.argv) == 5 and sys.argv[1] == '--target-preflight':
        for key in ('G1_RECOVERY_READONLY_DATABASE_URL', 'G1_SOURCE_DATABASE_URL', 'PRODUCTION_DATABASE_URL', 'G1_RECOVERY_POLICY_B64'):
            require(not os.environ.get(key), 'PRODUCTION_SECRET_FORBIDDEN_IN_PREFLIGHT')
        verify_target(Path(sys.argv[2]).resolve(), sys.argv[3], sys.argv[4])
        print('PROTECTED_TARGET_INDEPENDENT_RECHECK=PASS')
        return
    start = time.monotonic()
    policy, digest = load_policy()
    require(len(sys.argv) == 4, 'RECOVERY_ARGUMENTS_INVALID')
    root = Path(sys.argv[1]).resolve()
    local_id, account = sys.argv[2:4]
    verify_target(root, local_id, account)
    private = root / 'private'
    raw = os.environ.get("G1_RECOVERY_READONLY_DATABASE_URL", "")
    require(raw and not any(os.environ.get(k) for k in (
        "PRODUCTION_DATABASE_URL", "ISOLATED_RESTORE_DATABASE_URL",
        "G1_SOURCE_DATABASE_URL", "G1_TARGET_DATABASE_URL")),
        "RECOVERY_DEDICATED_SOURCE_CREDENTIAL_REQUIRED")
    p = urlsplit(raw)
    require(p.scheme in ("postgres", "postgresql")
            and p.hostname == policy["source_host"]
            and (p.port or 5432) == policy["source_port"]
            and unquote(p.username or "") == policy["source_user"]
            and unquote(p.path.lstrip("/")) == policy["source_database"]
            and bool(p.password) and not p.fragment
            and parse_qs(p.query, strict_parsing=True) in ({}, {"sslmode": ["verify-full"]}),
            "RECOVERY_SOURCE_ENDPOINT_MISMATCH")
    ca = decode(os.environ, "G1_RECOVERY_SOURCE_CA_PEM_B64", 65536)
    require(hashlib.sha256(ca).hexdigest() == policy["source_ca_sha256"],
            "RECOVERY_SOURCE_CA_MISMATCH")
    work = private / "production-work"
    work.mkdir(mode=0o700)
    ca_path = work / "source-ca.pem"
    ca_path.write_bytes(ca)
    ca_path.chmod(0o600)
    clean_env = {"PATH": "/usr/lib/postgresql/17/bin:/usr/bin:/bin",
                 "HOME": str(private), "LC_ALL": "C", "TMPDIR": str(private),
                 "PGCONNECT_TIMEOUT": "15", "PGAPPNAME": "g1_recovery_rehearsal"}
    source_env = dict(clean_env, PGHOST=policy["source_host"],
                      PGPORT=str(policy["source_port"]), PGUSER=policy["source_user"],
                      PGPASSWORD=unquote(p.password), PGDATABASE=policy["source_database"],
                      PGSSLMODE="verify-full", PGSSLROOTCERT=str(ca_path),
                      PGOPTIONS="-c default_transaction_read_only=on -c lock_timeout=10000")
    src = {"env": source_env, "host": policy["source_host"], "user": policy["source_user"],
           "port": str(policy["source_port"]), "dbname": policy["source_database"],
           "url": raw}
    pgpass = (root / "pgpass").read_text().strip().split(":")
    require(len(pgpass) == 5 and pgpass[:4] ==
            ["127.0.0.1", "55439", "*", "g1_restore_admin"],
            "RECOVERY_LOCAL_CREDENTIAL_INVALID")
    tgt = {"env": dict(clean_env, PGHOST="127.0.0.1", PGPORT="55439",
                       PGUSER="g1_restore_admin", PGPASSWORD=pgpass[4],
                       PGDATABASE="postgres", PGSSLMODE="disable"),
           "host": "127.0.0.1", "user": "g1_restore_admin", "port": "55439",
           "dbname": "postgres", "url": "postgresql://g1_restore_admin@127.0.0.1:55439/postgres"}
    pipeline.REDACT_DB_ERRORS = True
    pipeline.connection_guards("fullscope", src, tgt)
    pipeline.assert_target_empty(tgt)
    require(pipeline.sql(tgt, "SHOW unix_socket_directories") == "",
            "RECOVERY_TARGET_UNIX_LISTENER_NOT_DISABLED")
    require(pipeline.sql(tgt, "SELECT system_identifier::text FROM pg_control_system()") == local_id,
            "RECOVERY_TARGET_ID_MISMATCH")
    require(pipeline.sql(src, "SELECT system_identifier::text FROM pg_control_system()") ==
            policy["source_system_id"] and local_id != policy["source_system_id"],
            "RECOVERY_SOURCE_ID_MISMATCH")
    # Verify that this credential is the approved dedicated non-admin reader.
    # Read-only transactions are also enforced on every source connection.
    require(pipeline.sql(src, "SHOW transaction_read_only") == "on"
            and pipeline.sql(src, "SELECT current_user") == policy["source_user"]
            and pipeline.sql(src, "SELECT count(*) FROM pg_roles WHERE rolname=current_user "
                                  "AND NOT (rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication)") == "1",
            "RECOVERY_SOURCE_ROLE_NOT_READONLY")
    schemas = ",".join("'" + n + "'" for n in policy["schemas"])
    require(pipeline.sql(src, "SELECT count(*) FROM pg_namespace n WHERE n.nspname IN (" +
                         schemas + ") AND has_schema_privilege(n.oid,'CREATE')") == "0",
            "RECOVERY_SOURCE_SCHEMA_WRITE_PRIVILEGE")
    require(pipeline.sql(src, "SELECT count(*) FROM pg_class c JOIN pg_namespace n "
                         "ON n.oid=c.relnamespace WHERE n.nspname IN (" + schemas +
                         ") AND c.relkind IN ('r','p','v','m','f') AND "
                         "(has_table_privilege(c.oid,'INSERT,UPDATE,DELETE,TRUNCATE,TRIGGER') OR "
                         "has_any_column_privilege(c.oid,'INSERT,UPDATE'))") == "0",
            "RECOVERY_SOURCE_TABLE_WRITE_PRIVILEGE")
    require(pipeline.sql(src, "SELECT count(*) FROM pg_class c JOIN pg_namespace n "
                         "ON n.oid=c.relnamespace WHERE n.nspname IN (" + schemas +
                         ") AND c.relkind='S' AND has_sequence_privilege(c.oid,'USAGE,UPDATE')") == "0",
            "RECOVERY_SOURCE_SEQUENCE_WRITE_PRIVILEGE")
    # Membership capable of SET ROLE is a separate privilege from INHERIT.
    # No arbitrary inherited roles accepted; permit only the built-in reader.
    require(pipeline.sql(src, "SELECT count(*) FROM pg_roles WHERE rolname <> current_user "
                         "AND rolname <> 'pg_read_all_data' AND pg_has_role(oid,'MEMBER')") == "0",
            "RECOVERY_SOURCE_MEMBERSHIP_NOT_APPROVED")
    require(pipeline.sql(src, "SELECT count(*) FROM pg_class c JOIN pg_namespace n "
                         "ON n.oid=c.relnamespace WHERE n.nspname IN (" + schemas +
                         ") AND c.relkind='f'") == "0", "RECOVERY_FOREIGN_TABLE_REQUIRES_REVIEW")
    # Capacity is a conservative preflight estimate, not proof of WAL/temp
    # peak usage. The tmpfs itself imposes a hard physical budget.
    size = int(pipeline.sql(src, "SELECT coalesce(sum(pg_total_relation_size(c.oid)),0)::bigint "
                            "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                            "WHERE n.nspname IN (" + schemas + ") AND c.relkind IN ('r','m','S')"))
    require(size <= policy["max_source_bytes"], "RECOVERY_SOURCE_SIZE_LIMIT_EXCEEDED")
    os.environ["G1_APPROVED_DUMP_SCHEMAS"] = ",".join(policy["schemas"])
    evidence = work / "pipeline-evidence.json"
    # Suppress any raw output from database execution. Only whitelisted
    # metadata is emitted after the enclosing shell confirms target teardown.
    with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
        pipeline.main(["--mode", "fullscope", "--workdir", str(work),
                       "--evidence", str(evidence), "--expected-flyway", policy["flyway"],
                       "--extensions-allowlist", ",".join(policy["extensions"])],
                      authorized_local={"source": src, "target": tgt,
                                        "source_system_id": policy["source_system_id"],
                                        "local_system_id": local_id,
                                        "max_archive_bytes": policy["max_archive_bytes"],
                                        "max_snapshot_age_seconds": policy["max_snapshot_age_seconds"],
                                        "executable_catalog_sha256": policy["executable_catalog_sha256"],
                                        "role_catalog_sha256": policy["role_catalog_sha256"]})
    result = json.loads(evidence.read_text())
    elapsed = time.monotonic() - start
    require(elapsed <= policy["max_rehearsal_seconds"], "RECOVERY_REHEARSAL_DEADLINE_EXCEEDED")
    age = result.get("snapshot_age", {})
    require(age.get("method") == "MONOTONIC_BEFORE_EXPORT_TO_VERIFIED_TARGET"
            and type(age.get("upper_bound_seconds_at_verification")) in (float, int)
            and 0 <= age["upper_bound_seconds_at_verification"] <= policy["max_snapshot_age_seconds"],
            "RECOVERY_SNAPSHOT_AGE_LIMIT_EXCEEDED")
    load_policy()  # Reject a rehearsal that ran beyond the approved window.
    require(result["teardown"]["archive_destroyed"] is True, "RECOVERY_ARCHIVE_NOT_REMOVED")
    row_integrity = result.get("row_integrity", {})
    require(row_integrity.get("result") == "MATCH"
            and row_integrity.get("method") == "SALTED_SHA256_SORTED_ROW_MULTISET"
            and row_integrity.get("row_counts") == "EXACT"
            and result.get("source_snapshot", {}).get("snapshot_observed_utc"),
            "RECOVERY_EXACT_LOGICAL_INTEGRITY_NOT_VERIFIED")
    executable = result.get("executable_catalog", {})
    review = result.get("signed_catalog_review", {})
    require(review.get("source_catalog_bound_to_signed_review") is True
            and executable.get("routine_trigger_schema_acl_extension_parity") == "EXACT"
            and executable.get("application_membership_options") == "MATCH_NORMALIZED_GRANTOR"
            and executable.get("target_application_roles") == "NOLOGIN_NO_ELEVATED_ATTRIBUTES",
            "RECOVERY_SIGNED_EXECUTABLE_CATALOG_PARITY_NOT_VERIFIED")
    for k in ("rls_parity", "grants_parity", "ownership_parity", "default_acl_parity"):
        require(result[k]["result"] == "EXACT", "RECOVERY_CATALOG_PARITY_FAILED")
    print(json.dumps({
        "scope": "LIMITED_PRODUCTION_DERIVED_RESTORE_REHEARSAL",
        "result": "PASS_NOT_G1_CERTIFIED",
        "policy_sha256": digest, "source_sha": policy["sha"],
        "run_id": policy["run_id"], "run_attempt": policy["run_attempt"],
        "source_tls": "verify-full", "source_role_checks": "PASS",
        "target_os_identity": "DISTINCT_UID", "target_new_ipv4_and_ipv6_egress": "RESTRICTED",
        "source_target_identity": "DISTINCT_LOCAL_ID_VERIFIED_UNDER_SIGNED_PROCEDURE",
        "archive_scope": result["archive_scope"],
        "archive_size_bytes": result["archive_size_bytes"],
        "elapsed_seconds_before_target_teardown": round(elapsed, 6),
        "phase_timings_seconds": result["timings_seconds"],
        "snapshot_age": age,
        "snapshot_age_limit_seconds": policy["max_snapshot_age_seconds"],
        "rehearsal_limit_seconds": policy["max_rehearsal_seconds"],
        "row_integrity": row_integrity,
        "execution_sandbox_live_probe": "PASS",
        "signed_catalog_review": review,
        "executable_catalog": executable,
        "source_snapshot": result["source_snapshot"],
        "rpo": "SNAPSHOT_OBSERVED_NOT_DURABLE_RPO_CERTIFIED",
        "catalog_parity": "CHECKED_RLS_RELATION_ACL_DEFAULT_ACL_RELATION_OWNERS",
        "durable_backup": False, "secure_erase_certified": False,
        "production_write_authorized": False, "g1_certified": False,
    }, separators=(",", ":")))


if __name__ == "__main__":
    try:
        main()
    except (Exception, SystemExit):
        # Raw exceptions can include a DSN, object name, SQL or data values.
        raise SystemExit("AUTHORIZED_EPHEMERAL_REHEARSAL_FAILED_CLOSED") from None
