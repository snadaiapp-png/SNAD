#!/usr/bin/env python3
"""Offline DBA intake: independently signed metadata-read permit, never restore.

Run only on an approved trusted workstation, not on Actions. No application
row reads, no dump, no SQL supplied by operator. Raw review material can
contain sensitive function definitions/settings: private local storage only.
A valid permit is not a data-controller decision by itself.
"""
import argparse
import hashlib
import hmac
import json
import os
import re
import resource
import signal
import stat
import subprocess
import sys
import tempfile
from datetime import datetime, timezone, timedelta
from pathlib import Path

import g1_executable_catalog as catalog
import g1_snapshot_integrity as integrity
from g1_recovery_policy import load_policy, utc, pairs, PolicyError
from g1_fullscope_restore_pipeline import PLATFORM_EXCLUDED_SCHEMAS, SYSTEM_SCHEMAS

REPO = "snadaiapp-png/SNAD"
PURPOSE = "CATALOG_METADATA_READ_ONLY"
HEX64 = re.compile(r"[a-f0-9]{64}")
SHA = re.compile(r"[a-f0-9]{40}")
REF = re.compile(r"[A-Za-z0-9_.:/#-]{8,160}")
NAME = re.compile(r"[A-Za-z0-9_.-]{1,128}")
HOST = re.compile(r"[a-z0-9.-]{1,253}")
CLEAN = {"PATH": "/usr/lib/postgresql/17/bin:/usr/bin:/bin", "LC_ALL": "C"}
FIELDS = {"version", "purpose", "repository", "sha", "change_ticket",
          "decision_ref", "not_before", "expires", "source_host", "source_port",
          "source_database", "source_user", "source_system_id", "source_ca_sha256",
          "schemas", "data_custody"}
POOLER_FIELDS = FIELDS | {"connection_mode", "connection_host", "connection_user"}
DIRECT_HOST = re.compile(r"db\.([a-z0-9]{20})\.supabase\.co")
POOLER_HOST = re.compile(r"aws-[0-9]+-[a-z]{2}-[a-z]+-[0-9]+\.pooler\.supabase\.com")


def connection_parameters(request):
    """V1 direct; V2 signed Session Pooler transport, distinct backend identity."""
    if request["version"] == 1:
        return request["source_host"], request["source_port"], request["source_user"]
    direct = DIRECT_HOST.fullmatch(request["source_host"])
    require(request["version"] == 2
            and request["connection_mode"] == "SUPAVISOR_SESSION"
            and direct is not None
            and request["source_port"] == 5432
            and request["source_user"] == "sanad_g1_metadata_reader"
            and isinstance(request["connection_host"], str)
            and POOLER_HOST.fullmatch(request["connection_host"])
            and isinstance(request["connection_user"], str)
            and request["connection_user"] == request["source_user"] + "." + direct.group(1),
            "CATALOG_INTAKE_POOLER_BINDING_INVALID")
    return request["connection_host"], 5432, request["connection_user"]


def require(ok, token):
    if not ok:
        raise SystemExit(token)


def json_object(raw):
    return json.loads(raw.decode("utf-8"), object_pairs_hook=pairs,
                      parse_constant=lambda _: (_ for _ in ()).throw(ValueError()))


def read_file(path, limit, private=False):
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC
    with os.fdopen(os.open(path, flags), "rb") as stream:
        st = os.fstat(stream.fileno())
        require(stat.S_ISREG(st.st_mode) and 0 < st.st_size <= limit,
                "CATALOG_INTAKE_INPUT_INVALID")
        if private:
            require(st.st_uid == os.getuid() and st.st_mode & 0o077 == 0,
                    "CATALOG_INTAKE_PRIVATE_FILE_REQUIRED")
        raw = stream.read(limit + 1)
    require(0 < len(raw) <= limit, "CATALOG_INTAKE_INPUT_INVALID")
    return raw


def signature(raw, sig, key, pin):
    require(HEX64.fullmatch(pin) and hmac.compare_digest(hashlib.sha256(key).hexdigest(), pin),
            "CATALOG_INTAKE_SIGNER_NOT_PINNED")
    with tempfile.TemporaryDirectory(prefix="g1-intake-signature-") as directory:
        p = Path(directory)
        for name, content in (("request", raw), ("sig", sig), ("pub", key)):
            (p / name).write_bytes(content)
        r = subprocess.run(["/usr/bin/openssl", "dgst", "-sha256", "-verify", str(p/"pub"),
                            "-signature", str(p/"sig"), str(p/"request")],
                           env=CLEAN, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                           timeout=15)
        require(r.returncode == 0, "CATALOG_INTAKE_SIGNATURE_INVALID")


def window(request, now):
    start, end = utc(request["not_before"]), utc(request["expires"])
    require(start <= now < end and timedelta(0) < end-start <= timedelta(hours=4),
            "CATALOG_INTAKE_WINDOW_INVALID")


def scope(schemas):
    require(type(schemas) is list and 0 < len(schemas) <= 64
            and all(isinstance(n, str) and re.fullmatch(r"[a-z_][a-z0-9_]*", n) for n in schemas)
            and len(set(schemas)) == len(schemas) and "public" in schemas
            and not set(schemas) & (PLATFORM_EXCLUDED_SCHEMAS | SYSTEM_SCHEMAS)
            and not any(n.startswith("pg_") for n in schemas),
            "CATALOG_INTAKE_SCOPE_INVALID")
    return sorted(schemas)


def permit(raw, sig, key, pin, checkout_sha, now=None):
    signature(raw, sig, key, pin)
    r = json_object(raw)
    require(type(r) is dict and type(r.get("version")) is int
            and ((r["version"] == 1 and set(r) == FIELDS)
                 or (r["version"] == 2 and set(r) == POOLER_FIELDS))
            and r["purpose"] == PURPOSE and r["repository"] == REPO
            and r["change_ticket"] == "G1-CHG-101"
            and r["data_custody"] == "APPROVED_ENCRYPTED_LOCAL_REVIEW_STORAGE"
            and isinstance(r["sha"], str) and SHA.fullmatch(r["sha"])
            and r["sha"] == checkout_sha
            and isinstance(r["decision_ref"], str) and REF.fullmatch(r["decision_ref"]),
            "CATALOG_INTAKE_PERMIT_BINDING_INVALID")
    require(isinstance(r["source_host"], str) and HOST.fullmatch(r["source_host"])
            and type(r["source_port"]) is int and 1 <= r["source_port"] <= 65535
            and all(isinstance(r[k], str) and NAME.fullmatch(r[k]) for k in ("source_database","source_user"))
            and isinstance(r["source_system_id"], str) and re.fullmatch(r"[1-9][0-9]{0,19}",r["source_system_id"])
            and isinstance(r["source_ca_sha256"], str) and HEX64.fullmatch(r["source_ca_sha256"]),
            "CATALOG_INTAKE_SOURCE_INVALID")
    connection_parameters(r)
    scope(r["schemas"])
    window(r, datetime.now(timezone.utc) if now is None else now)
    return r


def checkout():
    here = Path(__file__).resolve().parent
    sha = subprocess.check_output(["git","-C",str(here),"rev-parse","HEAD"],
                                  env=CLEAN, text=True, timeout=5).strip()
    dirty = subprocess.check_output(["git","-C",str(here),"status","--porcelain","--untracked-files=all"],
                                    env=CLEAN,text=True,timeout=10)
    require(SHA.fullmatch(sha) and not dirty, "CATALOG_INTAKE_CHECKOUT_NOT_CLEAN")
    return sha


def check_session(conn, request, require_tls=True):
    row = json.loads(integrity.query(conn, """
        SELECT json_build_object('user',current_user,'session_user',session_user,
          'database',current_database(),'read_only',current_setting('transaction_read_only'),
          'system_id',(SELECT system_identifier::text FROM pg_control_system()),
          'major',current_setting('server_version_num')::int/10000,
          'ssl',coalesce((SELECT ssl FROM pg_stat_ssl WHERE pid=pg_backend_pid()),false),
          'safe_role',(SELECT NOT (rolsuper OR rolcreaterole OR rolcreatedb OR
              rolreplication OR rolbypassrls) AND rolcanlogin
              FROM pg_roles WHERE rolname=current_user),
          'other_roles',(SELECT count(*) FROM pg_roles
              WHERE rolname<>current_user AND pg_has_role(oid,'MEMBER')))::text
    """))
    require(row["user"] == row["session_user"] == request["source_user"]
            and row["database"] == request["source_database"]
            and row["system_id"] == request["source_system_id"]
            and row["major"] == 17 and row["read_only"] == "on"
            and (row["ssl"] is True or not require_tls),
            "CATALOG_INTAKE_SESSION_IDENTITY_MISMATCH")
    require(row["safe_role"] is True and row["other_roles"] == 0,
            "CATALOG_INTAKE_READER_PRIVILEGE_INVALID")
    selection = integrity.literal_schemas(request["schemas"])
    require(set(json.loads(integrity.query(conn,
            "SELECT coalesce(json_agg(nspname),'[]')::text FROM pg_namespace WHERE nspname IN ("+selection+")")))
            == set(request["schemas"]), "CATALOG_INTAKE_SCHEMA_SET_MISMATCH")
    require(integrity.query(conn,"SELECT count(*) FROM pg_namespace WHERE nspname IN ("+
            selection+") AND has_schema_privilege(oid,'CREATE')") == "0",
            "CATALOG_INTAKE_SCHEMA_CREATE_PRIVILEGE")
    # Enforce dedicated metadata-only principal in approved application schemas.
    # PostgreSQL may evaluate a WHERE predicate before relkind/scope filters.
    # 42809 was reproduced on pg_toast_17045 in the synthetic PG17 fixture.
    # Materialize the exact OID sets before invoking type-specific ACL checks;
    # do not swallow wrong-object errors or weaken the zero-privilege rule.
    require(integrity.query(conn, """
        WITH scoped_tables AS MATERIALIZED (
            SELECT c.oid FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname IN (""" + selection + """) AND c.relkind IN ('r','p','v','m','f')
        )
        SELECT count(*) FROM scoped_tables
        WHERE has_table_privilege(oid,'SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER,MAINTAIN')
           OR has_any_column_privilege(oid,'SELECT,INSERT,UPDATE,REFERENCES')
    """) == "0", "CATALOG_INTAKE_APPLICATION_TABLE_PRIVILEGE")
    require(integrity.query(conn, """
        WITH scoped_sequences AS MATERIALIZED (
            SELECT c.oid FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname IN (""" + selection + """) AND c.relkind='S'
        )
        SELECT count(*) FROM scoped_sequences
        WHERE has_sequence_privilege(oid,'SELECT,USAGE,UPDATE')
    """) == "0", "CATALOG_INTAKE_APPLICATION_SEQUENCE_PRIVILEGE")


def collect(conn, request, require_tls=True, enforce_window=True):
    # Both catalog functions are exactly the functions consumed by recovery.
    # A second fresh snapshot detects observable drift, not ABA/quiescence.
    values = []
    for _ in range(2):
        if enforce_window:
            window(request, datetime.now(timezone.utc))
        with integrity.exported(conn) as (snap, meta):
            check_session(snap, request, require_tls=require_tls)
            executable = catalog.executable(snap, request["schemas"])
            roles = catalog.role_catalog(snap)
            values.append((executable, roles, meta))
        if enforce_window:
            window(request, datetime.now(timezone.utc))
    executable, roles, first = values[0]
    require(executable == values[1][0] and roles == values[1][1],
            "CATALOG_INTAKE_OBSERVED_DRIFT")
    hashes = {"executable_catalog_sha256": catalog.digest(executable),
              "role_catalog_sha256": catalog.digest(roles)}
    indicators = catalog.review(executable, roles, hashes)
    # catalog.review's bound-to-signed-review field is not valid at intake.
    indicators.pop("source_catalog_bound_to_signed_review")
    indicators = {k.replace("_reviewed","_observed"):v for k,v in indicators.items()}
    summary = {"scope": "METADATA_ONLY_NOT_APPROVED", "sha": request["sha"],
               "decision_ref": request["decision_ref"], "schemas": scope(request["schemas"]),
               "source_system_id": request["source_system_id"],
               "source_host": request["source_host"], "source_port": request["source_port"],
               "source_database": request["source_database"], "source_ca_sha256":request["source_ca_sha256"],
               "metadata_reader":request["source_user"],
               "first_snapshot":first, "second_snapshot":values[1][2],
               "observed_catalogs_equal":True, "continuous_quiescence_proven":False,
               "semantic_safety_certified":False, "independent_review_complete":False,
               "restore_authorized":False, "application_rows_read":False,
               **hashes, "risk_indicators":indicators}
    if request.get("version") == 2:
        summary.update(connection_mode=request["connection_mode"],
                       connection_host=request["connection_host"],
                       connection_user=request["connection_user"],
                       connection_port=5432)
    return {"summary":summary,"executable_catalog":executable,"role_catalog":roles}


def private_directory(path):
    path = Path(path).absolute()
    require(path.resolve() == path and path.is_dir() and path.stat().st_uid == os.getuid()
            and stat.S_IMODE(path.stat().st_mode) == 0o700,
            "CATALOG_INTAKE_PRIVATE_DIRECTORY_REQUIRED")
    return path


def write_private(path, value):
    fd = os.open(path, os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW|os.O_CLOEXEC, 0o600)
    try:
        with os.fdopen(fd,"w",encoding="utf-8") as stream:
            json.dump(value,stream,sort_keys=True,ensure_ascii=True,allow_nan=False)
            stream.flush()
            os.fsync(stream.fileno())
    except BaseException:
        Path(path).unlink(missing_ok=True)
        raise


def verify_v4(bundle, env, now=None):
    # Offline check, no network, no secret generation. Context is supplied
    # separately from policy (trusted final main SHA/run/attempt).
    policy, policy_hash = load_policy(env, now)
    summary = bundle["summary"]
    require(summary["scope"] == "METADATA_ONLY_NOT_APPROVED"
            and summary["observed_catalogs_equal"] is True
            and all(policy[k] == summary[k] for k in
                    ("sha","source_host","source_port","source_database","source_system_id","source_ca_sha256"))
            and sorted(policy["schemas"]) == summary["schemas"]
            and all(summary[k] == policy[k] for k in
                    ("executable_catalog_sha256","role_catalog_sha256")),
            "CATALOG_INTAKE_V4_BINDING_MISMATCH")
    catalog.review(bundle["executable_catalog"],bundle["role_catalog"],policy)
    return {"result":"V4_SIGNATURE_AND_CATALOG_BINDING_VALID_NOT_AUTHORIZATION",
            "policy_sha256":policy_hash,"restore_authorized":False,
            "independent_review_complete":False}


def main():
    os.umask(0o077)
    resource.setrlimit(resource.RLIMIT_CORE,(0,0))
    require(not os.environ.get("GITHUB_ACTIONS"), "CATALOG_INTAKE_TRUSTED_WORKSTATION_ONLY")
    ap=argparse.ArgumentParser()
    subs=ap.add_subparsers(dest="command",required=True)
    cap=subs.add_parser("capture")
    for name in ("permit","signature","public-key","pin","pgpass","ca","private-dir"):
        cap.add_argument("--"+name,required=True)
    verify=subs.add_parser("verify-v4")
    for name in ("bundle","policy","signature","public-key","pin","run-id","run-attempt"):
        verify.add_argument("--"+name,required=True)
    a=ap.parse_args()
    sha=checkout()
    raw=read_file(a.permit if a.command=="capture" else a.policy,16384)
    sig=read_file(a.signature,4096)
    pub=read_file(a.public_key,8192)
    if a.command=="capture":
        r=permit(raw,sig,pub,a.pin,sha)
        out=private_directory(a.private_dir)
        require(not os.path.lexists(out/"review-bundle.json") and not os.path.lexists(out/"summary.json"),
                "CATALOG_INTAKE_OUTPUT_EXISTS")
        ca=read_file(a.ca,65536)
        require(hmac.compare_digest(hashlib.sha256(ca).hexdigest(),r["source_ca_sha256"]),
                "CATALOG_INTAKE_CA_MISMATCH")
        password_file=read_file(a.pgpass,65536,private=True)
        # Copy approved exact bytes to avoid changing input paths during capture.
        with tempfile.TemporaryDirectory(prefix="g1-catalog-",dir=out) as temp:
            p=Path(temp)
            (p/"pgpass").write_bytes(password_file)
            (p/"ca.pem").write_bytes(ca)
            host, port, user = connection_parameters(r)
            env=dict(CLEAN,HOME=temp,PGHOST=host,PGPORT=str(port),
                     PGDATABASE=r["source_database"],PGUSER=user,
                     PGPASSFILE=str(p/"pgpass"),PGSSLROOTCERT=str(p/"ca.pem"),
                     PGSSLMODE="verify-full",PGCONNECT_TIMEOUT="10",
                     PGOPTIONS="-c default_transaction_read_only=on -c search_path=pg_catalog",
                     PGAPPNAME="g1_catalog_metadata_intake")
            # Wall-clock stop at permit expiry (or 15-minute local ceiling).
            # An interrupted subprocess is killed by subprocess.run/exported.
            window(r,datetime.now(timezone.utc))
            seconds=min(900,(utc(r["expires"])-datetime.now(timezone.utc)).total_seconds())
            require(seconds>0,"CATALOG_INTAKE_WINDOW_INVALID")
            def interrupted(signum,frame):
                raise SystemExit("CATALOG_INTAKE_DEADLINE_EXCEEDED")
            old=signal.signal(signal.SIGALRM,interrupted)
            signal.setitimer(signal.ITIMER_REAL,seconds)
            try:
                bundle=collect({"env":env},r)
            finally:
                signal.setitimer(signal.ITIMER_REAL,0)
                signal.signal(signal.SIGALRM,old)
            window(r,datetime.now(timezone.utc))
        write_private(out/"review-bundle.json",bundle)
        try:
            write_private(out/"summary.json",bundle["summary"])
        except BaseException:
            (out/"review-bundle.json").unlink(missing_ok=True)
            raise
        print("CATALOG_METADATA_CAPTURED_NOT_APPROVED")
    else:
        import base64
        b64=lambda value:base64.b64encode(value).decode("ascii")
        env={"GITHUB_REPOSITORY":REPO,"GITHUB_REF":"refs/heads/main",
             "GITHUB_EVENT_NAME":"workflow_dispatch","CHANGE_TICKET":"G1-CHG-101",
             "GITHUB_WORKFLOW_REF":REPO+"/.github/workflows/g1-production-restore-ephemeral.yml@refs/heads/main",
             "GITHUB_SHA":sha,"GITHUB_RUN_ID":a.run_id,"GITHUB_RUN_ATTEMPT":a.run_attempt,
             "G1_RECOVERY_POLICY_B64":b64(raw),"G1_RECOVERY_POLICY_SIGNATURE_B64":b64(sig),
             "G1_RECOVERY_SIGNER_PUBLIC_KEY_B64":b64(pub),"G1_RECOVERY_SIGNER_KEY_SHA256":a.pin}
        bundle=json_object(read_file(a.bundle,32*1024*1024,private=True))
        print(verify_v4(bundle,env)["result"])


if __name__=="__main__":
    try:
        main()
    except (Exception,SystemExit):
        # No SQL, routine body, DSN, secret, or exception text in logs.
        raise SystemExit("CATALOG_INTAKE_FAILED_CLOSED") from None
