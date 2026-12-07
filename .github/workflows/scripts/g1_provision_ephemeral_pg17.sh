#!/usr/bin/env bash
# G1-CHG-101: provision a real disposable PostgreSQL 17 target.
# Production-derived mode is possible only through a signed run-bound policy.
# Existing preflight and synthetic modes must never receive production credentials.
set -euo pipefail
umask 077
export LC_ALL=C
for key in PRODUCTION_DATABASE_URL ISOLATED_RESTORE_DATABASE_URL G1_SOURCE_DATABASE_URL G1_TARGET_DATABASE_URL; do
  if [[ -n "$(printenv "$key" || true)" ]]; then
    echo "::error::PRODUCTION_CONNECTION_FORBIDDEN_IN_TARGET_PREFLIGHT"
    exit 1
  fi
done
pgbin=/usr/lib/postgresql/17/bin
test -x "$pgbin/initdb"
test -x "$pgbin/pg_ctl"
test "$(id -u)" -ne 0
test "$#" -ge 1 && test "$#" -le 2
report="$1"
mode="${2:-empty-target}"
case "$mode" in
  empty-target|synthetic-scoped-restore|authorized-production-rehearsal) ;;
  *) echo "::error::UNSUPPORTED_TARGET_PROVISION_MODE"; exit 1 ;;
esac
test ! -e "$report"
capacity=512
production_result=""
if [[ "$mode" = authorized-production-rehearsal ]]; then
  # Independently supplied signed policy is validated before provisioning.
  capacity="$(PYTHONDONTWRITEBYTECODE=1 python3 "$(dirname "$0")/g1_recovery_policy.py")"
  [[ "$capacity" =~ ^[0-9]+$ && "$capacity" -ge 512 && "$capacity" -le 8192 ]]
  test -n "${G1_RECOVERY_READONLY_DATABASE_URL:-}"
  test "$(wc -l < /proc/swaps)" -eq 1
  ulimit -c 0
  available_kib="$(awk '/^MemAvailable:/ {print $2}' /proc/meminfo)"
  [[ "$available_kib" =~ ^[0-9]+$ ]]
  test "$available_kib" -ge "$(( (capacity + 2048) * 1024 ))" || {
    echo "::error::RECOVERY_RUNNER_MEMORY_LIMIT"; exit 1;
  }
else
  for key in G1_RECOVERY_READONLY_DATABASE_URL G1_RECOVERY_POLICY_B64 G1_RECOVERY_POLICY_SIGNATURE_B64 G1_RECOVERY_SOURCE_CA_PEM_B64; do
    if [[ -n "$(printenv "$key" || true)" ]]; then
      echo "::error::PRODUCTION_CONNECTION_FORBIDDEN_IN_TARGET_PREFLIGHT"
      exit 1
    fi
  done
fi
# 512 MiB remains the default test-only capacity. Production uses signed budget.
root="$(mktemp -d /tmp/g1-target.XXXXXXXX)"
started=0
verified=0
integration=0
swap_state=UNKNOWN
cleanup() {
  local rc=$?
  trap - EXIT
  set +e
  if mountpoint -q "$root"; then
    if [[ "$started" = 1 || -f "$root/data/postmaster.pid" ]]; then
      env -i PATH="$pgbin:/usr/bin:/bin" HOME="$root" LC_ALL=C "$pgbin/pg_ctl" -D "$root/data" -m fast -w -t 30 stop >/dev/null 2>&1
      if [[ $? != 0 ]]; then
        echo "::error::TARGET_SHUTDOWN_NOT_VERIFIED"
        exit 1
      fi
    fi
    if [[ -f "$root/data/postmaster.pid" ]]; then
      echo "::error::TARGET_POSTMASTER_PID_REMAINS"
      exit 1
    fi
    rm -rf -- "$root/data" "$root/socket" "$root/pw" "$root/pgpass" "$root/server.log" "$root/init.log" "$root/production-work"
    if [[ $? != 0 || -n "$(find "$root" -mindepth 1 -maxdepth 1 -print -quit)" ]]; then
      echo "::error::TARGET_RESIDUE"
      rc=1
    fi
    sudo umount "$root" || rc=1
  fi
  if mountpoint -q "$root"; then
    echo "::error::TARGET_UNMOUNT_NOT_VERIFIED"
    exit 1
  fi
  rmdir "$root" || rc=1
  if [[ "$rc" = 0 && "$verified" = 1 && "$mode" = authorized-production-rehearsal ]]; then
    python3 - "$report" "$production_result" <<'PY'
import json, sys
report = json.loads(sys.argv[2])
if report["result"] != "PASS_NOT_G1_CERTIFIED":
    raise SystemExit("RECOVERY_EVIDENCE_INVALID")
report["target_shutdown_and_unmount_verified"] = True
with open(sys.argv[1], "x", encoding="utf-8") as stream:
    json.dump(report, stream, indent=2)
print("AUTHORIZED_EPHEMERAL_REHEARSAL_AND_TEARDOWN=PASS_NOT_G1_CERTIFIED")
PY
    rc=$?
  elif [[ "$rc" = 0 && "$verified" = 1 ]]; then
    python3 - "$report" "$swap_state" "$integration" <<'PY'
import json, sys
from datetime import datetime, timezone
result = {
    "scope": ("SCOPED_SYNTHETIC_SAME_JOB_INTEGRATION" if sys.argv[3] == "1" else "EMPTY_TARGET_PROVISIONING_ONLY"),
    "result": "PASS_NOT_G1_CERTIFIED",
    "postgres_major": 17,
    "mount": "private tmpfs, noswap,nodev,nosuid,noexec",
    "mount_capacity_mib": 512,
    "loopback_only": True,
    "scram_authentication": "correct password accepted; wrong password rejected",
    "target_empty_before_operation": True,
    "target_empty": sys.argv[3] != "1",
    "local_control_file_matches_live_system_identifier": True,
    "target_shutdown_and_unmount_verified": True,
    "host_swap_observed": sys.argv[2],
    "source_target_cluster_distinct": ("VERIFIED_SYNTHETIC_ONLY" if sys.argv[3] == "1" else "NOT_TESTED_NO_SOURCE_CONNECTION"),
    "scoped_synthetic_restore": sys.argv[3] == "1",
    "same_job_provision_restore_teardown": sys.argv[3] == "1",
    "independent_target_authorization": "NOT_GRANTED",
    "production_data_custody": "NOT_APPROVED",
    "production_access": False,
    "production_backup": False,
    "production_restore": False,
    "g1_certified": False,
    "utc": datetime.now(timezone.utc).isoformat(),
}
with open(sys.argv[1], "x", encoding="utf-8") as stream:
    json.dump(result, stream, indent=2)
print("EMPTY_TARGET_PROVISION_AND_TEARDOWN=PASS_NOT_G1_CERTIFIED" if sys.argv[3] != "1" else "SAME_JOB_PROVISION_RESTORE_TEARDOWN=PASS_NOT_G1_CERTIFIED")
PY
    rc=$?
  elif [[ "$rc" = 0 ]]; then
    rc=1
  fi
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
sudo mount -t tmpfs -o "size=${capacity}m,noswap,nodev,nosuid,noexec,mode=0700,uid=$(id -u),gid=$(id -g)" tmpfs "$root"
test "$(findmnt -n -o FSTYPE --mountpoint "$root")" = tmpfs
opts="$(findmnt -n -o OPTIONS --mountpoint "$root")"
for opt in noswap nodev nosuid noexec; do
  case ",$opts," in
    *,"$opt",*) ;;
    *) echo "::error::TARGET_MOUNT_FLAG_MISSING:$opt"; exit 1 ;;
  esac
done
test "$(stat -c '%a:%u:%g' "$root")" = "700:$(id -u):$(id -g)"
if [[ -r /proc/swaps ]]; then
  if [[ "$(wc -l < /proc/swaps)" -eq 1 ]]; then swap_state=NONE; else swap_state=ACTIVE; fi
fi
# Random local-only credentials, never written to GITHUB_ENV or stdout.
port=55439
admin=g1_restore_admin
mkdir -m 700 "$root/socket"
python3 - "$root" "$port" "$admin" <<'PY'
import os, secrets, sys
root, port, admin = sys.argv[1:]
password = secrets.token_urlsafe(48)
for name, value in (("pw", password + "\n"),
                    ("pgpass", f"127.0.0.1:{port}:*:{admin}:{password}\n")):
    fd = os.open(os.path.join(root, name), os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as stream:
        stream.write(value)
PY
export TMPDIR="$root"
env -i PATH="$pgbin:/usr/bin:/bin" HOME="$root" LC_ALL=C TMPDIR="$root" "$pgbin/initdb" -D "$root/data" -U "$admin" --auth-local=scram-sha-256 --auth-host=scram-sha-256 \
  --pwfile="$root/pw" --encoding=UTF8 --locale=C > "$root/init.log" 2>&1
rm -- "$root/pw"
env -i PATH="$pgbin:/usr/bin:/bin" HOME="$root" LC_ALL=C TMPDIR="$root" "$pgbin/pg_ctl" -D "$root/data" -o "-p $port -k $root/socket -c listen_addresses=127.0.0.1 -c unix_socket_permissions=0700 -c password_encryption=scram-sha-256 -c logging_collector=off -c log_statement=none" \
  -l "$root/server.log" -w -t 30 start >/dev/null 2>&1
started=1
# Clean libpq environment: no inherited service/host/credential overrides.
query() {
  env -i PATH="$pgbin:/usr/bin:/bin" HOME="$HOME" LC_ALL=C \
    PGHOST=127.0.0.1 PGPORT="$port" PGUSER="$admin" PGDATABASE=postgres \
    PGPASSFILE="$root/pgpass" PGSSLMODE=disable PGCONNECT_TIMEOUT=5 \
    "$pgbin/psql" -X -A -t -w -v ON_ERROR_STOP=1 -c "$1" 2>/dev/null
}
test "$(query "SELECT current_setting('server_version_num')::int / 10000")" = 17
test "$(query "SELECT current_setting('listen_addresses')")" = 127.0.0.1
test "$(query "SELECT current_setting('password_encryption')")" = scram-sha-256
test "$(query "SELECT count(*) FROM pg_hba_file_rules WHERE error IS NOT NULL OR auth_method IS DISTINCT FROM 'scram-sha-256'")" = 0
test "$(query "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE c.relkind IN ('r','p','S','v','m','f') AND n.nspname NOT IN ('pg_catalog','information_schema','pg_toast')")" = 0
live_id="$(query 'SELECT system_identifier::text FROM pg_control_system()')"
local_id="$("$pgbin/pg_controldata" "$root/data" | awk -F: '/^Database system identifier:/ {gsub(/[[:space:]]/,"",$2); print $2}')"
[[ "$live_id" =~ ^[0-9]+$ && "$live_id" = "$local_id" ]]
if env -i PATH="$pgbin:/usr/bin:/bin" HOME="$HOME" LC_ALL=C \
    PGHOST=127.0.0.1 PGPORT="$port" PGUSER="$admin" PGDATABASE=postgres \
    PGPASSWORD=deliberately-invalid-test-password PGPASSFILE=/dev/null PGSSLMODE=disable PGCONNECT_TIMEOUT=5 \
    "$pgbin/psql" -X -w -v ON_ERROR_STOP=1 -c 'SELECT 1' >/dev/null 2>&1; then
  echo "::error::TARGET_WRONG_PASSWORD_ACCEPTED"
  exit 1
fi
test "$(query 'SELECT 1')" = 1
if [[ "$mode" = synthetic-scoped-restore ]]; then
  PYTHONDONTWRITEBYTECODE=1 python3 "$(dirname "$0")/g1_scoped_ephemeral_integration.py" "$root" "$live_id"
  integration=1
elif [[ "$mode" = authorized-production-rehearsal ]]; then
  production_result="$(PYTHONDONTWRITEBYTECODE=1 python3 "$(dirname "$0")/g1_authorized_ephemeral_restore.py" "$root" "$live_id")"
  test -n "$production_result"
fi
verified=1
# EXIT trap must stop server, remove all files and unmount before report.
