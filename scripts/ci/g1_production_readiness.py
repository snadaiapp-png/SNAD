#!/usr/bin/env python3
"""Fail-closed G1 metadata preflight. This is NOT a release or payment approval."""
import argparse
import json
import sys

CRITICAL_TABLES = ("tenants", "access_capabilities", "platform_audit_logs")
REQUIRED_FIELDS = ("flyway_head", "control_plane_present", "rls_off",
                   "rls_off_write", "tables_total", "security_definers",
                   "runtime_executable_definers", "critical_runtime_dml")


def evaluate(snapshot, expected_flyway):
    errors = []
    if not isinstance(snapshot, dict):
        return ["snapshot must be a JSON object"]
    for field in REQUIRED_FIELDS:
        if field not in snapshot:
            errors.append(f"missing field: {field}")
    if errors:
        return errors
    if not isinstance(snapshot["flyway_head"], str) or not snapshot["flyway_head"]:
        errors.append("invalid flyway_head")
    elif snapshot["flyway_head"] != expected_flyway:
        errors.append(f"Flyway drift: observed={snapshot['flyway_head']} expected={expected_flyway}")
    if snapshot["control_plane_present"] is not True:
        errors.append("sanad_control_plane role absent or unverified")
    for field in ("rls_off", "rls_off_write", "tables_total",
                  "security_definers", "runtime_executable_definers"):
        v = snapshot[field]
        if type(v) is not int or v < 0:
            errors.append(f"invalid {field}")
    # Global RLS-off catalogs may be defensible only when separately reviewed.
    reviewed = snapshot.get("approved_rls_off_exceptions")
    if type(reviewed) is not int or reviewed < 0 or (
        type(snapshot["rls_off"]) is int and reviewed != snapshot["rls_off"]
    ):
        errors.append("missing or incomplete independent RLS-off disposition")
    if type(snapshot["rls_off_write"]) is int and snapshot["rls_off_write"] != 0:
        errors.append("RLS-off tables still allow runtime UPDATE/DELETE")
    dml = snapshot["critical_runtime_dml"]
    if not isinstance(dml, dict):
        errors.append("critical_runtime_dml must be object")
    else:
        for name in CRITICAL_TABLES:
            acl = dml.get(name)
            if not isinstance(acl, dict) or set(acl) != {"update", "delete"} or any(
                type(acl[k]) is not bool for k in ("update", "delete")
            ):
                errors.append(f"missing/invalid runtime ACL for {name}")
            elif acl["update"] or acl["delete"]:
                errors.append(f"runtime UPDATE/DELETE still available on {name}")
    # A privileged function is not intrinsically unsafe, but each runtime
    # call path must have a real independent risk disposition.
    approved = snapshot.get("reviewed_runtime_definer_callers")
    count = snapshot["runtime_executable_definers"]
    if type(approved) is not int or approved < 0 or type(count) is not int or approved != count:
        errors.append("SECURITY DEFINER runtime caller review missing/incomplete")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", required=True, help="metadata-only JSON snapshot")
    parser.add_argument("--expected-flyway", required=True, help="explicit, approved Flyway target")
    args = parser.parse_args()
    try:
        with open(args.input, encoding="utf-8") as fh:
            snapshot = json.load(fh)
        errors = evaluate(snapshot, args.expected_flyway)
    except (OSError, ValueError, TypeError) as exc:
        errors = [f"snapshot unreadable/invalid: {type(exc).__name__}"]
    result = "BLOCKED" if errors else "PREFLIGHT_CONDITIONS_MET_NOT_RELEASE_APPROVED"
    print(json.dumps({"result": result, "findings": errors}, ensure_ascii=False, indent=2))
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
