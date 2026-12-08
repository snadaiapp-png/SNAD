#!/usr/bin/env python3
"""Shared MVCC snapshot and exact scoped logical row-multiset verification.

Only salted per-row SHA-256 values are streamed from PostgreSQL; neither
row values nor per-row hashes are written to evidence. All failures close
the gate. Logical serialization is PostgreSQL-17 text output, not physical
page equality, and sequences are explicitly non-MVCC.
"""
import contextlib
import hashlib
import json
import os
import re
import secrets
import select
import subprocess
import time
from datetime import datetime, timezone

PSQL = ["psql", "-X", "-q", "-A", "-t", "-w", "-v", "ON_ERROR_STOP=1"]
CANONICAL = ("SET LOCAL search_path=pg_catalog; SET LOCAL row_security=off; "
             "SET LOCAL timezone='UTC'; SET LOCAL datestyle='ISO, YMD'; "
             "SET LOCAL intervalstyle='postgres'; SET LOCAL extra_float_digits=3; "
             "SET LOCAL bytea_output='hex'; SET LOCAL lc_numeric='C'; SET LOCAL lc_monetary='C'; SET LOCAL lc_time='C'; "
             "SET LOCAL statement_timeout='300s'; SET LOCAL lock_timeout='10s';")
BEGIN = "BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY"
SNAPSHOT_RE = re.compile(r"[0-9A-Fa-f]+-[0-9A-Fa-f]+-[0-9]+")
DIGEST_RE = re.compile(rb"[0-9a-f]{64}\n")


def require(ok, token):
    if not ok:
        raise SystemExit(token)


def env_for(conn):
    return dict(conn["env"], PGCLIENTENCODING="UTF8")


def import_args(conn, query):
    args = PSQL + ["-c", BEGIN]
    snapshot = conn.get("snapshot")
    if snapshot:
        require(SNAPSHOT_RE.fullmatch(snapshot), "SNAPSHOT_IDENTIFIER_INVALID")
        args += ["-c", "SET TRANSACTION SNAPSHOT '" + snapshot + "'"]
    return args + ["-c", CANONICAL, "-c", query, "-c", "COMMIT"]


def query(conn, sql):
    r = subprocess.run(import_args(conn, sql), env=env_for(conn),
                       stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=330)
    require(r.returncode == 0, "SNAPSHOT_QUERY_FAILED")
    return r.stdout.decode("utf-8", errors="strict").strip()


@contextlib.contextmanager
def exported(conn):
    """Keep the exporter alive until all source reads and pg_dump finish."""
    p = subprocess.Popen(PSQL, env=env_for(conn), stdin=subprocess.PIPE,
                         stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    try:
        start = datetime.now(timezone.utc).isoformat(timespec="microseconds")
        command = (BEGIN + ";\n" + CANONICAL + "\n"
                   "SET LOCAL idle_in_transaction_session_timeout='15min';\n"
                   "SELECT json_build_object('snapshot',pg_export_snapshot(),"
                   "'observed_utc',clock_timestamp(),'server_major',"
                   "current_setting('server_version_num')::int/10000)::text;\n")
        p.stdin.write(command.encode("ascii"))
        p.stdin.flush()
        require(bool(select.select([p.stdout], [], [], 45)[0]), 'SNAPSHOT_EXPORT_TIMEOUT')
        line = p.stdout.readline(4096)
        try:
            meta = json.loads(line)
        except (ValueError, UnicodeError):
            raise SystemExit("SNAPSHOT_EXPORT_FAILED") from None
        require(isinstance(meta, dict) and meta.get("server_major") == 17
                and isinstance(meta.get("snapshot"), str)
                and SNAPSHOT_RE.fullmatch(meta["snapshot"]),
                "SNAPSHOT_EXPORT_INVALID")
        scoped = dict(conn, snapshot=meta["snapshot"])
        yield scoped, {"snapshot_request_utc": start,
                       "snapshot_observed_utc": meta["observed_utc"]}
        require(p.poll() is None, "SNAPSHOT_EXPORTER_DIED")
        p.stdin.write(b"COMMIT;\n")
        p.stdin.close()
        require(p.wait(timeout=15) == 0, "SNAPSHOT_EXPORTER_COMMIT_FAILED")
    finally:
        if p.poll() is None:
            p.terminate()
            try:
                p.wait(timeout=5)
            except subprocess.TimeoutExpired:
                p.kill()
                p.wait()
        if not p.stdin.closed:
            p.stdin.close()
        p.stdout.close()


def quote_identifier(value):
    require(isinstance(value, str) and "\x00" not in value, "INTEGRITY_IDENTIFIER_INVALID")
    return '"' + value.replace('"', '""') + '"'


def literal_schemas(schemas):
    require(bool(schemas) and all(re.fullmatch(r"[a-z_][a-z0-9_]*", x) for x in schemas),
            "INTEGRITY_SCOPE_INVALID")
    return ",".join("'" + x + "'" for x in sorted(schemas))


def inventory(conn, schemas):
    selection = literal_schemas(schemas)
    require(query(conn, "SELECT current_setting('server_version_num')::int/10000") == "17",
            "INTEGRITY_SERVER_MAJOR_UNSUPPORTED")
    actual = query(conn, "SELECT coalesce(json_agg(nspname ORDER BY nspname),'[]')::text "
                   "FROM pg_namespace WHERE nspname IN (" + selection + ")")
    require(set(json.loads(actual)) == set(schemas), "INTEGRITY_SCHEMA_SET_MISMATCH")
    # Custom type output functions can be lossy or execute arbitrary code.
    # Reject unreviewed types before invoking any row serialization. Arrays
    # are accepted only for explicitly reviewed built-in scalar element types.
    scalar = ("'bool','int2','int4','int8','numeric','float4','float8','text',"
              "'varchar','bpchar','bytea','uuid','json','jsonb','date','timestamp',"
              "'timestamptz','time','timetz','interval','inet','cidr','macaddr',"
              "'macaddr8','bit','varbit','oid'")
    unsupported = query(conn, """
        SELECT count(*)
        FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid
        JOIN pg_namespace n ON n.oid=c.relnamespace
        JOIN pg_type t ON t.oid=a.atttypid
        LEFT JOIN pg_type e ON e.oid=t.typelem
        WHERE a.attnum>0 AND NOT a.attisdropped
          AND c.relkind IN ('r','p','m','S') AND n.nspname IN (""" + selection + """)
          AND NOT (t.typnamespace='pg_catalog'::regnamespace AND t.typtype='b'
              AND (t.typname IN (""" + scalar + """)
                   OR (t.typcategory='A' AND e.typnamespace='pg_catalog'::regnamespace
                       AND e.typtype='b' AND e.typname IN (""" + scalar + """))))
    """)
    require(unsupported == "0", "INTEGRITY_UNREVIEWED_TYPE_UNSUPPORTED")
    data = json.loads(query(conn, """
        SELECT coalesce(json_agg(json_build_array(n.nspname,c.relname,c.relkind,
          c.relispopulated,coalesce((
            SELECT json_agg(json_build_array(a.attname,format_type(a.atttypid,a.atttypmod),
                a.attgenerated,a.attidentity) ORDER BY a.attnum)
            FROM pg_attribute a WHERE a.attrelid=c.oid AND a.attnum>0 AND NOT a.attisdropped
          ),'[]'::json)) ORDER BY n.nspname,c.relname),'[]')::text
        FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
        WHERE c.relkind IN ('r','p','m','f','S') AND n.nspname IN (""" + selection + ")"))
    require(not any(row[2] == "f" for row in data), "INTEGRITY_FOREIGN_TABLE_UNSUPPORTED")
    return sorted(data, key=lambda row: (row[0], row[1]))


def stream_table(conn, schema, relation, salt, kind):
    """Hash each row on the server; sorted digests retain duplicate multiplicity.

    PostgreSQL composite text is length/escape aware for NULL, empty strings,
    delimiters, arrays, bytea etc. Explicit GUCs stabilize supported output.
    ONLY prevents double-counting inherited/partition child rows.
    """
    require(re.fullmatch(r"[a-f0-9]{64}", salt), "INTEGRITY_SALT_INVALID")
    name = quote_identifier(schema) + "." + quote_identifier(relation)
    only = "ONLY " if kind == "r" else ""
    statement = (
        "COPY (SELECT encode(sha256(convert_to('" + salt +
        "' || ROW(t.*)::text,'UTF8')),'hex') COLLATE \"C\" FROM "
        + only + name + " AS t ORDER BY 1) TO STDOUT")
    p = subprocess.Popen(import_args(conn, statement), env=env_for(conn),
                         stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    count = 0
    digest = hashlib.sha256()
    try:
        deadline = time.monotonic() + 330
        pending = b""
        while True:
            remaining = deadline - time.monotonic()
            require(remaining > 0 and bool(select.select([p.stdout], [], [], remaining)[0]),
                    "INTEGRITY_ROW_STREAM_TIMEOUT")
            chunk = os.read(p.stdout.fileno(), 65536)
            if not chunk:
                require(not pending, "INTEGRITY_DIGEST_STREAM_TRUNCATED")
                break
            lines = (pending + chunk).split(b"\n")
            pending = lines.pop()
            require(len(pending) <= 64, "INTEGRITY_DIGEST_STREAM_INVALID")
            for line in lines:
                require(DIGEST_RE.fullmatch(line + b"\n"), "INTEGRITY_DIGEST_STREAM_INVALID")
                digest.update(bytes.fromhex(line.decode("ascii")))
                count += 1
        require(p.wait(timeout=15) == 0, "INTEGRITY_ROW_READ_FAILED")
    finally:
        if p.poll() is None:
            p.kill()
            p.wait()
        p.stdout.close()
    return count, digest.hexdigest()


def sequence_observations(conn, relations):
    # Sequence operations do not respect MVCC snapshots. These are separately
    # observed values, never described as transaction-consistent row evidence.
    result = {}
    for schema, name, kind, _, _ in relations:
        if kind == "S":
            qualified = quote_identifier(schema) + "." + quote_identifier(name)
            result[(schema, name)] = json.loads(query(
                conn, "SELECT json_build_array(last_value,is_called)::text FROM " + qualified))
    return result


def collect(conn, schemas, salt):
    relations = inventory(conn, schemas)
    rows = {}
    for schema, name, kind, populated, _ in relations:
        if kind == "r" or (kind == "m" and populated):
            rows[(schema, name)] = stream_table(conn, schema, name, salt, kind)
    return {"inventory": relations, "rows": rows,
            "sequences": sequence_observations(conn, relations)}


def compare(source, restored):
    require(source["inventory"] == restored["inventory"], "INTEGRITY_RELATION_OR_COLUMN_MISMATCH")
    require(source["rows"].keys() == restored["rows"].keys(), "INTEGRITY_TABLE_SET_MISMATCH")
    require(all(source["rows"][k][0] == restored["rows"][k][0] for k in source["rows"]),
            "INTEGRITY_EXACT_ROW_COUNT_MISMATCH")
    require(all(source["rows"][k][1] == restored["rows"][k][1] for k in source["rows"]),
            "INTEGRITY_ROW_CONTENT_MISMATCH")
    require(source["sequences"] == restored["sequences"], "INTEGRITY_SEQUENCE_OBSERVATION_MISMATCH")
    return {"result": "MATCH", "method": "SALTED_SHA256_SORTED_ROW_MULTISET",
            "row_counts": "EXACT", "tables_compared": len(source["rows"]),
            "rows_compared": sum(v[0] for v in source["rows"].values()),
            "relation_column_inventory": "MATCH",
            "sequence_observations": "MATCH_NON_MVCC",
            "sequences_compared": len(source["sequences"]),
            "physical_byte_equality": False, "rpo_certified": False}


def fresh_salt():
    return secrets.token_hex(32)
