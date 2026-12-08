#!/usr/bin/env bash
# G1-CHG-101: separate OS identity and restricted network for a transient target.
# Isolation preflight has no secrets. Production mode requires signed policy.
set -Eeuo pipefail
stage=INITIAL_ARGUMENTS
# Report only controlled stage/line/status; never BASH_COMMAND or shell xtrace.
trap 'rc=$?; printf "RECOVERY_PREFLIGHT_FAILURE stage=%s line=%s rc=%s\n" "$stage" "$LINENO" "$rc" >&2' ERR
umask 077
export LC_ALL=C
ulimit -c 0
test "$#" -eq 2
report="$1"
mode="$2"
test ! -e "$report"
here="$(cd "$(dirname "$0")" && pwd)"
pgbin=/usr/lib/postgresql/17/bin
export PATH="$pgbin:/usr/bin:/bin:/usr/sbin:/sbin"
stage=MODE_AND_UID
test "$(id -u)" -ne 0
# The supervisory process must be running before target creation.
control="${G1_RECOVERY_METRICS_CONTROL:-}"
[[ "$control" =~ ^/tmp/g1-metrics-[1-9][0-9]*-[1-9][0-9]*$ ]]
test -d "$control"
test "$(stat -c '%a:%u' "$control")" = "700:$(id -u)"
test ! -e "$control/mount" && test ! -e "$control/ready"
# No privileged mutation before the supervisor records our process identity.
for ((i=0;i<100;i++)); do
  test -f "$control/worker.json" && break
  sleep 0.1
done
test -f "$control/worker.json"
case "$mode" in
  isolation-preflight)
    for key in PRODUCTION_DATABASE_URL ISOLATED_RESTORE_DATABASE_URL G1_SOURCE_DATABASE_URL G1_TARGET_DATABASE_URL G1_RECOVERY_READONLY_DATABASE_URL G1_RECOVERY_POLICY_B64; do
      test -z "$(printenv "$key" || true)" || { echo "PRODUCTION_SECRET_FORBIDDEN_IN_PREFLIGHT"; exit 1; }
    done
    capacity=512
    ;;
  authorized-production-rehearsal)
    capacity="$(PYTHONDONTWRITEBYTECODE=1 python3 "$here/g1_recovery_policy.py")"
    test -n "$(printenv G1_RECOVERY_READONLY_DATABASE_URL || true)"
    ;;
  *) exit 1 ;;
esac
[[ "$capacity" =~ ^[0-9]+$ && "$capacity" -ge 512 && "$capacity" -le 8192 ]]
# Fail closed if process memory could be swapped. Never change host swap policy.
stage=HOST_MEMORY_PREFLIGHT
test -r /proc/swaps
swap_lines="$(wc -l < /proc/swaps)"
avail="$(awk '/^MemAvailable:/ {print $2}' /proc/meminfo)"
[[ "$swap_lines" =~ ^[0-9]+$ && "$avail" =~ ^[0-9]+$ ]]
printf 'RECOVERY_HOST_PREFLIGHT swap_entries=%s mem_available_kib=%s required_kib=%s\n' "$((swap_lines - 1))" "$avail" "$(( (capacity + 2048) * 1024 ))"
test "$swap_lines" -eq 1 || { echo "RECOVERY_HOST_SWAP_ACTIVE_OR_UNKNOWN"; exit 1; }
test "$avail" -ge "$(( (capacity + 2048) * 1024 ))" || { echo "RECOVERY_RUNNER_MEMORY_LIMIT"; exit 1; }
stage=TEMP_ROOT_CREATION
read -r root account < <(python3 - "$control" <<'PY'
import json, sys
from pathlib import Path
p = json.loads((Path(sys.argv[1]) / "plan.json").read_text())
print(p["root"], p["account"])
PY
)
[[ "$root" =~ ^/tmp/g1-target\.[a-f0-9]{8}$ && "$account" =~ ^g1pg[a-f0-9]{12}$ ]]
test -d "$root" && test ! -L "$root"
test "$(stat -c '%a:%u' "$root")" = "700:$(id -u)"
test "$(find "$root" -mindepth 1 -print -quit)" = ""
target="$root/target"
created=0
started=0
v4=0
v6=0
target_uid=""
verified=0
production_result=""
fixture_result=""
provision_start_ns="$(python3 -c 'import time; print(time.monotonic_ns())')"
cleanup_start_ns=0
as_pg() {
  env -i PATH="/usr/bin:/bin:/usr/sbin:/sbin" LC_ALL=C sudo -n -u "$account" env -i PATH="$pgbin:/usr/bin:/bin" HOME="$target" LC_ALL=C TMPDIR="$target" setpriv --no-new-privs "$@"
}
cleanup() {
  local rc=$?
  trap - EXIT ERR
  set +e
  cleanup_start_ns="$(python3 -c 'import time; print(time.monotonic_ns())')" || rc=1
  if [[ "$created" = 1 && -n "$target_uid" ]]; then
    if [[ "$started" = 1 ]] || sudo -n test -f "$target/data/postmaster.pid"; then
      as_pg "$pgbin/pg_ctl" -D "$target/data" -m fast -w -t 10 stop >/dev/null 2>&1 || rc=1
    fi
  fi
  # The journal-backed cleanup verifies process absence before removing any
  # firewall rules; errors are not mistaken for an empty process list.
  python3 "$here/g1_recovery_cleanup.py" --normal "$control" || rc=1
  if [[ "$rc" = 0 && "$verified" = 1 ]]; then
    python3 - "$report" "$mode" "$production_result" "$fixture_result" "$provision_start_ns" "$cleanup_start_ns" <<'PY'
import json, sys, time
mode = sys.argv[2]
if mode == "isolation-preflight":
    evidence = {"scope":"ISOLATION_PREFLIGHT_NO_PRODUCTION", "result":"PASS_NOT_G1_CERTIFIED",
                "distinct_os_uid":True, "runner_private_read_rejected":True,
                "new_target_tcp_connections_rejected":True, "source_access":False,
                "execution_sandbox_live_probe":"PASS",
                "synthetic_fixture_recovery":json.loads(sys.argv[4])}
else:
    evidence = json.loads(sys.argv[3])
    if evidence.get("result") != "PASS_NOT_G1_CERTIFIED":
        raise SystemExit("RECOVERY_EVIDENCE_INVALID")
evidence["target_shutdown_storage_removal_firewall_account_cleanup_verified"] = True
now = time.monotonic_ns()
evidence["cleanup_seconds"] = (now - int(sys.argv[6])) / 1e9
evidence["provision_and_work_seconds"] = (int(sys.argv[6]) - int(sys.argv[5])) / 1e9
if min(evidence["cleanup_seconds"], evidence["provision_and_work_seconds"]) < 0:
    raise SystemExit("RECOVERY_PHASE_CLOCK_INVALID")
with open(sys.argv[1], "x", encoding="utf-8") as stream:
    json.dump(evidence, stream, indent=2)
print("PROTECTED_TARGET_ISOLATION_AND_TEARDOWN=PASS_NOT_G1_CERTIFIED")
PY
    rc=$?
  elif [[ "$rc" = 0 ]]; then rc=1
  fi
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
stage=PRIVATE_TMPFS_MOUNT
# Traversal only: separate private directories below the memory-backed mount.
sudo -n mount -t tmpfs -o "size=${capacity}m,noswap,nodev,nosuid,noexec,mode=0711,uid=$(id -u),gid=$(id -g)" tmpfs "$root"
test "$(findmnt -n -o FSTYPE --mountpoint "$root")" = tmpfs
opts="$(findmnt -n -o OPTIONS --mountpoint "$root")"
for opt in noswap nodev nosuid noexec; do
  case ",$opts," in *,"$opt",*) ;; *) exit 1 ;; esac
done
test "$(stat -c '%a:%u:%g' "$root")" = "711:$(id -u):$(id -g)"
stage=METRICS_MONITOR_HANDSHAKE
printf '%s\n' "$root" > "$control/mount.tmp"
mv -- "$control/mount.tmp" "$control/mount"
for ((i=0;i<100;i++)); do
  test -f "$control/ready" && break
  sleep 0.1
done
test -f "$control/ready"
stage=TARGET_OS_ACCOUNT
mkdir -m 700 "$root/private"
test ! "$(id "$account" 2>/dev/null || true)"
sudo -n useradd --system --user-group --no-create-home --home-dir "$target" --shell /usr/sbin/nologin "$account"
created=1
target_uid="$(id -u "$account")"
[[ "$target_uid" =~ ^[0-9]+$ && "$target_uid" != 0 && "$target_uid" != "$(id -u)" ]]
printf '%s\n' "$target_uid" > "$control/uid.tmp"
mv -- "$control/uid.tmp" "$control/uid"
test "$(id -G "$account" | wc -w)" -eq 1
sudo -n install -d -m 700 -o "$account" -g "$account" "$target"
as_pg mkdir -m 700 "$target/socket"
stage=TARGET_FIREWALL
# New outbound IPv4 connections are refused for the target account; only
# replies on established connections are allowed. All IPv6 is refused.
sudo -n iptables -w -I OUTPUT 1 -m owner --uid-owner "$target_uid" -j REJECT
v4=1
sudo -n iptables -w -I OUTPUT 1 -m owner --uid-owner "$target_uid" -m conntrack --ctstate ESTABLISHED -j ACCEPT
sudo -n ip6tables -w -I OUTPUT 1 -m owner --uid-owner "$target_uid" -j REJECT
v6=1
sudo -n iptables -w -C OUTPUT -m owner --uid-owner "$target_uid" -j REJECT
sudo -n iptables -w -C OUTPUT -m owner --uid-owner "$target_uid" -m conntrack --ctstate ESTABLISHED -j ACCEPT
sudo -n ip6tables -w -C OUTPUT -m owner --uid-owner "$target_uid" -j REJECT
stage=TARGET_PRIVATE_READ_TEST
# Real negative filesystem test from the target account.
printf '%s\n' 'runner-private-fixture-not-a-secret' > "$root/private/sentinel"
if as_pg cat "$root/private/sentinel" >/dev/null 2>&1; then
  echo "RECOVERY_TARGET_PRIVATE_READ_ACCEPTED"; exit 1
fi
rm -- "$root/private/sentinel"
stage=TARGET_INITDB
# Password is generated into a runner-only file, copied only for initdb,
# and never inherited from the production source or passed in argv.
python3 - "$root" <<'PY'
import secrets, sys
from pathlib import Path
root = Path(sys.argv[1])
pw = secrets.token_urlsafe(48)
(root / "private" / "pw").write_text(pw+"\n")
(root / "pgpass").write_text("127.0.0.1:55439:*:g1_restore_admin:"+pw+"\n")
PY
sudo -n install -m 600 -o "$account" -g "$account" "$root/private/pw" "$target/pw"
as_pg "$pgbin/initdb" -D "$target/data" -U g1_restore_admin --auth-local=scram-sha-256 --auth-host=scram-sha-256 --pwfile="$target/pw" --encoding=UTF8 --locale=C > "$root/private/init.log" 2>&1
sudo -n rm -- "$target/pw"
rm -- "$root/private/pw"
stage=TARGET_START
test "$(stat -c '%u:%a' /usr/local/bin/g1-recovery-sandbox)" = "0:755"
as_pg /usr/local/bin/g1-recovery-sandbox "$target" -- "$pgbin/pg_ctl" -D "$target/data" -o "-p 55439 -c unix_socket_directories= -c listen_addresses=127.0.0.1 -c dynamic_shared_memory_type=mmap -c password_encryption=scram-sha-256 -c logging_collector=off -c log_statement=none" -l "$target/server.log" -w -t 30 start >/dev/null 2>&1
started=1
stage=TARGET_SQL_IDENTITY
query() {
  env -i PATH="$pgbin:/usr/bin:/bin" HOME="$root/private" LC_ALL=C PGHOST=127.0.0.1 PGPORT=55439 PGUSER=g1_restore_admin PGDATABASE=postgres PGPASSFILE="$root/pgpass" PGSSLMODE=disable PGCONNECT_TIMEOUT=5 "$pgbin/psql" -X -A -t -w -v ON_ERROR_STOP=1 -c "$1" 2>/dev/null
}
test "$(query "SELECT current_setting('server_version_num')::int/10000")" = 17
test "$(query "SELECT current_setting('listen_addresses')")" = 127.0.0.1
test -z "$(query "SHOW unix_socket_directories")"
test "$(query "SELECT count(*) FROM pg_hba_file_rules WHERE error IS NOT NULL OR auth_method IS DISTINCT FROM 'scram-sha-256'")" = 0
test "$(query "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE c.relkind IN ('r','p','S','v','m','f') AND n.nspname NOT IN ('pg_catalog','information_schema','pg_toast')")" = 0
live_id="$(query 'SELECT system_identifier::text FROM pg_control_system()')"
local_id="$(as_pg "$pgbin/pg_controldata" "$target/data" | awk -F: '/^Database system identifier:/ {gsub(/[[:space:]]/,"",$2); print $2}')"
[[ "$live_id" =~ ^[0-9]+$ && "$live_id" = "$local_id" ]]
pid="$(as_pg head -n1 "$target/data/postmaster.pid")"
[[ "$pid" =~ ^[1-9][0-9]*$ ]]
test "$(stat -c %u "/proc/$pid")" = "$target_uid"
stage=TARGET_EGRESS_TEST
# An actual target-originated TCP connection to its listening local server
# must fail, while the runner can connect. No external endpoint is contacted.
as_pg python3 - <<'PY'
import socket
try:
    socket.create_connection(("127.0.0.1", 55439), timeout=3)
except OSError:
    pass
else:
    raise SystemExit("RECOVERY_TARGET_OUTBOUND_CONNECTION_ACCEPTED")
PY
if env -i PATH="$pgbin:/usr/bin:/bin" HOME="$root/private" LC_ALL=C PGHOST=127.0.0.1 PGPORT=55439 PGUSER=g1_restore_admin PGDATABASE=postgres PGPASSWORD=invalid-preflight-password PGPASSFILE=/dev/null PGSSLMODE=disable PGCONNECT_TIMEOUT=5 "$pgbin/psql" -X -w -v ON_ERROR_STOP=1 -c 'SELECT 1' >/dev/null 2>&1; then
  echo "RECOVERY_TARGET_WRONG_PASSWORD_ACCEPTED"; exit 1
fi
test "$(query 'SELECT 1')" = 1
echo "PROTECTED_TARGET_DISTINCT_UID_AND_PRIVATE_READ_AND_EGRESS_TEST=PASS"
stage=SHARED_TARGET_RECHECK_OR_AUTHORIZED_REHEARSAL
# Exercise the inherited controls in a real server-side child before source access.
PYTHONDONTWRITEBYTECODE=1 python3 "$here/g1_sandbox_probe.py" "$root" "$account"
# Test-only fault injection pauses with actual PostgreSQL and firewall rules.
if [[ -n "${G1_RECOVERY_TEST_PAUSE:-}" ]]; then
  test "$mode" = isolation-preflight
  test "$GITHUB_EVENT_NAME" = pull_request
  test "$G1_RECOVERY_TEST_PAUSE" = 1
  touch "$control/fault-ready"
  sleep 90
  exit 1
fi
if [[ "$mode" = authorized-production-rehearsal ]]; then
  production_result="$(PYTHONDONTWRITEBYTECODE=1 python3 "$here/g1_authorized_ephemeral_restore.py" "$root" "$live_id" "$account")"
  test -n "$production_result"
else
  PYTHONDONTWRITEBYTECODE=1 python3 "$here/g1_authorized_ephemeral_restore.py" --target-preflight "$root" "$live_id" "$account"
  fixture_result="$(PYTHONDONTWRITEBYTECODE=1 python3 "$here/g1_metrics_fixture.py" "$root")"
  test -n "$fixture_result"
fi
verified=1
