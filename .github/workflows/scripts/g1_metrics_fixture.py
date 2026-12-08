#!/usr/bin/env python3
"""Real dump, restore and integrity test on the monitored disposable PG17.

This uses a generated fixture in the same cluster solely to exercise the
metrics path. Distinct-cluster recovery is covered by the scoped integration
gate; this is not production access, durable RPO, or business RTO evidence.
"""
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

import g1_snapshot_integrity as integrity


def main():
    if len(sys.argv) != 2 or os.environ.get("GITHUB_EVENT_NAME") != "pull_request":
        raise SystemExit("RECOVERY_FIXTURE_CONTEXT_INVALID")
    for key in ("G1_RECOVERY_READONLY_DATABASE_URL", "PRODUCTION_DATABASE_URL",
                "G1_SOURCE_DATABASE_URL", "G1_TARGET_DATABASE_URL",
                "G1_RECOVERY_POLICY_B64", "ISOLATED_RESTORE_DATABASE_URL"):
        if os.environ.get(key):
            raise SystemExit("RECOVERY_FIXTURE_SECRET_PRESENT")
    root = Path(sys.argv[1])
    if not re.fullmatch(r"/tmp/g1-target\.[A-Za-z0-9]{8}", str(root)) or not os.path.ismount(root):
        raise SystemExit("RECOVERY_FIXTURE_ROOT_INVALID")
    private = root / "private"
    env = {"PATH": "/usr/lib/postgresql/17/bin:/usr/bin:/bin",
           "HOME": str(private), "TMPDIR": str(private), "LC_ALL": "C",
           "PGHOST": "127.0.0.1", "PGPORT": "55439", "PGUSER": "g1_restore_admin",
           "PGDATABASE": "postgres", "PGPASSFILE": str(root / "pgpass"),
           "PGSSLMODE": "disable", "PGCONNECT_TIMEOUT": "5"}
    conn = {"env": env}
    scope = ["g1_metrics_fixture"]
    salt = integrity.fresh_salt()
    archive = private / "metrics-fixture.dump"
    start = time.monotonic()

    def run(args):
        p = subprocess.run(args, env=env, stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, timeout=60)
        if p.returncode != 0:
            raise SystemExit("RECOVERY_FIXTURE_COMMAND_FAILED")

    def sql(query):
        run(["psql", "-X", "-w", "-v", "ON_ERROR_STOP=1", "-c", query])

    def timed(action):
        begin = time.monotonic()
        action()
        return round(time.monotonic() - begin, 6)

    os.umask(0o077)
    sql("CREATE SCHEMA g1_metrics_fixture; "
        "CREATE TABLE g1_metrics_fixture.rows (id integer PRIMARY KEY, payload text NOT NULL); "
        "INSERT INTO g1_metrics_fixture.rows "
        "SELECT i, string_agg(md5(i::text || ':' || j::text),'') "
        "FROM generate_series(1,4096) i CROSS JOIN generate_series(1,16) j GROUP BY i")
    requested = time.monotonic()
    try:
        with integrity.exported(conn) as (snap, meta):
            source = integrity.collect(snap, scope, salt)
            dump = timed(lambda: run(["pg_dump", "-w", "-Fc", "--schema=g1_metrics_fixture",
                                      "--snapshot=" + snap["snapshot"], "-f", str(archive)]))
        size = archive.stat().st_size
        if size <= 0:
            raise SystemExit("RECOVERY_FIXTURE_EMPTY_ARCHIVE")
        sql("DROP SCHEMA g1_metrics_fixture CASCADE")
        restore = timed(lambda: run(["pg_restore", "-w", "--exit-on-error", "--no-owner",
                                     "--no-acl", "-d", "postgres", str(archive)]))
        verify_start = time.monotonic()
        with integrity.exported(conn) as (snap, _):
            parity = integrity.compare(source, integrity.collect(snap, scope, salt))
        verified = time.monotonic()
        if parity["rows_compared"] != 4096 or parity["result"] != "MATCH":
            raise SystemExit("RECOVERY_FIXTURE_INTEGRITY_UNVERIFIED")
        cleanup_start = time.monotonic()
        archive.unlink()
        sql("DROP SCHEMA g1_metrics_fixture CASCADE")
        if archive.exists() or integrity.query(conn, "SELECT count(*) FROM pg_namespace "
                 "WHERE nspname='g1_metrics_fixture'") != "0":
            raise SystemExit("RECOVERY_FIXTURE_CLEANUP_UNVERIFIED")
        result = {
            "scope": "SYNTHETIC_SAME_CLUSTER_METRICS_ONLY",
            "result": "MATCH", "rows_compared": parity["rows_compared"],
            "archive_size_bytes": size,
            "snapshot_age_upper_bound_seconds": round(verified - requested, 6),
            "phase_timings_seconds": {
                "pg_dump": dump, "pg_restore": restore,
                "verify": round(verified - verify_start, 6),
                "fixture_cleanup": round(time.monotonic() - cleanup_start, 6),
                "fixture_total": round(time.monotonic() - start, 6)},
            "durable_rpo_certified": False, "business_rto_certified": False,
        }
        print(json.dumps(result, separators=(",", ":")))
    finally:
        archive.unlink(missing_ok=True)


if __name__ == "__main__":
    try:
        main()
    except (Exception, SystemExit):
        raise SystemExit("RECOVERY_METRICS_FIXTURE_FAILED_CLOSED") from None
