#!/usr/bin/env python3
"""Verify independently supplied, run-bound recovery authorization.

The environment owner must pin the reviewer's public key fingerprint and
verify the CAB/data-controller/DBA decisions before approving Production.
A valid signature is NOT a security certificate or a production release.
"""
import base64
import binascii
import hashlib
import json
import os
import re
import subprocess
import tempfile
from datetime import datetime, timezone, timedelta
from pathlib import Path


class PolicyError(Exception):
    pass


def require(condition, token):
    if not condition:
        raise PolicyError(token)


def decode(env, name, limit):
    try:
        value = base64.b64decode(env.get(name, ""), validate=True)
    except (ValueError, binascii.Error):
        raise PolicyError("RECOVERY_POLICY_ENCODING_INVALID") from None
    require(0 < len(value) <= limit, "RECOVERY_POLICY_MATERIAL_MISSING_OR_OVERSIZED")
    return value


def pairs(items):
    result = {}
    for key, value in items:
        require(key not in result, "RECOVERY_POLICY_DUPLICATE_KEY")
        result[key] = value
    return result


def utc(value):
    require(isinstance(value, str) and re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", value),
            "RECOVERY_POLICY_TIME_INVALID")
    try:
        return datetime.strptime(value, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    except ValueError:
        raise PolicyError("RECOVERY_POLICY_TIME_INVALID") from None


def load_policy(env=None, now=None):
    env = os.environ if env is None else env
    now = datetime.now(timezone.utc) if now is None else now
    require(env.get("GITHUB_REPOSITORY") == "snadaiapp-png/SNAD"
            and env.get("GITHUB_REF") == "refs/heads/main"
            and env.get("GITHUB_EVENT_NAME") == "workflow_dispatch"
            and env.get("GITHUB_WORKFLOW_REF") ==
                "snadaiapp-png/SNAD/.github/workflows/g1-production-restore-ephemeral.yml@refs/heads/main"
            and env.get("CHANGE_TICKET") == "G1-CHG-101",
            "RECOVERY_CONTEXT_NOT_AUTHORIZED")
    raw = decode(env, "G1_RECOVERY_POLICY_B64", 16384)
    signature = decode(env, "G1_RECOVERY_POLICY_SIGNATURE_B64", 4096)
    public_key = decode(env, "G1_RECOVERY_SIGNER_PUBLIC_KEY_B64", 8192)
    key_digest = env.get("G1_RECOVERY_SIGNER_KEY_SHA256", "")
    require(re.fullmatch(r"[a-f0-9]{64}", key_digest) and
            hashlib.sha256(public_key).hexdigest() == key_digest,
            "RECOVERY_SIGNER_KEY_NOT_PINNED")
    # Policy contains metadata only, never credentials. OpenSSL output is not logged.
    with tempfile.TemporaryDirectory(prefix="g1-policy-") as directory:
        p = Path(directory)
        (p / "policy").write_bytes(raw)
        (p / "signature").write_bytes(signature)
        (p / "key").write_bytes(public_key)
        result = subprocess.run(
            ["/usr/bin/openssl", "dgst", "-sha256", "-verify", str(p / "key"),
             "-signature", str(p / "signature"), str(p / "policy")],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
        require(result.returncode == 0, "RECOVERY_POLICY_SIGNATURE_INVALID")
    try:
        policy = json.loads(raw.decode("utf-8"), object_pairs_hook=pairs,
                            parse_constant=lambda _: (_ for _ in ()).throw(
                                PolicyError("RECOVERY_POLICY_JSON_INVALID")))
    except (UnicodeError, ValueError):
        raise PolicyError("RECOVERY_POLICY_JSON_INVALID") from None
    fields = {"version", "purpose", "change_ticket", "repository", "sha", "run_id",
              "run_attempt", "not_before", "expires", "decision_ref", "target_policy",
              "data_custody", "source_host", "source_port", "source_database",
              "source_user", "source_system_id", "source_ca_sha256", "schemas",
              "flyway", "extensions", "tmpfs_mib", "max_source_bytes",
              "max_archive_bytes", "max_rehearsal_seconds", "max_snapshot_age_seconds",
              "max_tmpfs_used_bytes", "min_host_available_bytes", "executable_catalog_sha256",
              "role_catalog_sha256", "limitations_accepted"}
    require(type(policy) is dict and set(policy) == fields,
            "RECOVERY_POLICY_FIELDS_INVALID")
    require(type(policy["version"]) is int and policy["version"] == 4 and policy["purpose"] == "LIMITED_RESTORE_REHEARSAL"
            and policy["change_ticket"] == "G1-CHG-101"
            and policy["repository"] == env.get("GITHUB_REPOSITORY")
            and isinstance(policy["sha"], str)
            and re.fullmatch(r"[a-f0-9]{40}", policy["sha"])
            and policy["sha"] == env.get("GITHUB_SHA")
            and policy["run_id"] == env.get("GITHUB_RUN_ID")
            and policy["run_attempt"] == env.get("GITHUB_RUN_ATTEMPT")
            and all(isinstance(policy[k], str) and re.fullmatch(r"[1-9][0-9]*", policy[k])
                    for k in ("run_id", "run_attempt")),
            "RECOVERY_POLICY_RUN_BINDING_MISMATCH")
    start, end = utc(policy["not_before"]), utc(policy["expires"])
    require(start <= now < end and timedelta(0) < end-start <= timedelta(hours=4),
            "RECOVERY_POLICY_WINDOW_INVALID")
    require(isinstance(policy["decision_ref"], str)
            and re.fullmatch(r"[A-Za-z0-9_.:/#-]{8,160}", policy["decision_ref"])
            and policy["target_policy"] == "SAME_JOB_LOCAL_PG17_DYNAMIC_ID"
            and policy["data_custody"] == "APPROVED_EPHEMERAL_GITHUB_HOSTED_TMPFS"
            and policy["limitations_accepted"] == [
                "NO_DURABLE_BACKUP", "NO_G1_CERTIFICATION",
                "LOGICAL_ROW_HASH_PARITY_NOT_PHYSICAL_OR_DURABLE_PROOF", "NO_SECURE_ERASE_ATTESTATION",
                "NON_MVCC_SEQUENCE_OBSERVATIONS_NOT_QUIESCENCE_PROOF", "LOCAL_LOOPBACK_SCRAM_WITHOUT_TLS",
                "SAMPLED_RESOURCE_LIMITS_NOT_CONTINUOUS_PEAK_PROOF", "REHEARSAL_TIME_NOT_BUSINESS_RTO_OR_DURABLE_RPO",
                "EXECUTION_SANDBOX_NOT_VM_CUSTODY_ATTESTATION",
                "SIGNED_CATALOG_REVIEW_NOT_SEMANTIC_SAFETY_PROOF",
                "TARGET_ROLE_ATTRIBUTES_AND_GRANTOR_NORMALIZED"],
            "RECOVERY_POLICY_SCOPE_NOT_AUTHORIZED")
    require(isinstance(policy["source_host"], str)
            and re.fullmatch(r"[a-z0-9.-]{1,253}", policy["source_host"])
            and type(policy["source_port"]) is int and 1 <= policy["source_port"] <= 65535
            and all(isinstance(policy[k], str) and re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", policy[k])
                    for k in ("source_database", "source_user"))
            and isinstance(policy["source_system_id"], str)
            and re.fullmatch(r"[1-9][0-9]{0,19}", policy["source_system_id"])
            and isinstance(policy["source_ca_sha256"], str)
            and re.fullmatch(r"[a-f0-9]{64}", policy["source_ca_sha256"]),
            "RECOVERY_POLICY_SOURCE_INVALID")
    require(all(isinstance(policy[k], str) and re.fullmatch(r"[a-f0-9]{64}", policy[k])
                for k in ("executable_catalog_sha256", "role_catalog_sha256")),
            "RECOVERY_POLICY_CATALOG_DIGEST_INVALID")
    for field in ("schemas", "extensions"):
        values = policy[field]
        require(type(values) is list and 0 < len(values) <= 64
                and all(isinstance(v, str) and re.fullmatch(r"[a-z_][a-z0-9_]*", v) for v in values)
                and len(values) == len(set(values)), "RECOVERY_POLICY_SELECTION_INVALID")
    from g1_fullscope_restore_pipeline import PLATFORM_EXCLUDED_SCHEMAS, SYSTEM_SCHEMAS
    require(not set(policy["schemas"]) & (PLATFORM_EXCLUDED_SCHEMAS | SYSTEM_SCHEMAS)
            and not any(n.startswith("pg_") for n in policy["schemas"]),
            "RECOVERY_POLICY_MANAGED_SCHEMA_FORBIDDEN")
    require("public" in policy["schemas"] and set(policy["extensions"]) <= {"btree_gist", "pgcrypto"}
            and isinstance(policy["flyway"], str)
            and re.fullmatch(r"[0-9]+(?:\.[0-9]+)+", policy["flyway"]),
            "RECOVERY_POLICY_SELECTION_INVALID")
    require(all(type(policy[k]) is int and policy[k] > 0 for k in
                ("tmpfs_mib", "max_source_bytes", "max_archive_bytes", "max_rehearsal_seconds",
                 "max_snapshot_age_seconds", "max_tmpfs_used_bytes", "min_host_available_bytes"))
            and 512 <= policy["tmpfs_mib"] <= 8192
            and policy["max_snapshot_age_seconds"] <= policy["max_rehearsal_seconds"] <= 5400
            and 2048 * 1024 * 1024 <= policy["min_host_available_bytes"]
            and policy["max_source_bytes"] + policy["max_archive_bytes"] <= policy["max_tmpfs_used_bytes"]
            and policy["max_tmpfs_used_bytes"] <= policy["tmpfs_mib"] * 1024 * 1024
            and policy["max_source_bytes"] + policy["max_archive_bytes"] <=
                policy["tmpfs_mib"] * 1024 * 1024 // 2,
            "RECOVERY_POLICY_CAPACITY_INVALID")
    return policy, hashlib.sha256(raw).hexdigest()


if __name__ == "__main__":
    try:
        policy, _ = load_policy()
        print(policy["tmpfs_mib"])
    except Exception:
        raise SystemExit("RECOVERY_POLICY_AUTHORIZATION_BLOCKED") from None
