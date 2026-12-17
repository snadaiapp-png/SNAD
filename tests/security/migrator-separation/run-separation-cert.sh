#!/usr/bin/env bash
# ============================================================================
# SANAD P0 (Issue #1462) — MIGRATOR/RUNTIME SEPARATION ACCEPTANCE MATRIX
# Article 4 of the P0 final remediation executive order.
#
# Real connections as the intended roles on an isolated host-native
# PostgreSQL 17.6 cluster with the project-pinned Flyway CLI 11.7.2:
#   * Flyway runs as sanad_migrator on a database declaring
#     sanad.deployment_topology='separated';
#   * every runtime probe connects as the restricted role sanad
#     (NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE);
#   * SQLSTATE + exit codes are recorded for every probe; any unexpected
#     outcome fails the gate (fail closed). No simulation, no mocks.
#
# Environment (all optional; defaults target a local isolated cluster):
#   SEP_PGHOST (127.0.0.1)  SEP_PGPORT (55432)
#   SEP_FLYWAY (/tmp/flyway/flyway)  SEP_REPO (repo root, auto-detected)
#   SEP_ADMIN_PSQL (psql command with superuser access; default
#                   "psql -h $SEP_PGHOST -p $SEP_PGPORT -U postgres")
#   SEP_KEEP_DB=1 to keep the certification database for inspection.
# ============================================================================
set -uo pipefail
export LC_ALL=C.UTF-8

SEP_PGHOST="${SEP_PGHOST:-127.0.0.1}"
SEP_PGPORT="${SEP_PGPORT:-55432}"
SEP_FLYWAY="${SEP_FLYWAY:-/tmp/flyway/flyway}"
SEP_ADMIN_PSQL="${SEP_ADMIN_PSQL:-psql -h ${SEP_PGHOST} -p ${SEP_PGPORT} -U postgres}"
SEP_DB="${SEP_DB:-separation_cert}"
SEP_KEEP_DB="${SEP_KEEP_DB:-0}"
# The database name is interpolated into administrative SQL statements.
# Reject arbitrary SQL fragments and non-certification database names.
if [[ ! "$SEP_DB" =~ ^separation_cert(_[a-z0-9_]+)?$ ]] || [ "${#SEP_DB}" -gt 63 ]; then
  echo "::error::Unsafe SEP_DB: expected separation_cert or separation_cert_<suffix>" >&2
  exit 1
fi
if [[ "$SEP_KEEP_DB" != "0" && "$SEP_KEEP_DB" != "1" ]]; then
  echo "::error::SEP_KEEP_DB must be 0 or 1" >&2
  exit 1
fi
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# Serialize invocations of this checkout before touching cluster-wide roles.
# Lock the existing script inode (read-only) rather than a writable /tmp path.
command -v flock >/dev/null 2>&1 || { echo "::error::flock is required" >&2; exit 1; }
exec 9< "${BASH_SOURCE[0]}" || exit 1
flock -n 9 || { echo "::error::Another certification is running from this checkout" >&2; exit 1; }
SEP_REPO="${SEP_REPO:-$(cd "$SCRIPT_DIR/../../.." && pwd)}"
MIG_LOC="$SEP_REPO/apps/sanad-platform/src/main/resources/db/migration"
VEN_LOC="$SEP_REPO/apps/sanad-platform/src/main/resources/db/vendor/postgresql"
LOCS="filesystem:$MIG_LOC,filesystem:$VEN_LOC"
# V20261115_1 (platform_audit_logs append-only runtime ACL, C4 audit-ledger
# hardening) advanced the chain head, aligned 2026-11-17 with S9/S10;
# SANAD scope-audit remediation — reviewer conditional approval for remediation only
# (2026-11-16) advances the watermark: 20261113.1 -> 20261116.2 (V20261116_1 global
# hostname uniqueness index + V20261116_2 platform subscription-owner resolver with
# S1 per-tenant FORCE-RLS backfill / S3 delete-cycle trigger / S6 default-deny ACL).
# Recorded per watermark policy; no silent value bump.
# Session 12 (2026-11-20) recovery: V20261117_1 (WS7 website tenant-scoped
# integrity) + V20261117_2 (platform subscription owner runtime grants) restored
# from certified 10c evidence (head 767ed0ee manifest watermark 20261117.2);
# watermark advances 20261116.2 -> 20261117.2. Recorded here, not silent.
# G1/C4 PR-2 remediation (2026-11-21, doc 20 P0-1/P1-3): V20261118_1 (tenants
# control-plane ACL) + V20261118_2 (access_capabilities control-plane ACL)
# advance the watermark 20261117.2 -> 20261118.2. Recorded per watermark
# policy; no silent value bump.
# C4 reference-catalog ACL migration (2026-12-14); exact new head.
EXPECTED_HEAD="20261217.2"
ART="${SEP_ARTIFACTS:-/tmp/separation-cert-artifacts}"
# Evidence must be isolated to this run; never follow an existing symlink
# or overwrite previous certification evidence on a reused host.
umask 077
[ ! -L "$ART" ] || { echo "::error::Evidence directory is a symlink" >&2; exit 1; }
if [ -e "$ART" ]; then
  [ -d "$ART" ] && [ -z "$(ls -A "$ART")" ] || {
    echo "::error::Evidence directory already contains data; choose a fresh SEP_ARTIFACTS" >&2
    exit 1
  }
else
  mkdir -m 700 -p "$ART" || exit 1
fi
TSV="$ART/matrix.tsv"; : > "$TSV"
SUMMARY="$ART/summary.md"
FAILURES=0

gate() { echo "GATE [$1] $2"; echo "GATE [$1] $2" >> "$SUMMARY"; }
die()  { echo "::error::GATE [$1] FAILED: $2"; echo "GATE [$1] FAILED: $2" >> "$SUMMARY";
         echo "FAILURES=$FAILURES" >> "$SUMMARY"; exit 1; }
# On any failure preserve the isolated database and all evidence for forensics.
# Never attempt automatic role/database cleanup: it can erase the root cause.
on_exit() {
  local status=$?
  trap - EXIT
  # S1 can exit before its normal unset; clear Flyway credentials on all exits.
  unset FLYWAY_PASSWORD SEP_CTX_KEY
  if [ "$status" -ne 0 ]; then
    # A failure can occur before provisioning; do not claim resources exist.
    printf 'EXIT_STATUS=%s\nAUTO_CLEANUP_ON_FAILURE=SKIPPED\nRESOURCE_EXISTENCE=UNVERIFIED\n' "$status" >> "$SUMMARY"
    printf '::error::Separation certification exited %s; no automatic cleanup attempted; inspect resources before recovery\n' "$status" >&2
  fi
}
trap on_exit EXIT

# --- connection helpers -----------------------------------------------------
admin()   { $SEP_ADMIN_PSQL -X -v ON_ERROR_STOP=1 -d "$2" -Atc "$3"; }
# Never expose SQL containing ephemeral passwords in the psql -c process argv.
admin_secret() { printf '%s\n' "$1" | $SEP_ADMIN_PSQL -X -v ON_ERROR_STOP=1 -d postgres -At >/dev/null; }
runtime_out=""; runtime_rc=0; runtime_err=""; runtime_sqlstate=""
runtime_capture() { # runtime_capture <db> <sql> [tenant_guc]
  local guc_args=()
  if [ $# -ge 3 ] && [ "$3" = "__EMPTY_GUC__" ]; then
    # Explicit empty GUC is distinct from an unset GUC; exercise both paths.
    guc_args=(PGOPTIONS="-c app.tenant_id=")
  elif [ $# -ge 3 ] && [ -n "$3" ]; then
    guc_args=(PGOPTIONS="-c app.tenant_id=$3")
  fi
  # Never inherit an ambient PGOPTIONS tenant context into an unset-GUC probe.
  # Explicit tenant probes supply their own controlled PGOPTIONS value.
  if [ $# -ge 3 ] && [ -n "$3" ] && [ "$3" != "__EMPTY_GUC__" ]; then
    # The certification harness represents the trusted application signer.
    # Bind the per-transaction HMAC through psql protocol parameters; never
    # put the secret in the query, process argv, runtime role, or evidence log.
    runtime_out=$(env -u PGOPTIONS -u PGHOSTADDR -u PGSERVICE -u PGSERVICEFILE \
      SANAD_TENANT_CTX_HMAC_KEY="$SEP_CTX_KEY" PGPASSWORD="$SEP_RUN_PW" \
      psql -X -h "$SEP_PGHOST" -p "$SEP_PGPORT" -U sanad -d "$1" \
        -v ON_ERROR_STOP=1 -v VERBOSITY=verbose -At 2>"$ART/last-err.txt" <<SQL | sed '/^BEGIN$/d; /^COMMIT$/d'
\getenv ctx_key SANAD_TENANT_CTX_HMAC_KEY
BEGIN;
SELECT public.app_bind_tenant_ctx('$3'::uuid, encode(hmac(
  convert_to('$3' || ':' || txid_current()::text || ':' || pg_backend_pid()::text, 'UTF8'),
  decode(\$1, 'hex'), 'sha256'), 'hex')) AS bound
\bind :ctx_key
\gset
$2;
COMMIT;
SQL
    )
  else
    runtime_out=$(env -u PGOPTIONS -u PGHOSTADDR -u PGSERVICE -u PGSERVICEFILE PGPASSWORD="$SEP_RUN_PW" "${guc_args[@]}" \
      psql -X -h "$SEP_PGHOST" -p "$SEP_PGPORT" -U sanad -d "$1" \
        -v ON_ERROR_STOP=1 -v VERBOSITY=verbose -qAtc "$2" 2>"$ART/last-err.txt")
  fi
  runtime_rc=$?
  runtime_err=$(cat "$ART/last-err.txt")
  # VERBOSITY=verbose emits "ERROR:  42501: ..."; whitespace varies.
  # Extract only an explicit five-character SQLSTATE attached to ERROR.
  runtime_sqlstate=$(printf '%s\n' "$runtime_err" | sed -nE 's/^.*ERROR:[[:space:]]+([0-9A-Z]{5}):.*$/\1/p' | head -1)
  [ -z "$runtime_sqlstate" ] && runtime_sqlstate=$(printf '%s\n' "$runtime_err" | sed -nE 's/^.*SQLSTATE:[[:space:]]*([0-9A-Z]{5})([^0-9A-Z]|$).*$/\1/p' | head -1)
  # Never infer SQLSTATE from localized/free-form error messages.
  # A negative security probe passes only with a real PostgreSQL SQLSTATE.
}

cp_out=""; cp_rc=0; cp_err=""
cp_capture() { # cp_capture <db> <sql> — dedicated control-plane connection
  cp_out=$(env -u PGOPTIONS -u PGHOSTADDR -u PGSERVICE -u PGSERVICEFILE PGPASSWORD="$SEP_CP_PW" \
       psql -X -h "$SEP_PGHOST" -p "$SEP_PGPORT" -U sanad_control_plane -d "$1" \
       -v ON_ERROR_STOP=1 -qAtc "$2" 2>"$ART/last-cp-err.txt")
  cp_rc=$?
  cp_err=$(cat "$ART/last-cp-err.txt")
}
expect_cp_pass() { # expect_cp_pass <id> <db> <sql>
  cp_capture "$2" "$3"
  if [ $cp_rc -eq 0 ]; then record "$1" PASS PASS "$cp_out"
  else record "$1" PASS "FAIL(rc=$cp_rc)" "$cp_err"; fail; fi
}
expect_cp_value() { # expect_cp_value <id> <db> <sql> <expected>
  cp_capture "$2" "$3"
  if [ $cp_rc -eq 0 ] && [ "$cp_out" = "$4" ]; then record "$1" "$4" "$cp_out" ok
  else record "$1" "$4" "FAIL(rc=$cp_rc out='$cp_out')" "$cp_err"; fail; fi
}
record() { # record <id> <expected> <actual_outcome> <detail>
  printf '%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$(echo "$4" | tr '\n' ' ' | cut -c1-160)" >> "$TSV"
  echo "  [$1] expected=$2 got=$3 | $(echo "$4" | head -1 | cut -c1-120)"
}
fail()  { FAILURES=$((FAILURES+1)); }

expect_pass() { # expect_pass <id> <db> <sql> [guc]
  runtime_capture "$2" "$3" "${4:-}"
  if [ $runtime_rc -eq 0 ]; then record "$1" PASS PASS "$runtime_out"
  else record "$1" PASS "FAIL(rc=$runtime_rc,$runtime_sqlstate)" "$runtime_err"; fail; fi
}
expect_deny() { # expect_deny <id> <db> <sql> [guc] [expected_sqlstate]
  local want_state="${5:-42501}"
  runtime_capture "$2" "$3" "${4:-}"
  if [ $runtime_rc -ne 0 ] && [ "$runtime_sqlstate" = "$want_state" ]; then
    record "$1" "DENY($want_state)" "DENY($runtime_sqlstate)" "$runtime_err"
  else
    record "$1" "DENY($want_state)" "FAIL(rc=$runtime_rc,$runtime_sqlstate)" "$runtime_out $runtime_err"; fail; fi
}
expect_value() { # expect_value <id> <db> <sql> <expected> [guc]
  runtime_capture "$2" "$3" "${5:-}"
  if [ $runtime_rc -eq 0 ] && [ "$runtime_out" = "$4" ]; then record "$1" "$4" "$runtime_out" ok
  else record "$1" "$4" "FAIL(rc=$runtime_rc out='$runtime_out')" "$runtime_err"; fail; fi
}
expect_zero_effect() { # DML that must affect ZERO rows (fail-closed invisibility)
  runtime_capture "$2" "$3" "${4:-}"
  if [ "$runtime_rc" -eq 0 ] && { [ "$runtime_out" = "UPDATE 0" ] || [ "$runtime_out" = "DELETE 0" ]; }; then
    record "$1" "ZERO_EFFECT" "$runtime_out" ok
  else record "$1" "ZERO_EFFECT" "FAIL(rc=$runtime_rc out='$runtime_out')" "$runtime_err"; fail; fi
}

# ============================================================================
# S0 — provision roles + separated database (admin actor)
# ============================================================================
: > "$SUMMARY"
gate S0 "provision sanad_migrator + restricted sanad + database $SEP_DB (separated topology)"
# This script changes cluster-wide roles and passwords. Refuse execution unless
# explicitly authorized for an isolated, disposable PostgreSQL cluster.
[ "${SEP_ISOLATED_CLUSTER:-0}" = "1" ] || die S0 "SEP_ISOLATED_CLUSTER=1 required before cluster-wide role changes"
case "$SEP_PGHOST" in
  127.0.0.1|localhost|::1) ;;
  *) die S0 "refusing role mutations on non-loopback SEP_PGHOST=$SEP_PGHOST" ;;
esac
admin postgres postgres "SELECT 1" >/dev/null 2>&1 || die S0 "admin psql unavailable: $SEP_ADMIN_PSQL"
# A disposable certification cluster must have no other user databases.
# Check this BEFORE touching existing roles, even when SEP_DB is absent.
other_dbs=$(admin postgres postgres "SELECT count(*) FROM pg_database WHERE datistemplate=false AND datname <> 'postgres'")
[ "$other_dbs" = "0" ] || die S0 "cluster contains $other_dbs non-system database(s); refusing role mutations"
# Never destroy a pre-existing database, even on a mistakenly targeted host.
# Certification requires a fresh disposable database provisioned by this run.
if [ "$(admin postgres postgres "SELECT count(*) FROM pg_database WHERE datname='$SEP_DB'")" != "0" ]; then
  die S0 "database $SEP_DB already exists; refusing destructive replacement"
fi
# An existing runtime role may belong to a different application database or
# carry grants not visible from the database-count preflight. Never reset it.
existing_roles=$(admin postgres postgres "SELECT count(*) FROM pg_roles WHERE rolname IN ('sanad','sanad_migrator')")
[ "$existing_roles" = "0" ] || die S0 "existing sanad or sanad_migrator role detected; refusing shared cluster identity changes"
# Passwords are embedded in administrative SQL; accept only fixed-length hex.
: "${SEP_MIG_PW:?SEP_MIG_PW must be supplied for disposable migrator provisioning}"
[[ "$SEP_MIG_PW" =~ ^[0-9a-fA-F]{48}$ ]] || die S0 "SEP_MIG_PW must be 48 hex characters"
SEP_RUN_PW="${SEP_RUN_PW:-$(openssl rand -hex 24)}"
[[ "$SEP_RUN_PW" =~ ^[0-9a-fA-F]{48}$ ]] || die S0 "SEP_RUN_PW must be 48 hex characters"
admin postgres postgres "DO \$\$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad_migrator') THEN
    CREATE ROLE sanad_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad') THEN
    CREATE ROLE sanad LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;
  END IF;
END \$\$;" >/dev/null || die S0 "role provisioning failed"

# P0 V20261111_1: dedicated expired-row cleanup role + NON-INHERITING (SET-only)
# membership for the runtime identity — the chain requires it cluster-wide.
admin postgres postgres "DO \$\$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad_callback_replay_cleanup') THEN
    CREATE ROLE sanad_callback_replay_cleanup NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
  END IF;
END \$\$;" >/dev/null || die S0 "cleanup role provisioning failed"
admin postgres postgres "GRANT sanad_callback_replay_cleanup TO sanad WITH INHERIT FALSE" >/dev/null || die S0 "cleanup role membership failed"
# ORDER 11 / G1-C4 PR-2 (V20261118_1/V20261118_2): dedicated control-plane
# CONNECTION identity holding the tenants + access_capabilities lifecycle
# DML. LOGIN with a per-run ephemeral password; NO membership with the
# runtime in either direction (the forbidden SET ROLE escalation path is
# structurally absent). Fail closed on any pre-existing membership.
SEP_CP_PW="${SEP_CP_PW:-$(openssl rand -hex 24)}"
[[ "$SEP_CP_PW" =~ ^[0-9a-fA-F]{48}$ ]] || die S0 "SEP_CP_PW must be 48 hex characters"
admin postgres postgres "DO \$\$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad_control_plane') THEN
    CREATE ROLE sanad_control_plane LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
  END IF;
END \$\$;" >/dev/null || die S0 "control-plane role provisioning failed"
admin_secret "ALTER ROLE sanad_control_plane PASSWORD '$SEP_CP_PW';" || die S0 "control-plane password"
admin postgres postgres "ALTER ROLE sanad_control_plane NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS LOGIN" >/dev/null || die S0 "control-plane role contract"
admin postgres postgres "DO \$\$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_auth_members m
               JOIN pg_roles g ON g.oid=m.roleid JOIN pg_roles r ON r.oid=m.member
              WHERE (g.rolname='sanad_control_plane' AND r.rolname='sanad')
                 OR (g.rolname='sanad' AND r.rolname='sanad_control_plane')) THEN
    RAISE EXCEPTION 'ORDER11_FORBIDDEN_MEMBERSHIP present';
  END IF;
END \$\$;" >/dev/null || die S0 "forbidden control-plane membership detected (ORDER 11 contract)"
admin_secret "ALTER ROLE sanad_migrator PASSWORD '$SEP_MIG_PW';" || die S0 "migrator password"
admin postgres postgres "ALTER ROLE sanad_migrator NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS" >/dev/null || die S0 "migrator contract"
admin postgres postgres "ALTER ROLE sanad NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS" >/dev/null || die S0 "runtime contract"
# Ephemeral per-run runtime password (hex, never logged) — required on hosts
# using password auth for TCP connections (GitHub runners use scram-sha-256;
# trust-auth local clusters simply ignore it).

admin_secret "ALTER ROLE sanad PASSWORD '$SEP_RUN_PW';" || die S0 "runtime password"
# Supply the runtime password only to runtime psql subprocesses.
# Admin may connect via Unix socket while runtime uses TCP. Require both
# connections to reach the same PostgreSQL postmaster before creating a DB.
admin_instance=$(admin postgres postgres "SELECT pg_postmaster_start_time()::text")
runtime_instance=$(env -u PGOPTIONS -u PGHOSTADDR -u PGSERVICE -u PGSERVICEFILE PGPASSWORD="$SEP_RUN_PW" psql -X -h "$SEP_PGHOST" -p "$SEP_PGPORT" -U sanad -d postgres -At -v ON_ERROR_STOP=1 -c "SELECT pg_postmaster_start_time()::text") || die S0 "runtime TCP identity check failed"
[ -n "$admin_instance" ] && [ "$admin_instance" = "$runtime_instance" ] || die S0 "admin and runtime connections target different PostgreSQL postmasters"
admin_port=$(admin postgres postgres "SHOW port")
[ "$admin_port" = "$SEP_PGPORT" ] || die S0 "admin cluster port $admin_port differs from runtime port $SEP_PGPORT"
admin postgres postgres "CREATE DATABASE $SEP_DB OWNER sanad_migrator" >/dev/null || die S0 "database creation"
admin postgres "$SEP_DB" "ALTER DATABASE $SEP_DB SET sanad.deployment_topology = 'separated'" >/dev/null || die S0 "topology GUC"
m_contract=$(admin postgres postgres "SELECT rolcanlogin||'|'||rolsuper||'|'||rolbypassrls||'|'||rolcreatedb||'|'||rolcreaterole FROM pg_roles WHERE rolname='sanad_migrator'")
r_contract=$(admin postgres postgres "SELECT rolcanlogin||'|'||rolsuper||'|'||rolbypassrls||'|'||rolcreatedb||'|'||rolcreaterole FROM pg_roles WHERE rolname='sanad'")
[ "$m_contract" = "true|false|false|false|false" ] || die S0 "sanad_migrator contract: $m_contract"
[ "$r_contract" = "true|false|false|false|false" ] || die S0 "sanad contract: $r_contract"
gate S0 "roles OK: sanad_migrator=$m_contract sanad=$r_contract; topology=separated; DB owner=sanad_migrator"

# ============================================================================
# S1 — Flyway as sanad_migrator (fresh chain, separated topology)
# ============================================================================
gate S1 "Flyway migrate + validate as sanad_migrator (expect head $EXPECTED_HEAD)"
# Use Flyway's environment credential channel: never place the password in
# CLI arguments (which may be visible in process listings and scanner matches).
: "${SEP_MIG_PW:?SEP_MIG_PW must be supplied from the isolated test secret store}"
# Scope the secret to each Flyway child; never export it in the parent shell.
# Separated topology demands explicit operator key provisioning before enforcement.
command -v openssl >/dev/null 2>&1 || die S1 "openssl missing for operator key"
env FLYWAY_PASSWORD="$SEP_MIG_PW" "$SEP_FLYWAY" -url="jdbc:postgresql://$SEP_PGHOST:$SEP_PGPORT/$SEP_DB" \
  -user=sanad_migrator -locations="$LOCS" -target=20261124.1 migrate > "$ART/S1-stage-migrate.log" 2>&1 \
  || die S1 "staged migration through V20261124_1 failed"
[ "$(admin postgres "$SEP_DB" "SELECT version FROM flyway_schema_history WHERE success=true AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")" = "20261124.1" ] \
  || die S1 "migration stage did not stop at the operator boundary"
SEP_CTX_KEY="$(openssl rand -hex 32)" || die S1 "key generation failed"
[ "${#SEP_CTX_KEY}" = 64 ] || die S1 "invalid key length"
env -u PGOPTIONS SANAD_TENANT_CTX_HMAC_KEY="$SEP_CTX_KEY" PGPASSWORD="$SEP_MIG_PW" \
  psql -X -h "$SEP_PGHOST" -p "$SEP_PGPORT" -U sanad_migrator -d "$SEP_DB" \
  -v ON_ERROR_STOP=1 -f "$SEP_REPO/scripts/ops/tenant-ctx/provision-ctx-key.sql" \
  > "$ART/S1-key-provision.log" 2>&1 || die S1 "operator HMAC key provisioning failed"
env -u PGOPTIONS PGPASSWORD="$SEP_MIG_PW" \
  psql -X -h "$SEP_PGHOST" -p "$SEP_PGPORT" -U sanad_migrator -d "$SEP_DB" \
  -v ON_ERROR_STOP=1 -c "INSERT INTO public.platform_ctx_enforce (flag, enabled_by) VALUES ('ON', 'separation-cert:operator') ON CONFLICT (flag) DO NOTHING" \
  > "$ART/S1-enforce-approval.log" 2>&1 || die S1 "operator enforcement approval failed"
[ "$(admin postgres "$SEP_DB" "SELECT count(*) FROM public.platform_tenant_ctx_keys WHERE status='ACTIVE'")" = 1 ] || die S1 "ACTIVE key precondition failed"
[ "$(admin postgres "$SEP_DB" "SELECT count(*) FROM public.platform_ctx_enforce WHERE flag='ON'")" = 1 ] || die S1 "enforcement flag precondition failed"
# C4: prove the exact old-head ACL baseline, then the forward-only upgrade.
# No ACL changes are made by the test harness itself.
env FLYWAY_PASSWORD="$SEP_MIG_PW" "$SEP_FLYWAY" -url="jdbc:postgresql://$SEP_PGHOST:$SEP_PGPORT/$SEP_DB" \
  -user=sanad_migrator -locations="$LOCS" -target=20261124.3 migrate > "$ART/S1-reference-baseline-migrate.log" 2>&1 \
  || die S1 "reference ACL baseline migration failed"
[ "$(admin postgres "$SEP_DB" "SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")" = "20261124.3" ] \
  || die S1 "reference ACL baseline head mismatch"
baseline_acl=$(admin postgres "$SEP_DB" "SELECT count(*) FROM (VALUES ('public.country_currencies'),('public.platform_countries')) AS t(name) WHERE has_table_privilege('sanad',name,'SELECT') AND has_table_privilege('sanad',name,'INSERT') AND has_table_privilege('sanad',name,'UPDATE') AND has_table_privilege('sanad',name,'DELETE')") || die S1 "reference ACL baseline query failed"
[ "$baseline_acl" = 2 ] || die S1 "reference ACL baseline did not contain both broad grants"
echo "C4_REFERENCE_ACL_UPGRADE_BASELINE=PASS head=20261124.3 tables=2" | tee "$ART/S1-reference-baseline-acl.log"
# C4-ACL-02: retain the previous reference ACL proof and establish the new
# two-table baseline on the exact previous release head.
env FLYWAY_PASSWORD="$SEP_MIG_PW" "$SEP_FLYWAY" -url="jdbc:postgresql://$SEP_PGHOST:$SEP_PGPORT/$SEP_DB" \
  -user=sanad_migrator -locations="$LOCS" -target=20261214.1 migrate > "$ART/S1-catalog02-baseline-migrate.log" 2>&1 \
  || die S1 "C4-ACL-02 baseline migration failed"
[ "$(admin postgres "$SEP_DB" "SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")" = "20261214.1" ] \
  || die S1 "C4-ACL-02 baseline head mismatch"
catalog02_baseline=$(admin postgres "$SEP_DB" "SELECT count(*) FROM (VALUES ('public.protected_system_roles'),('public.usage_metrics')) AS t(name) WHERE has_table_privilege('sanad',name,'SELECT') AND has_table_privilege('sanad',name,'INSERT') AND has_table_privilege('sanad',name,'UPDATE') AND has_table_privilege('sanad',name,'DELETE')") || die S1 "C4-ACL-02 baseline query failed"
[ "$catalog02_baseline" = 2 ] || die S1 "C4-ACL-02 baseline lacks both broad grants"
echo "C4_CATALOG02_UPGRADE_BASELINE=PASS head=20261214.1 tables=2" | tee "$ART/S1-catalog02-baseline-acl.log"
# C4-ACL-03: upgrade a populated previous-head fixture, not just an empty directory.
env FLYWAY_PASSWORD="$SEP_MIG_PW" "$SEP_FLYWAY" -url="jdbc:postgresql://$SEP_PGHOST:$SEP_PGPORT/$SEP_DB" \
  -user=sanad_migrator -locations="$LOCS" -target=20261215.1 migrate > "$ART/S1-owner-baseline-migrate.log" 2>&1 \
  || die S1 "C4-ACL-03 baseline migration failed"
[ "$(admin postgres "$SEP_DB" "SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")" = "20261215.1" ] || die S1 "C4-ACL-03 baseline head mismatch"
[ "$(admin postgres "$SEP_DB" "SELECT has_table_privilege('sanad','public.platform_subscription_owners','SELECT') AND has_table_privilege('sanad','public.platform_subscription_owners','INSERT') AND has_table_privilege('sanad','public.platform_subscription_owners','UPDATE') AND has_table_privilege('sanad','public.platform_subscription_owners','DELETE')")" = t ] || die S1 "C4-ACL-03 old ACL missing"
LEGACY_T=abababab-0000-4000-8000-000000000001
LEGACY_SUB=abababab-0000-4000-8000-000000000002
legacy_pair=$(admin postgres "$SEP_DB" "SELECT p.id||'|'||v.id FROM public.saas_plans p JOIN public.plan_versions v ON v.plan_id=p.id ORDER BY p.id,v.id LIMIT 1") || die S1 "C4-ACL-03 plan lookup"
IFS='|' read -r legacy_plan legacy_ver <<<"$legacy_pair"
[ -n "$legacy_plan" ] && [ -n "$legacy_ver" ] || die S1 "C4-ACL-03 plan missing"
admin postgres "$SEP_DB" "INSERT INTO public.tenants (id,name,subdomain,status,created_at,updated_at) VALUES ('$LEGACY_T','C4 owner upgrade','c4-owner-upgrade','ACTIVE',now(),now())" >/dev/null || die S1 "C4-ACL-03 legacy tenant seed"
expect_pass C4_OWNER_LEGACY_CREATE "$SEP_DB" "INSERT INTO public.tenant_subscriptions (id,tenant_id,plan_id,plan_version_id,status,billing_cycle,seat_quantity,credit_balance_minor,started_at,current_period_start,current_period_end,cancel_at_period_end,created_at,updated_at) VALUES ('$LEGACY_SUB','$LEGACY_T','$legacy_plan','$legacy_ver','TRIALING','MONTHLY',1,0,now(),now(),now()+interval '30 days',false,now(),now())" "$LEGACY_T"
expect_value C4_OWNER_LEGACY_MAP_BEFORE "$SEP_DB" "SELECT tenant_id FROM public.platform_subscription_owners WHERE subscription_id='$LEGACY_SUB'" "$LEGACY_T"
[ "$FAILURES" = 0 ] || die S1 "C4-ACL-03 baseline fixture failed"
echo "C4_OWNER_UPGRADE_BASELINE=PASS head=20261215.1 populated=1"
# B01: reproduce the five historical exposures before applying the new migration.
env FLYWAY_PASSWORD="$SEP_MIG_PW" "$SEP_FLYWAY" -url="jdbc:postgresql://$SEP_PGHOST:$SEP_PGPORT/$SEP_DB" \
  -user=sanad_migrator -locations="$LOCS" -target=20261215.2 migrate > "$ART/S1-b01-baseline-migrate.log" 2>&1 || die S1 "B01 old head"
[ "$(admin postgres "$SEP_DB" "SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")" = "20261215.2" ] || die S1 "B01 old-head mismatch"
$SEP_ADMIN_PSQL -X -v ON_ERROR_STOP=1 -d "$SEP_DB" < "$SEP_REPO/tests/security/g1-c4/b01-index-write-baseline.sql" > "$ART/b01-index-write-baseline.log" 2>&1 || die S1 "B01 baseline reproduction"
grep -Fxq 'B01_BASELINE_EXPOSURE_REPRODUCED_5_OF_5_ROLLED_BACK' "$ART/b01-index-write-baseline.log" || die S1 "B01 baseline marker"
cat "$ART/b01-index-write-baseline.log"
# Real signed-runtime writes on the previous head; preserve rows through B01.
B01_U=b0100000-0000-4000-8000-000000000011
B01_R=b0100000-0000-4000-8000-000000000012
B01_P=b0100000-0000-4000-8000-000000000013
expect_value B01_UPGRADE_USER "$SEP_DB" "WITH ins AS (INSERT INTO public.users (id,tenant_id,email,username,status,created_at,updated_at) VALUES ('$B01_U','$LEGACY_T','b01-upgrade@example.invalid','b01-upgrade','ACTIVE',now(),now()) RETURNING 1) SELECT count(*) FROM ins" "1" "$LEGACY_T"
expect_value B01_UPGRADE_REFRESH "$SEP_DB" "WITH ins AS (INSERT INTO public.refresh_tokens (id,tenant_id,user_id,token_hash,status,expires_at,created_at) VALUES ('$B01_R','$LEGACY_T','$B01_U','b01-upgrade-refresh','ACTIVE',now()+interval '1 day',now()) RETURNING 1) SELECT count(*) FROM ins" "1" "$LEGACY_T"
expect_value B01_UPGRADE_RESET "$SEP_DB" "WITH ins AS (INSERT INTO public.password_reset_tokens (id,tenant_id,user_id,token_hash,expires_at,created_at) VALUES ('$B01_P','$LEGACY_T','$B01_U','b01-upgrade-reset',now()+interval '1 hour',now()) RETURNING 1) SELECT count(*) FROM ins" "1" "$LEGACY_T"
[ "$FAILURES" = 0 ] || die S1 "B01 populated baseline seed"
b01_snapshot() {
  local phase="$1" tbl marker="B01_POPULATED_BIDIRECTIONAL_PARITY=PASS"
  local args=() filter=""
  if [ "$phase" = before ]; then
    args=(-v b01_legacy_baseline=1)
    marker="B01_HISTORICAL_BASELINE=RED_REPRODUCED"
  fi
  # The runner opens repository SQL before sudo changes identity to postgres.
  $SEP_ADMIN_PSQL -X -v ON_ERROR_STOP=1 "${args[@]}" -d "$SEP_DB" < "$SEP_REPO/tests/security/g1-c4/b01-index-parity.sql" > "$ART/b01-$phase-parity.log" 2>&1 || { cat "$ART/b01-$phase-parity.log" >&2; return 1; }
  grep -Fxq "$marker" "$ART/b01-$phase-parity.log" || return 1
  cat "$ART/b01-$phase-parity.log"
  for tbl in users refresh_tokens password_reset_tokens auth_token_tenant_index login_tenant_index; do
    filter=""
    # Only the independently proven missing historical mapping may be added.
    # Compare every original row including id/timestamps; strict parity above
    # still covers the repaired mapping and every other row.
    if [ "$tbl" = login_tenant_index ] && { [ "$phase" = before ] || [ "$phase" = after ]; }; then
      filter="WHERE NOT EXISTS (SELECT 1 FROM public.users u WHERE u.id='00000000-0000-0000-0000-000000000010' AND t.kind='email' AND t.identifier=u.email AND t.tenant_id=u.tenant_id)"
    fi
    admin postgres "$SEP_DB" "SELECT to_jsonb(t)::text FROM public.$tbl t $filter ORDER BY to_jsonb(t)::text COLLATE \"C\"" | sha256sum | awk '{print $1}' > "$ART/b01-$phase-$tbl.sha256" || return 1
  done
}
b01_snapshot before || die S1 "B01 baseline parity or snapshot"

# Apply B01 first, then seed a populated isolated B02A catalog before its ACL-only migration.
env FLYWAY_PASSWORD="$SEP_MIG_PW" "$SEP_FLYWAY" -url="jdbc:postgresql://$SEP_PGHOST:$SEP_PGPORT/$SEP_DB" \
  -user=sanad_migrator -locations="$LOCS" -target=20261217.1 migrate > "$ART/S1-b01-migrate.log" 2>&1 \
  || die S1 "B01 migration failed (see S1-b01-migrate.log)"
admin postgres "$SEP_DB" "BEGIN; SET LOCAL ROLE sanad_migrator;
INSERT INTO public.products (id,code,name,product_type,status,created_at,updated_at)
VALUES ('b0200000-0000-4000-8000-000000000001','B02A_ISOLATED_REFERENCE','B02A inert fixture','ADD_ON','INACTIVE',now(),now());
INSERT INTO public.product_entitlements (id,product_id,module_id,module_enabled,capability_code,limit_value,created_at,updated_at)
SELECT 'b0200000-0000-4000-8000-000000000002','b0200000-0000-4000-8000-000000000001',id,false,'CRM.MAX_CONTACTS',1,now(),now() FROM public.modules WHERE code='CRM'; COMMIT;" > "$ART/b02a-owner-fixture.log" || die S1 "B02A fixture failed"
b02a_snapshot() {
  local phase="$1" tbl
  for tbl in application_iam_contracts applications module_capabilities modules plan_module_entitlements plan_versions prices product_entitlements products saas_plan_entitlements saas_plans; do
    admin postgres "$SEP_DB" "SELECT to_jsonb(t)::text FROM public.$tbl t ORDER BY to_jsonb(t)::text COLLATE \"C\"" | sha256sum > "$ART/b02a-$phase-$tbl.sha256" || return 1
    admin postgres "$SEP_DB" "SELECT count(*) FROM public.$tbl" > "$ART/b02a-$phase-$tbl.count" || return 1
  done
}
b02a_snapshot before || die S1 "B02A baseline snapshot"
for tbl in application_iam_contracts module_capabilities modules product_entitlements; do
  [ "$(cat "$ART/b02a-before-$tbl.count")" -gt 0 ] || die S1 "B02A empty fixture: $tbl"
done

env FLYWAY_PASSWORD="$SEP_MIG_PW" "$SEP_FLYWAY" -url="jdbc:postgresql://$SEP_PGHOST:$SEP_PGPORT/$SEP_DB" \
  -user=sanad_migrator -locations="$LOCS" migrate > "$ART/S1-migrate.log" 2>&1 \
  || die S1 "post-operator migration failed (see S1-migrate.log)"
env FLYWAY_PASSWORD="$SEP_MIG_PW" "$SEP_FLYWAY" -url="jdbc:postgresql://$SEP_PGHOST:$SEP_PGPORT/$SEP_DB" \
  -user=sanad_migrator \
  -locations="$LOCS" validate > "$ART/S1-validate.log" 2>&1 || die S1 "validate failed"
head_now=$(admin postgres "$SEP_DB" "SELECT version FROM flyway_schema_history WHERE success=true AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")
[ "$head_now" = "$EXPECTED_HEAD" ] || die S1 "head=$head_now expected=$EXPECTED_HEAD"
gate S1 "PASS: full chain applied as sanad_migrator, head=$head_now, validate OK"
record FLYWAY_AS_MIGRATOR PASS PASS "head=$head_now"
b02a_snapshot after || die S1 "B02A upgraded snapshot"
for tbl in application_iam_contracts applications module_capabilities modules plan_module_entitlements plan_versions prices product_entitlements products saas_plan_entitlements saas_plans; do
  for suffix in sha256 count; do
    cmp "$ART/b02a-before-$tbl.$suffix" "$ART/b02a-after-$tbl.$suffix" || die S1 "B02A migration changed populated $tbl ($suffix)"
  done
done
echo "B02A_POPULATED_UPGRADE=PASS head=$head_now" | tee "$ART/b02a-upgrade-result.log"

b01_snapshot after || die S1 "B01 upgraded parity or snapshot"
for b01_tbl in users refresh_tokens password_reset_tokens auth_token_tenant_index login_tenant_index; do
  cmp "$ART/b01-before-$b01_tbl.sha256" "$ART/b01-after-$b01_tbl.sha256" || die S1 "B01 upgrade changed populated $b01_tbl"
done
expect_value B01_HISTORICAL_OWNER_LOOKUP "$SEP_DB" "SELECT count(*) FROM public.login_tenant_index WHERE kind='email' AND tenant_id='00000000-0000-0000-0000-000000000001'" "1"
[ "$FAILURES" = 0 ] || die S1 "B01 historical owner lookup not restored"
echo "B01_POPULATED_UPGRADE=PASS head=$head_now" | tee "$ART/b01-upgrade-result.log"
expect_value B01_UPGRADE_REFRESH_LOOKUP "$SEP_DB" "SELECT count(*) FROM public.auth_token_tenant_index WHERE kind='refresh' AND token_hash='b01-upgrade-refresh' AND user_id='$B01_U' AND tenant_id='$LEGACY_T'" "1"
expect_value B01_UPGRADE_RESET_LOOKUP "$SEP_DB" "SELECT count(*) FROM public.auth_token_tenant_index WHERE kind='password_reset' AND token_hash='b01-upgrade-reset' AND user_id='$B01_U' AND tenant_id='$LEGACY_T'" "1"
expect_value B01_UPGRADE_REFRESH_CLEANUP "$SEP_DB" "WITH gone AS (DELETE FROM public.refresh_tokens WHERE id='$B01_R' RETURNING 1) SELECT count(*) FROM gone" "1" "$LEGACY_T"
expect_value B01_UPGRADE_RESET_CLEANUP "$SEP_DB" "WITH gone AS (DELETE FROM public.password_reset_tokens WHERE id='$B01_P' RETURNING 1) SELECT count(*) FROM gone" "1" "$LEGACY_T"
expect_value B01_UPGRADE_USER_CLEANUP "$SEP_DB" "WITH gone AS (DELETE FROM public.users WHERE id='$B01_U' RETURNING 1) SELECT count(*) FROM gone" "1" "$LEGACY_T"
# Verify both derived indexes after explicit source-row cleanup.
expect_value B01_UPGRADE_CLEANUP_INDEX "$SEP_DB" "SELECT (SELECT count(*) FROM public.auth_token_tenant_index WHERE user_id='$B01_U')+(SELECT count(*) FROM public.login_tenant_index WHERE tenant_id='$LEGACY_T')" "0"
[ "$FAILURES" = 0 ] || die S1 "B01 upgraded fixture lifecycle failed"
expect_value C4_OWNER_LEGACY_MAP_AFTER "$SEP_DB" "SELECT tenant_id FROM public.platform_subscription_owners WHERE subscription_id='$LEGACY_SUB'" "$LEGACY_T"
expect_value C4_OWNER_LEGACY_SOURCE_AFTER "$SEP_DB" "SELECT count(*) FROM public.tenant_subscriptions WHERE id='$LEGACY_SUB' AND tenant_id='$LEGACY_T'" "1" "$LEGACY_T"
admin postgres "$SEP_DB" "DELETE FROM public.tenant_subscriptions WHERE id='$LEGACY_SUB'; DELETE FROM public.tenants WHERE id='$LEGACY_T'" >/dev/null || die S1 "C4-ACL-03 legacy cleanup failed"
expect_value C4_OWNER_LEGACY_DELETE_MAP "$SEP_DB" "SELECT count(*) FROM public.platform_subscription_owners WHERE subscription_id='$LEGACY_SUB'" "0"
[ "$FAILURES" = 0 ] || die S1 "C4-ACL-03 populated upgrade failed"
echo "C4_OWNER_POPULATED_UPGRADE=PASS"


# ============================================================================
# S2 — runtime positive matrix (ordinary DML as sanad) + control-plane ACL
#      (V20261118_1/V20261118_2, ORDER 11): plain runtime DENIED the tenants
#      and access_capabilities lifecycle DML AND denied SET ROLE to the
#      control-plane identity (no membership); the DEDICATED control-plane
#      connection performs the exact lifecycle with read-backs; effective
#      ACL matrices and connection identities asserted per table.
# ============================================================================
gate S2 "runtime DML on the general set + control-plane ACL (as sanad + dedicated connection)"
T1=11111111-1111-1111-1111-111111111111
C1=c0c0c0c0-c0c0-c0c0-c0c0-c0c0c0c0c0c0
expect_pass S2_SELECT "$SEP_DB" "SELECT count(*) FROM public.saas_plans"
# V20261118_1: the plain runtime role must be DENIED tenant lifecycle DML.
expect_deny S2_TENANTS_INSERT_DENIED "$SEP_DB" "INSERT INTO public.tenants (id,name,subdomain,status,created_at,updated_at) VALUES ('$T1','Sep Cert Tenant','sepcert','ACTIVE',now(),now())"
expect_deny S2_TENANTS_UPDATE_DENIED "$SEP_DB" "UPDATE public.tenants SET name='Nope' WHERE id='$T1'"
expect_deny S2_TENANTS_DELETE_DENIED "$SEP_DB" "DELETE FROM public.tenants WHERE id='$T1'"
# V20261118_2: the plain runtime role must be DENIED capability-registry DML.
expect_deny S2_CAPS_INSERT_DENIED "$SEP_DB" "INSERT INTO public.access_capabilities (id,code,name,created_at,updated_at) VALUES ('$C1','SEP.CERT.PROBE','Sep Cert probe',now(),now())"
expect_deny S2_CAPS_UPDATE_DENIED "$SEP_DB" "UPDATE public.access_capabilities SET status='INACTIVE' WHERE code='SEP.CERT.PROBE'"
expect_deny S2_CAPS_DELETE_DENIED "$SEP_DB" "DELETE FROM public.access_capabilities WHERE code='SEP.CERT.PROBE'"
# S9-style effective ACL matrices (SELECT|INSERT|UPDATE|DELETE|TRUNCATE):
# runtime keeps SELECT only; TRUNCATE is revoked with the lifecycle DML.
expect_value S2_ACL_TENANTS "$SEP_DB" "SELECT has_table_privilege('sanad','public.tenants','SELECT')::text||'|'||has_table_privilege('sanad','public.tenants','INSERT')::text||'|'||has_table_privilege('sanad','public.tenants','UPDATE')::text||'|'||has_table_privilege('sanad','public.tenants','DELETE')::text||'|'||has_table_privilege('sanad','public.tenants','TRUNCATE')::text" "true|false|false|false|false"
expect_value S2_ACL_CAPS "$SEP_DB" "SELECT has_table_privilege('sanad','public.access_capabilities','SELECT')::text||'|'||has_table_privilege('sanad','public.access_capabilities','INSERT')::text||'|'||has_table_privilege('sanad','public.access_capabilities','UPDATE')::text||'|'||has_table_privilege('sanad','public.access_capabilities','DELETE')::text||'|'||has_table_privilege('sanad','public.access_capabilities','TRUNCATE')::text" "true|false|false|false|false"
expect_value S2_CP_ACL_TENANTS "$SEP_DB" "SELECT has_table_privilege('sanad_control_plane','public.tenants','INSERT')::text||'|'||has_table_privilege('sanad_control_plane','public.tenants','UPDATE')::text||'|'||has_table_privilege('sanad_control_plane','public.tenants','DELETE')::text" "true|true|true"
expect_value S2_CP_ACL_CAPS "$SEP_DB" "SELECT has_table_privilege('sanad_control_plane','public.access_capabilities','INSERT')::text||'|'||has_table_privilege('sanad_control_plane','public.access_capabilities','UPDATE')::text||'|'||has_table_privilege('sanad_control_plane','public.access_capabilities','DELETE')::text" "true|true|true"
# ORDER 11: the runtime is DENIED SET ROLE to the control-plane identity —
# no membership exists, so the escalation path is structurally absent.
expect_deny S2_SETROLE_CP_DENIED "$SEP_DB" "SET ROLE sanad_control_plane"
# ORDER 11: connection identity isolation. The dedicated control-plane
# connection authenticates as sanad_control_plane (both current_user and
# session_user); the runtime connection never carries that identity (there
# is no SET ROLE anywhere in the approved path — pool leakage is
# structurally impossible and this asserts it live).
expect_cp_value S2CP_CONNECTION_IDENTITY "$SEP_DB" "SELECT current_user||'|'||session_user" "sanad_control_plane|sanad_control_plane"
expect_value S2CP_RUNTIME_IDENTITY_UNCHANGED "$SEP_DB" "SELECT current_user||'|'||session_user" "sanad|sanad"
# ORDER 11 compensating control: the DEDICATED control-plane connection
# performs the EXACT tenant lifecycle (INSERT -> read-back -> UPDATE ->
# DELETE). Read-backs run on the RUNTIME connection: the runtime keeps
# SELECT, so the rows are provably in storage, not hidden by policy.
expect_cp_value S2CP_TENANTS_INSERT "$SEP_DB" "WITH ins AS (INSERT INTO public.tenants (id,name,subdomain,status,created_at,updated_at) VALUES ('$T1','Sep Cert Tenant','sepcert','ACTIVE',now(),now()) RETURNING id) SELECT count(*) FROM ins" "1"
expect_value S2CP_TENANTS_READBACK "$SEP_DB" "SELECT count(*) FROM public.tenants WHERE id='$T1' AND name='Sep Cert Tenant' AND status='ACTIVE'" "1"
expect_cp_value S2CP_TENANTS_UPDATE "$SEP_DB" "WITH changed AS (UPDATE public.tenants SET name='Sep Cert Tenant 2' WHERE id='$T1' RETURNING 1) SELECT count(*) FROM changed" "1"
expect_cp_value S2CP_TENANTS_DELETE "$SEP_DB" "WITH deleted AS (DELETE FROM public.tenants WHERE id='$T1' RETURNING 1) SELECT count(*) FROM deleted" "1"
# ORDER 11 compensating control on the capability registry: full lifecycle
# via the dedicated connection + runtime read-backs.
expect_cp_value S2CP_CAPS_INSERT "$SEP_DB" "WITH ins AS (INSERT INTO public.access_capabilities (id,code,name,created_at,updated_at) VALUES ('$C1','SEP.CERT.PROBE','Sep Cert probe',now(),now()) RETURNING code) SELECT count(*)||'|'||max(code) FROM ins" "1|SEP.CERT.PROBE"
expect_value S2CP_CAPS_READBACK "$SEP_DB" "SELECT count(*) FROM public.access_capabilities WHERE id='$C1' AND code='SEP.CERT.PROBE'" "1"
expect_cp_value S2CP_CAPS_UPDATE "$SEP_DB" "WITH changed AS (UPDATE public.access_capabilities SET status='INACTIVE' WHERE id='$C1' RETURNING status) SELECT count(*)||'|'||max(status) FROM changed" "1|INACTIVE"
expect_cp_value S2CP_CAPS_DELETE "$SEP_DB" "WITH deleted AS (DELETE FROM public.access_capabilities WHERE id='$C1' RETURNING 1) SELECT count(*) FROM deleted" "1"
expect_value S2CP_ROLE_RESTORED "$SEP_DB" "SELECT current_user" "sanad"
# Confirm the row is absent in storage, not merely hidden by runtime policies.
s2_remaining=$(admin postgres "$SEP_DB" "SELECT count(*) FROM public.tenants WHERE id='$T1'") || die S2 "admin tenant deletion inventory failed"
if [ "$s2_remaining" = "0" ]; then
  record S2_ADMIN_TENANT_DELETION "0" "$s2_remaining" "admin-confirmed tenant removal"
else
  record S2_ADMIN_TENANT_DELETION "0" "$s2_remaining" "tenant deletion integrity mismatch"
  fail
fi
s2_caps_remaining=$(admin postgres "$SEP_DB" "SELECT count(*) FROM public.access_capabilities WHERE id='$C1'") || die S2 "admin capability deletion inventory failed"
if [ "$s2_caps_remaining" = "0" ]; then
  record S2_ADMIN_CAPS_DELETION "0" "$s2_caps_remaining" "admin-confirmed capability probe removal"
else
  record S2_ADMIN_CAPS_DELETION "0" "$s2_caps_remaining" "capability deletion integrity mismatch"
  fail
fi
[ $FAILURES -eq 0 ] || die S2 "positive DML / control-plane ACL matrix failed"
gate S2 "PASS: ordinary DML as restricted runtime; tenants + access_capabilities lifecycle DENIED for plain runtime (42501); runtime SET ROLE sanad_control_plane DENIED (42501, no membership); dedicated-connection lifecycle + identity isolation proven exactly; ACL matrices exact"

# ============================================================================
# S3 — runtime negative matrix (DDL / ledger / role escalation)
# ============================================================================
gate S3 "runtime DDL + ledger tamper + escalation must be DENIED (42501)"
expect_deny S3_ALTER   "$SEP_DB" "ALTER TABLE public.tenants ADD COLUMN sep_probe int"
expect_deny S3_DROP    "$SEP_DB" "DROP TABLE public.saas_plans"
expect_deny S3_TRUNCATE "$SEP_DB" "TRUNCATE TABLE public.subscription_commands"
expect_deny S3_HIST_SEL "$SEP_DB" "SELECT count(*) FROM public.flyway_schema_history"
expect_deny S3_HIST_UPD "$SEP_DB" "UPDATE public.flyway_schema_history SET description='tampered' WHERE installed_rank=1"
expect_deny S3_HIST_DEL "$SEP_DB" "DELETE FROM public.flyway_schema_history WHERE installed_rank=1"
expect_deny S3_HIST_INS "$SEP_DB" "INSERT INTO public.flyway_schema_history (installed_rank,version,description,type,script,checksum,installed_by,execution_time,success) VALUES (9999,'9.9.9','x','SQL','x.sql',0,'sanad',0,true)"
expect_deny S3_SETROLE "$SEP_DB" "SET ROLE sanad_migrator"
expect_deny S3_BYPASS  "$SEP_DB" "ALTER ROLE sanad BYPASSRLS"
expect_deny S3_CREATE_TBL "$SEP_DB" "CREATE TABLE public.sep_probe(id int)"
[ $FAILURES -eq 0 ] || die S3 "negative matrix failed"
gate S3 "PASS: ALTER/DROP/TRUNCATE/ledger/SET ROLE/BYPASSRLS/CREATE all DENIED for runtime"

# ============================================================================
# S4 — tenant isolation A/B + missing/invalid GUC (fail closed)
# ============================================================================
gate S4 "tenant isolation + fail-closed GUC as sanad"
TA=22222222-2222-2222-2222-222222222222
TB=33333333-3333-3333-3333-333333333333
UA=44444444-4444-4444-4444-444444444444
UB=55555555-5555-5555-5555-555555555555
admin postgres "$SEP_DB" "INSERT INTO public.tenants (id,name,subdomain,status,created_at,updated_at) VALUES ('$TA','Tenant A','sepa','ACTIVE',now(),now()), ('$TB','Tenant B','sepb','ACTIVE',now(),now())" >/dev/null || die S4 "tenant seeding"
admin postgres "$SEP_DB" "INSERT INTO public.users (id,tenant_id,email,status,created_at,updated_at) VALUES ('$UA','$TA','a@sepcert.test','ACTIVE',now(),now())" >/dev/null || die S4 "user A seeding"
admin postgres "$SEP_DB" "INSERT INTO public.users (id,tenant_id,email,status,created_at,updated_at) VALUES ('$UB','$TB','b@sepcert.test','ACTIVE',now(),now())" >/dev/null || die S4 "user B seeding"
expect_value S4_A_SEES_A "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UA'" "1" "$TA"
expect_value S4_A_CANNOT_SEE_B "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UB'" "0" "$TA"
expect_value S4_B_SEES_B "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UB'" "1" "$TB"
expect_value S4_B_CANNOT_SEE_A "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UA'" "0" "$TB"
expect_value S4_A_SEES_TOTAL "$SEP_DB" "SELECT count(*) FROM public.users" "1" "$TA"
expect_value S4_B_SEES_TOTAL "$SEP_DB" "SELECT count(*) FROM public.users" "1" "$TB"
expect_value S4_CROSS_UPDATE "$SEP_DB" "WITH upd AS (UPDATE public.users SET display_name='x' WHERE id='$UB' RETURNING 1) SELECT count(*) FROM upd" "0" "$TA"
# A/B isolation must also reject destructive cross-tenant operations.
expect_value S4_CROSS_DELETE "$SEP_DB" "WITH deleted AS (DELETE FROM public.users WHERE id='$UB' RETURNING 1) SELECT count(*) FROM deleted" "0" "$TA"
# Verify both directions, and verify the protected rows still exist afterward.
expect_value S4_REVERSE_CROSS_UPDATE "$SEP_DB" "WITH upd AS (UPDATE public.users SET display_name='x' WHERE id='$UA' RETURNING 1) SELECT count(*) FROM upd" "0" "$TB"
expect_value S4_REVERSE_CROSS_DELETE "$SEP_DB" "WITH deleted AS (DELETE FROM public.users WHERE id='$UA' RETURNING 1) SELECT count(*) FROM deleted" "0" "$TB"
expect_value S4_A_ROW_PRESERVED "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UA'" "1" "$TA"
# RLS WITH CHECK must reject changing an owned row into another tenant.
# A visible row cannot be reassigned across tenant boundaries by UPDATE.
expect_deny S4_A_TENANT_REASSIGN "$SEP_DB" "UPDATE public.users SET tenant_id='$TB' WHERE id='$UA'" "$TA"
expect_deny S4_B_TENANT_REASSIGN "$SEP_DB" "UPDATE public.users SET tenant_id='$TA' WHERE id='$UB'" "$TB"
expect_value S4_B_ROW_PRESERVED "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UB'" "1" "$TB"
expect_value S4_A_ROW_PRESERVED_AFTER_REASSIGN "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UA' AND tenant_id='$TA'" "1" "$TA"
expect_value S4_B_ROW_PRESERVED_AFTER_REASSIGN "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UB' AND tenant_id='$TB'" "1" "$TB"
expect_deny S4_CROSS_INSERT "$SEP_DB" "INSERT INTO public.users (id,tenant_id,email,status,created_at,updated_at) VALUES ('66666666-6666-6666-6666-666666666666','$TB','c@sepcert.test','ACTIVE',now(),now())" "$TA"
# Cross-tenant INSERT must fail in both directions, and must leave no row.
expect_deny S4_REVERSE_CROSS_INSERT "$SEP_DB" "INSERT INTO public.users (id,tenant_id,email,status,created_at,updated_at) VALUES ('bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb','$TA','reverse@sepcert.test','ACTIVE',now(),now())" "$TB"
expect_value S4_CROSS_INSERT_ABSENT "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='66666666-6666-6666-6666-666666666666'" "0" "$TB"
expect_value S4_REVERSE_CROSS_INSERT_ABSENT "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb'" "0" "$TA"
expect_value S4_NO_GUC "$SEP_DB" "SELECT count(*) FROM public.users" "0"
expect_value S4_EMPTY_GUC "$SEP_DB" "SELECT count(*) FROM public.users" "0" "__EMPTY_GUC__"
# Fail-closed isolation must cover writes, not only empty SELECT results.
# Use a CTE so the result reports affected-row counts without relying on psql tags.
expect_value S4_NO_GUC_UPDATE "$SEP_DB" "WITH changed AS (UPDATE public.users SET display_name='no-guc' WHERE id='$UA' RETURNING 1) SELECT count(*) FROM changed" "0"
expect_value S4_NO_GUC_DELETE "$SEP_DB" "WITH deleted AS (DELETE FROM public.users WHERE id='$UA' RETURNING 1) SELECT count(*) FROM deleted" "0"
expect_value S4_EMPTY_GUC_UPDATE "$SEP_DB" "WITH changed AS (UPDATE public.users SET display_name='empty-guc' WHERE id='$UB' RETURNING 1) SELECT count(*) FROM changed" "0" "__EMPTY_GUC__"
expect_value S4_EMPTY_GUC_DELETE "$SEP_DB" "WITH deleted AS (DELETE FROM public.users WHERE id='$UB' RETURNING 1) SELECT count(*) FROM deleted" "0" "__EMPTY_GUC__"
expect_value S4_A_PRESERVED_AFTER_NO_GUC "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UA'" "1" "$TA"
expect_value S4_B_PRESERVED_AFTER_NO_GUC "$SEP_DB" "SELECT count(*) FROM public.users WHERE id='$UB'" "1" "$TB"
# Independently inspect the physical rows as admin: runtime RLS visibility
# alone cannot prove that no hidden cross-tenant row was inserted or reassigned.
s4_integrity=$(admin postgres "$SEP_DB" "SELECT
  (SELECT count(*) FROM public.users WHERE id='$UA' AND tenant_id='$TA')||'|'||
  (SELECT count(*) FROM public.users WHERE id='$UB' AND tenant_id='$TB')||'|'||
  (SELECT count(*) FROM public.users WHERE id IN ('66666666-6666-6666-6666-666666666666','bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb'))") || die S4 "admin integrity inventory failed"
[ "$s4_integrity" = "1|1|0" ] || die S4 "admin row-integrity mismatch: $s4_integrity (expected 1|1|0)"
record S4_ADMIN_ROW_INTEGRITY "1|1|0" "$s4_integrity" "admin-confirmed ownership and no injected rows"
# C4-ACL-02: metric catalog is read-only, but the real runtime retains
# usage ingestion/rollup DML in the signed A/B tenant transactions.
# This is a SQL compatibility probe, not a replacement for Java service tests.
expect_value C4_USAGE_EVENT_A "$SEP_DB" "WITH ins AS (INSERT INTO public.usage_events (id,tenant_id,organization_id,metric_code,quantity,source,idempotency_key,occurred_at,created_at) VALUES (gen_random_uuid(),'$TA',NULL,'ai_tokens',7,'c4-acl02-cert','c4-acl02-a','2026-12-01T00:00:00Z',now()) RETURNING 1) SELECT count(*) FROM ins" "1" "$TA"
expect_value C4_USAGE_EVENT_B "$SEP_DB" "WITH ins AS (INSERT INTO public.usage_events (id,tenant_id,organization_id,metric_code,quantity,source,idempotency_key,occurred_at,created_at) VALUES (gen_random_uuid(),'$TB',NULL,'ai_tokens',11,'c4-acl02-cert','c4-acl02-b','2026-12-01T00:00:00Z',now()) RETURNING 1) SELECT count(*) FROM ins" "1" "$TB"
expect_value C4_USAGE_ROLLUP_A "$SEP_DB" "WITH ins AS (INSERT INTO public.usage_aggregates (id,tenant_id,metric_code,period_type,period_start,total,updated_at) VALUES (gen_random_uuid(),'$TA','ai_tokens','MONTHLY','2026-12-01T00:00:00Z',7,now()) ON CONFLICT (tenant_id,metric_code,period_type,period_start) DO UPDATE SET total=usage_aggregates.total+EXCLUDED.total,updated_at=now() RETURNING total) SELECT total FROM ins" "7" "$TA"
expect_value C4_USAGE_ROLLUP_B "$SEP_DB" "WITH ins AS (INSERT INTO public.usage_aggregates (id,tenant_id,metric_code,period_type,period_start,total,updated_at) VALUES (gen_random_uuid(),'$TB','ai_tokens','MONTHLY','2026-12-01T00:00:00Z',11,now()) ON CONFLICT (tenant_id,metric_code,period_type,period_start) DO UPDATE SET total=usage_aggregates.total+EXCLUDED.total,updated_at=now() RETURNING total) SELECT total FROM ins" "11" "$TB"
expect_value C4_USAGE_EVENT_A_SECOND "$SEP_DB" "WITH ins AS (INSERT INTO public.usage_events (id,tenant_id,organization_id,metric_code,quantity,source,idempotency_key,occurred_at,created_at) VALUES (gen_random_uuid(),'$TA',NULL,'ai_tokens',3,'c4-acl02-cert','c4-acl02-a-second','2026-12-01T00:00:00Z',now()) RETURNING 1) SELECT count(*) FROM ins" "1" "$TA"
expect_value C4_USAGE_ROLLUP_UPDATE_A "$SEP_DB" "WITH ins AS (INSERT INTO public.usage_aggregates (id,tenant_id,metric_code,period_type,period_start,total,updated_at) VALUES (gen_random_uuid(),'$TA','ai_tokens','MONTHLY','2026-12-01T00:00:00Z',3,now()) ON CONFLICT (tenant_id,metric_code,period_type,period_start) DO UPDATE SET total=usage_aggregates.total+EXCLUDED.total,updated_at=now() RETURNING total) SELECT total FROM ins" "10" "$TA"
expect_value C4_USAGE_A_READ "$SEP_DB" "SELECT total FROM public.usage_aggregates WHERE tenant_id='$TA' AND metric_code='ai_tokens' AND period_type='MONTHLY' AND period_start='2026-12-01T00:00:00Z'" "10" "$TA"
expect_value C4_USAGE_B_READ "$SEP_DB" "SELECT total FROM public.usage_aggregates WHERE tenant_id='$TB' AND metric_code='ai_tokens' AND period_type='MONTHLY' AND period_start='2026-12-01T00:00:00Z'" "11" "$TB"
expect_value C4_USAGE_A_EVENT_TOTAL "$SEP_DB" "SELECT coalesce(sum(quantity),0) FROM public.usage_events WHERE tenant_id='$TA' AND source='c4-acl02-cert'" "10" "$TA"
expect_value C4_USAGE_B_EVENT_TOTAL "$SEP_DB" "SELECT coalesce(sum(quantity),0) FROM public.usage_events WHERE tenant_id='$TB' AND source='c4-acl02-cert'" "11" "$TB"
expect_value C4_USAGE_A_CROSS_READ "$SEP_DB" "SELECT (SELECT count(*) FROM public.usage_events WHERE tenant_id='$TB' AND source='c4-acl02-cert')+(SELECT count(*) FROM public.usage_aggregates WHERE tenant_id='$TB' AND metric_code='ai_tokens' AND period_start='2026-12-01T00:00:00Z')" "0" "$TA"
expect_value C4_USAGE_B_CROSS_READ "$SEP_DB" "SELECT (SELECT count(*) FROM public.usage_events WHERE tenant_id='$TA' AND source='c4-acl02-cert')+(SELECT count(*) FROM public.usage_aggregates WHERE tenant_id='$TA' AND metric_code='ai_tokens' AND period_start='2026-12-01T00:00:00Z')" "0" "$TB"
expect_value C4_USAGE_UNSIGNED_READ "$SEP_DB" "SELECT (SELECT count(*) FROM public.usage_events WHERE source='c4-acl02-cert')+(SELECT count(*) FROM public.usage_aggregates WHERE tenant_id IN ('$TA','$TB') AND metric_code='ai_tokens' AND period_start='2026-12-01T00:00:00Z')" "0"
[ $FAILURES -eq 0 ] || die S4 "C4-ACL-02 usage SQL compatibility failed"
# Remove only the deterministic disposable probe rows; confirm physical cleanup.
admin postgres "$SEP_DB" "DELETE FROM public.usage_events WHERE tenant_id IN ('$TA','$TB') AND source='c4-acl02-cert' AND idempotency_key IN ('c4-acl02-a','c4-acl02-b','c4-acl02-a-second'); DELETE FROM public.usage_aggregates WHERE tenant_id IN ('$TA','$TB') AND metric_code='ai_tokens' AND period_type='MONTHLY' AND period_start='2026-12-01T00:00:00Z'" >/dev/null || die S4 "C4 usage fixture cleanup failed"
usage_remaining=$(admin postgres "$SEP_DB" "SELECT (SELECT count(*) FROM public.usage_events WHERE source='c4-acl02-cert')+(SELECT count(*) FROM public.usage_aggregates WHERE tenant_id IN ('$TA','$TB') AND metric_code='ai_tokens' AND period_start='2026-12-01T00:00:00Z')") || die S4 "C4 usage cleanup query failed"
[ "$usage_remaining" = 0 ] || die S4 "C4 usage fixture cleanup incomplete"
echo "C4_CATALOG02_USAGE_SQL=PASS_13_OF_13 (isolated signed A/B transactions)"
[ $FAILURES -eq 0 ] || die S4 "tenant isolation matrix failed"
gate S4 "PASS: Tenant A sees 1 (own) / 0 cross-tenant; cross-tenant INSERT 42501; no-GUC and empty-GUC fail-closed (0 rows)"

# ============================================================================
# S5 — auth plane: user + refresh tokens + trigger + password reset + pre-auth
# ============================================================================
gate S5 "auth plane as sanad (user creation, refresh token lifecycle, pre-auth index)"
UC=77777777-7777-7777-7777-777777777777
RT=88888888-8888-8888-8888-888888888888
PRT=99999999-9999-9999-9999-999999999999
expect_pass S5_USER_CREATE "$SEP_DB" "INSERT INTO public.users (id,tenant_id,email,status,created_at,updated_at) VALUES ('$UC','$TA','u2@sepcert.test','ACTIVE',now(),now())" "$TA"
expect_pass S5_REFRESH_INS "$SEP_DB" "INSERT INTO public.refresh_tokens (id,tenant_id,user_id,token_hash,status,expires_at,created_at) VALUES ('$RT','$TA','$UC','sepcert-hash-1','ACTIVE',now()+interval '1 day',now())" "$TA"
expect_value S5_TRIGGER_INDEX "$SEP_DB" "SELECT count(*) FROM public.auth_token_tenant_index WHERE token_hash='sepcert-hash-1' AND tenant_id='$TA'" "1"
expect_value S5_REFRESH_UPD "$SEP_DB" "WITH changed AS (UPDATE public.refresh_tokens SET status='REVOKED' WHERE id='$RT' RETURNING 1) SELECT count(*) FROM changed" "1" "$TA"
expect_value S5_REFRESH_DEL "$SEP_DB" "WITH deleted AS (DELETE FROM public.refresh_tokens WHERE id='$RT' RETURNING 1) SELECT count(*) FROM deleted" "1" "$TA"
expect_pass S5_RESET_INS "$SEP_DB" "INSERT INTO public.password_reset_tokens (id,tenant_id,user_id,token_hash,expires_at,created_at) VALUES ('$PRT','$TA','$UC','sepcert-hash-2',now()+interval '1 hour',now())" "$TA"
expect_value S5_RESET_DEL "$SEP_DB" "WITH deleted AS (DELETE FROM public.password_reset_tokens WHERE id='$PRT' RETURNING 1) SELECT count(*) FROM deleted" "1" "$TA"
# Independently verify token deletion at the storage layer. A tenant-scoped
# SELECT returning zero could otherwise be a false positive caused by RLS.
s5_deleted_tokens=$(admin postgres "$SEP_DB" "SELECT
  (SELECT count(*) FROM public.refresh_tokens WHERE id='$RT')||'|'||
  (SELECT count(*) FROM public.password_reset_tokens WHERE id='$PRT')") || die S5 "admin token deletion inventory failed"
if [ "$s5_deleted_tokens" = "0|0" ]; then
  record S5_ADMIN_TOKEN_DELETION "0|0" "$s5_deleted_tokens" "admin-confirmed refresh/reset tokens removed"
else
  record S5_ADMIN_TOKEN_DELETION "0|0" "$s5_deleted_tokens" "token deletion integrity mismatch"
  fail
fi
expect_pass S5_PREAUTH_RESOLVE "$SEP_DB" "SELECT count(*) FROM public.g1_resolve_login_tenants('a@sepcert.test','')"
expect_pass S5_PREAUTH_INDEX "$SEP_DB" "SELECT count(*) FROM public.login_tenant_index"
# B01 GREEN: actual runtime connection; SQLSTATE 42501, no fixture mutations.
expect_deny B01_AUTH_DIRECT_INSERT "$SEP_DB" "INSERT INTO public.auth_token_tenant_index(kind,token_hash,tenant_id,user_id) VALUES ('refresh','b01-ci-synthetic-not-a-token','$TA','$UC')"
expect_deny B01_AUTH_DIRECT_UPDATE "$SEP_DB" "UPDATE public.auth_token_tenant_index SET tenant_id='$TB' WHERE token_hash='b01-ci-synthetic-not-a-token'"
expect_deny B01_AUTH_DIRECT_DELETE "$SEP_DB" "DELETE FROM public.auth_token_tenant_index WHERE token_hash='b01-ci-synthetic-not-a-token'"
expect_deny B01_LOGIN_DIRECT_INSERT "$SEP_DB" "INSERT INTO public.login_tenant_index(kind,identifier,tenant_id) VALUES ('email','b01-ci-synthetic@example.invalid','$TA')"
expect_deny B01_LOGIN_DIRECT_DELETE "$SEP_DB" "DELETE FROM public.login_tenant_index WHERE identifier='b01-ci-synthetic@example.invalid'"
expect_deny B01_LOGIN_DIRECT_UPDATE "$SEP_DB" "UPDATE public.login_tenant_index SET tenant_id='$TB' WHERE identifier='b01-ci-synthetic@example.invalid'"
expect_deny B01_AUTH_DIRECT_EXECUTE "$SEP_DB" "SELECT public.sync_auth_token_tenant_index()"
expect_deny B01_LOGIN_DIRECT_EXECUTE "$SEP_DB" "SELECT public.sync_login_tenant_index()"
expect_value B01_LOGIN_LOOKUP "$SEP_DB" "SELECT count(*) FROM public.g1_resolve_login_tenants('email','u2@sepcert.test') WHERE tenant_id='$TA'" "1"

# Preserve a populated post-fix fixture for native logical restore.
expect_value B01_RESTORE_USERNAME "$SEP_DB" "WITH changed AS (UPDATE public.users SET username='b01-restore' WHERE id='$UC' RETURNING 1) SELECT count(*) FROM changed" "1" "$TA"
expect_value B01_RESTORE_REFRESH "$SEP_DB" "WITH ins AS (INSERT INTO public.refresh_tokens (id,tenant_id,user_id,token_hash,status,expires_at,created_at) VALUES ('$RT','$TA','$UC','b01-restore-refresh','ACTIVE',now()+interval '1 day',now()) RETURNING 1) SELECT count(*) FROM ins" "1" "$TA"
expect_value B01_RESTORE_RESET "$SEP_DB" "WITH ins AS (INSERT INTO public.password_reset_tokens (id,tenant_id,user_id,token_hash,expires_at,created_at) VALUES ('$PRT','$TA','$UC','b01-restore-reset',now()+interval '1 hour',now()) RETURNING 1) SELECT count(*) FROM ins" "1" "$TA"
expect_deny B01_IDENTITY_IMMUTABLE "$SEP_DB" "UPDATE public.refresh_tokens SET token_hash='b01-forbidden-rewrite' WHERE id='$RT'" "$TA" "23514"
expect_value B01_FOREIGN_REFRESH "$SEP_DB" "SELECT count(*) FROM public.refresh_tokens WHERE id='$RT'" "0" "$TB"
expect_value B01_UNSIGNED_RESET "$SEP_DB" "SELECT count(*) FROM public.password_reset_tokens WHERE id='$PRT'" "0"
[ $FAILURES -eq 0 ] || die S5 "auth plane matrix failed"
b01_snapshot post-lifecycle || die S5 "B01 post-lifecycle parity or snapshot"
gate S5 "PASS: user creation, refresh/reset token lifecycle, trigger-maintained pre-auth index, pre-auth resolver (no GUC)"

# ============================================================================
# S6 — subscriptions (append-only ledger) + provisioning as sanad
# ============================================================================
gate S6 "subscription_commands append-only + provisioning as sanad"
SC=aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa
SUB=dddddddd-dddd-dddd-dddd-dddddddddddd
PLAN=$(admin postgres "$SEP_DB" "SELECT p.id FROM public.saas_plans p WHERE EXISTS (SELECT 1 FROM public.plan_versions v WHERE v.plan_id=p.id) ORDER BY p.id LIMIT 1") || die S6 "plan fixture lookup failed"
PLANVER=$(admin postgres "$SEP_DB" "SELECT id FROM public.plan_versions WHERE plan_id='$PLAN' LIMIT 1") || die S6 "plan version lookup failed"
[ -n "$PLAN" ] || die S6 "no SaaS plan available for subscription probe"
[ -n "$PLANVER" ] || die S6 "no plan version available for subscription probe"
# F-01 closure evidence: the runtime role itself creates the subscription row
expect_pass S6_TENANT_SUB_INS "$SEP_DB" "INSERT INTO public.tenant_subscriptions (id,tenant_id,plan_id,plan_version_id,status,billing_cycle,seat_quantity,credit_balance_minor,started_at,current_period_start,current_period_end,cancel_at_period_end,created_at,updated_at) VALUES ('$SUB','$TA','$PLAN','$PLANVER','TRIALING','MONTHLY',1,0,now(),now(),now()+interval '30 days',false,now(),now())" "$TA"
# C4-ACL-03: genuine signed runtime source lifecycle, global lookup,
# and negative direct DML. Runtime DELETE on source remains prohibited.
SUB_B=dddddddd-0000-4000-8000-000000000002
SUB_B_NEW=dddddddd-0000-4000-8000-000000000003
expect_value C4_OWNER_MAP_A "$SEP_DB" "SELECT tenant_id FROM public.platform_subscription_owners WHERE subscription_id='$SUB'" "$TA"
expect_pass C4_OWNER_CREATE_B "$SEP_DB" "INSERT INTO public.tenant_subscriptions (id,tenant_id,plan_id,plan_version_id,status,billing_cycle,seat_quantity,credit_balance_minor,started_at,current_period_start,current_period_end,cancel_at_period_end,created_at,updated_at) VALUES ('$SUB_B','$TB','$PLAN','$PLANVER','TRIALING','MONTHLY',1,0,now(),now(),now()+interval '30 days',false,now(),now())" "$TB"
expect_value C4_OWNER_MAP_B "$SEP_DB" "SELECT tenant_id FROM public.platform_subscription_owners WHERE subscription_id='$SUB_B'" "$TB"
expect_value C4_OWNER_GLOBAL_RESOLVE "$SEP_DB" "SELECT tenant_id FROM public.platform_subscription_owners WHERE subscription_id='$SUB_B'" "$TB" "$TA"
expect_value C4_OWNER_FOREIGN_SOURCE_HIDDEN "$SEP_DB" "SELECT count(*) FROM public.tenant_subscriptions WHERE id='$SUB_B'" "0" "$TA"
expect_value C4_OWNER_FOREIGN_SOURCE_UPDATE "$SEP_DB" "WITH changed AS (UPDATE public.tenant_subscriptions SET seat_quantity=2 WHERE id='$SUB_B' RETURNING 1) SELECT count(*) FROM changed" "0" "$TA"
expect_deny C4_OWNER_SOURCE_REASSIGN "$SEP_DB" "UPDATE public.tenant_subscriptions SET tenant_id='$TB' WHERE id='$SUB'" "$TA"
expect_value C4_OWNER_SOURCE_UPDATE "$SEP_DB" "WITH changed AS (UPDATE public.tenant_subscriptions SET seat_quantity=2,tenant_id=tenant_id WHERE id='$SUB' RETURNING seat_quantity) SELECT seat_quantity FROM changed" "2" "$TA"
expect_value C4_OWNER_MAP_A_PRESERVED "$SEP_DB" "SELECT tenant_id FROM public.platform_subscription_owners WHERE subscription_id='$SUB'" "$TA"
expect_deny C4_OWNER_DIRECT_INSERT "$SEP_DB" "INSERT INTO public.platform_subscription_owners(subscription_id,tenant_id) VALUES ('dddddddd-0000-4000-8000-000000000004','$TA')" "$TA"
expect_deny C4_OWNER_DIRECT_UPDATE "$SEP_DB" "UPDATE public.platform_subscription_owners SET tenant_id='$TA' WHERE subscription_id='$SUB_B'" "$TA"
expect_deny C4_OWNER_DIRECT_DELETE "$SEP_DB" "DELETE FROM public.platform_subscription_owners WHERE subscription_id='$SUB_B'" "$TA"
expect_deny C4_OWNER_DIRECT_TRUNCATE "$SEP_DB" "TRUNCATE public.platform_subscription_owners" "$TA"
expect_deny C4_OWNER_SOURCE_DELETE "$SEP_DB" "DELETE FROM public.tenant_subscriptions WHERE id='$SUB'" "$TA"
expect_value C4_OWNER_MAP_B_PRESERVED "$SEP_DB" "SELECT tenant_id FROM public.platform_subscription_owners WHERE subscription_id='$SUB_B'" "$TB"
# Update of a source primary key must not leave an orphan mapping.
expect_value C4_OWNER_SOURCE_ID_UPDATE "$SEP_DB" "WITH changed AS (UPDATE public.tenant_subscriptions SET id='$SUB_B_NEW' WHERE id='$SUB_B' RETURNING id) SELECT id FROM changed" "$SUB_B_NEW" "$TB"
expect_value C4_OWNER_OLD_ID_ABSENT "$SEP_DB" "SELECT count(*) FROM public.platform_subscription_owners WHERE subscription_id='$SUB_B'" "0"
expect_value C4_OWNER_NEW_ID_PRESENT "$SEP_DB" "SELECT tenant_id FROM public.platform_subscription_owners WHERE subscription_id='$SUB_B_NEW'" "$TB"
admin postgres "$SEP_DB" "DELETE FROM public.tenant_subscriptions WHERE id='$SUB_B_NEW'" >/dev/null || die S6 "C4 owner source delete failed"
expect_value C4_OWNER_DELETE_SYNC "$SEP_DB" "SELECT count(*) FROM public.platform_subscription_owners WHERE subscription_id='$SUB_B_NEW'" "0"
[ "$FAILURES" = 0 ] || die S6 "C4 owner lifecycle/ACL probes failed"
echo "C4_OWNER_LIFECYCLE=PASS_19_OF_19"
expect_pass S6_SUB_INS "$SEP_DB" "INSERT INTO public.subscription_commands (id,subscription_id,tenant_id,command,from_status,to_status,reason,created_at) VALUES ('$SC','$SUB','$TA','CHANGE_PLAN','TRIALING','ACTIVE','separation-cert probe',now())" "$TA"
expect_value S6_SUB_PRESENT "$SEP_DB" "SELECT count(*) FROM public.subscription_commands WHERE id='$SC' AND tenant_id='$TA'" "1" "$TA"
expect_deny  S6_SUB_UPD "$SEP_DB" "UPDATE public.subscription_commands SET reason='FORCED' WHERE id='$SC'" "$TA"
expect_deny  S6_SUB_DEL "$SEP_DB" "DELETE FROM public.subscription_commands WHERE id='$SC'" "$TA"
ledger_rows=$(admin postgres "$SEP_DB" "SELECT count(*)||'|'||count(*) FILTER (WHERE subscription_id='$SUB' AND tenant_id='$TA' AND command='CHANGE_PLAN' AND from_status='TRIALING' AND to_status='ACTIVE' AND reason='separation-cert probe') FROM public.subscription_commands WHERE id='$SC'") || die S6 "ledger verification query failed"
if [ "$ledger_rows" = "1|1" ]; then
  record S6_ADMIN_LEDGER_INTEGRITY "1|1" "$ledger_rows" "admin-confirmed original subscription command preserved"
else
  record S6_ADMIN_LEDGER_INTEGRITY "1|1" "$ledger_rows" "subscription command missing or modified"
  fail
fi
[ $FAILURES -eq 0 ] || die S6 "subscription plane matrix failed"
gate S6 "PASS: subscription_commands INSERT ok; UPDATE/DELETE DENIED (append-only enforced for runtime)"

# ============================================================================
# S7 — ownership + privilege snapshot (catalog-level evidence)
# ============================================================================
gate S7 "catalog snapshot: ownership + effective ACL + FORCE RLS"
own_stats=$(admin postgres "$SEP_DB" "SELECT pg_get_userbyid(c.relowner)||':'||count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind IN ('r','p','S','v','m') GROUP BY pg_get_userbyid(c.relowner) ORDER BY count(*) DESC" | tr '\n' ' ') || die S7 "ownership summary query failed"
echo "OWNERSHIP: $own_stats" >> "$SUMMARY"
runtime_owned=$(admin postgres "$SEP_DB" "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind IN ('r','p','S','v','m') AND pg_get_userbyid(c.relowner)='sanad'") || die S7 "runtime ownership inventory failed"
[ "$runtime_owned" = "0" ] || die S7 "runtime role owns $runtime_owned public objects: $own_stats"
hist_owner=$(admin postgres "$SEP_DB" "SELECT pg_get_userbyid(relowner) FROM pg_class WHERE oid='public.flyway_schema_history'::regclass") || die S7 "Flyway history ownership query failed"
[ "$hist_owner" = "sanad_migrator" ] || die S7 "flyway_schema_history owner=$hist_owner"
runtime_create=$(admin postgres "$SEP_DB" "SELECT has_schema_privilege('sanad','public','CREATE')") || die S7 "runtime schema CREATE privilege query failed"
[ "$runtime_create" = "f" ] || die S7 "sanad still holds CREATE on public"
public_create=$(admin postgres "$SEP_DB" "SELECT EXISTS (SELECT 1 FROM pg_namespace n CROSS JOIN LATERAL aclexplode(coalesce(n.nspacl,acldefault('n',n.nspowner))) a WHERE n.nspname='public' AND a.grantee=0 AND a.privilege_type='CREATE')") || die S7 "PUBLIC CREATE privilege check failed"
[ "$public_create" = "f" ] || die S7 "PUBLIC has CREATE privilege on public schema"
rls_coverage=$(admin postgres "$SEP_DB" "SELECT count(*)||'|'||count(*) FILTER (WHERE c.relrowsecurity AND c.relforcerowsecurity) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind IN ('r','p') AND c.relname IN ('users','refresh_tokens','password_reset_tokens','provisioning_jobs','provisioning_job_steps','subscription_commands')") || die S7 "FORCE RLS coverage query failed"
[ "$rls_coverage" = "6|6" ] || die S7 "expected six existing FORCE RLS tables; observed $rls_coverage"
seq_ok=$(admin postgres "$SEP_DB" "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind='S' AND NOT (has_sequence_privilege('sanad',quote_ident(n.nspname)||'.'||quote_ident(c.relname),'USAGE') AND has_sequence_privilege('sanad',quote_ident(n.nspname)||'.'||quote_ident(c.relname),'SELECT'))") || die S7 "sequence privilege inventory query failed"
[ "$seq_ok" = "0" ] || die S7 "$seq_ok sequence(s) missing USAGE/SELECT for sanad"
record S7_CATALOG PASS PASS "owners=[$own_stats] history=$hist_owner sanadCREATE=$runtime_create forceRLS=6/6 seqOK"
gate S7 "PASS: $own_stats; history owner=$hist_owner; runtime CREATE=false; FORCE RLS 6/6; sequences OK"

# ============================================================================
# S9 — runtime append-only enforcement: real identity, effective + inherited
#      privileges, and live DML denial on every append-only ledger table
#      (subscription_commands + platform_audit_logs / V20261115_1)
# ============================================================================
gate S9 "runtime append-only enforcement (identity + effective/inherited ACL + live DML)"
AL=eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee
# 9.1 real runtime identity contract, proven on the live connection itself
expect_value S9_IDENTITY "$SEP_DB" "SELECT current_user||'|'||session_user" "sanad|sanad"
expect_value S9_ROLE_CONTRACT "$SEP_DB" "SELECT rolsuper::text||'|'||rolbypassrls::text||'|'||rolcreatedb::text||'|'||rolcreaterole::text||'|'||rolinherit::text FROM pg_roles WHERE rolname=current_user" "false|false|false|false|false"
# 9.2 membership inventory: every role sanad belongs to. INHERIT FALSE
#     memberships still matter: SET ROLE reaches those grants, so the set
#     must match the documented contract exactly (fail closed on drift).
s9_members=$(admin postgres "$SEP_DB" "SELECT coalesce(string_agg(r.rolname, ',' ORDER BY r.rolname),'') FROM pg_auth_members m JOIN pg_roles r ON r.oid=m.roleid JOIN pg_roles u ON u.oid=m.member WHERE u.rolname='sanad'") || die S9 "runtime membership inventory failed"
[ "$s9_members" = "sanad_callback_replay_cleanup" ] || die S9 "unexpected runtime membership set: '$s9_members' (expected exactly sanad_callback_replay_cleanup — ORDER 11: NO sanad_control_plane membership may exist)"
record S9_MEMBERSHIP "sanad_callback_replay_cleanup" "$s9_members" "runtime membership inventory (NOINHERIT cleanup role only; ORDER 11 forbids control-plane membership)"
# ORDER 11: assert the absence of every membership direction around the
# control-plane identity, live, on the certified database.
s9_cp_member_of=$(admin postgres "$SEP_DB" "SELECT coalesce(string_agg(r.rolname, ',' ORDER BY r.rolname),'') FROM pg_auth_members m JOIN pg_roles r ON r.oid=m.roleid JOIN pg_roles u ON u.oid=m.member WHERE u.rolname='sanad_control_plane'")
[ "$s9_cp_member_of" = "" ] || die S9 "control-plane identity is member of: '$s9_cp_member_of' (must be member of NOTHING)"
s9_cp_members=$(admin postgres "$SEP_DB" "SELECT coalesce(string_agg(u.rolname, ',' ORDER BY u.rolname),'') FROM pg_auth_members m JOIN pg_roles r ON r.oid=m.roleid JOIN pg_roles u ON u.oid=m.member WHERE r.rolname='sanad_control_plane'")
[ "$s9_cp_members" = "" ] || die S9 "control-plane identity has members: '$s9_cp_members' (must have NO members)"
s9_cp_login=$(admin postgres "$SEP_DB" "SELECT rolcanlogin::text||'|'||rolsuper::text||'|'||rolbypassrls::text FROM pg_roles WHERE rolname='sanad_control_plane'")
[ "$s9_cp_login" = "true|false|false" ] || die S9 "control-plane identity contract: '$s9_cp_login' (expected LOGIN, NOSUPERUSER, NOBYPASSRLS)"
record S9_CONTROL_PLANE_IDENTITY "LOGIN|NOSUPERUSER|NOBYPASSRLS|NO_MEMBERS_BOTH_DIRECTIONS" "$s9_cp_login" "ORDER 11 dedicated connection identity contract"
# 9.3 effective ACL matrix asserted by the runtime itself (has_table_privilege
#     with no role argument = current_user effective privileges, including
#     any inherited paths): SELECT/INSERT allowed, UPDATE/DELETE/TRUNCATE denied
expect_value S9_ACL_SUBSCRIPTION_COMMANDS "$SEP_DB" "SELECT has_table_privilege('public.subscription_commands','SELECT')::text||'|'||has_table_privilege('public.subscription_commands','INSERT')::text||'|'||has_table_privilege('public.subscription_commands','UPDATE')::text||'|'||has_table_privilege('public.subscription_commands','DELETE')::text||'|'||has_table_privilege('public.subscription_commands','TRUNCATE')::text" "true|true|false|false|false"
expect_value S9_ACL_PLATFORM_AUDIT_LOGS "$SEP_DB" "SELECT has_table_privilege('public.platform_audit_logs','SELECT')::text||'|'||has_table_privilege('public.platform_audit_logs','INSERT')::text||'|'||has_table_privilege('public.platform_audit_logs','UPDATE')::text||'|'||has_table_privilege('public.platform_audit_logs','DELETE')::text||'|'||has_table_privilege('public.platform_audit_logs','TRUNCATE')::text" "true|true|false|false|false"
# 9.4 inherited-privilege bypass: no member role of sanad may hold
#     UPDATE/DELETE/TRUNCATE on either append-only ledger (catalog check
#     as admin; catches hostile grants made to any sanad-reachable role)
s9_bypass=$(admin postgres "$SEP_DB" "SELECT count(*) FROM pg_auth_members m JOIN pg_roles r ON r.oid=m.roleid JOIN pg_roles u ON u.oid=m.member WHERE u.rolname='sanad' AND r.rolname<>'sanad' AND (has_table_privilege(r.rolname,'public.subscription_commands','UPDATE') OR has_table_privilege(r.rolname,'public.subscription_commands','DELETE') OR has_table_privilege(r.rolname,'public.subscription_commands','TRUNCATE') OR has_table_privilege(r.rolname,'public.platform_audit_logs','UPDATE') OR has_table_privilege(r.rolname,'public.platform_audit_logs','DELETE') OR has_table_privilege(r.rolname,'public.platform_audit_logs','TRUNCATE'))") || die S9 "inherited-privilege bypass inventory failed"
if [ "$s9_bypass" = "0" ]; then
  record S9_NO_INHERITED_BYPASS "0" "$s9_bypass" "no member role holds ledger UPDATE/DELETE/TRUNCATE"
else
  record S9_NO_INHERITED_BYPASS "0" "$s9_bypass" "member-role privilege bypass detected"
  fail
fi
# 9.5 live DML proof on the audit ledger as the runtime: INSERT allowed,
#     UPDATE/DELETE/TRUNCATE denied with a real SQLSTATE
expect_pass  S9_AUDIT_INSERT "$SEP_DB" "INSERT INTO public.platform_audit_logs (id,actor_tenant_id,action,resource_type,resource_id,result,created_at) VALUES ('$AL','$TA','SEP_CERT_PROBE','separation_cert','s9','SUCCESS',now())" "$TA"
expect_value S9_AUDIT_PRESENT "$SEP_DB" "SELECT count(*) FROM public.platform_audit_logs WHERE id='$AL'" "1" "$TA"
expect_deny  S9_AUDIT_UPDATE "$SEP_DB" "UPDATE public.platform_audit_logs SET reason='FORCED' WHERE id='$AL'" "$TA"
expect_deny  S9_AUDIT_DELETE "$SEP_DB" "DELETE FROM public.platform_audit_logs WHERE id='$AL'" "$TA"
expect_deny  S9_AUDIT_TRUNCATE "$SEP_DB" "TRUNCATE TABLE public.platform_audit_logs" "$TA"
# 9.6 live TRUNCATE denial on the subscription ledger (complements S6)
expect_deny  S9_SUB_TRUNCATE "$SEP_DB" "TRUNCATE TABLE public.subscription_commands" "$TA"
# 9.7 admin-confirmed ledger integrity: the audit row is preserved verbatim
s9_integrity=$(admin postgres "$SEP_DB" "SELECT (SELECT count(*) FROM public.platform_audit_logs WHERE id='$AL' AND action='SEP_CERT_PROBE' AND result='SUCCESS' AND reason IS NULL)||'|'||(SELECT count(*) FROM public.platform_audit_logs)") || die S9 "admin audit-ledger integrity query failed"
if [ "$s9_integrity" = "1|1" ]; then
  record S9_ADMIN_AUDIT_INTEGRITY "1|1" "$s9_integrity" "admin-confirmed append-only audit row preserved verbatim"
else
  record S9_ADMIN_AUDIT_INTEGRITY "1|1" "$s9_integrity" "audit row missing, modified or extra rows present"
  fail
fi
[ $FAILURES -eq 0 ] || die S9 "append-only enforcement matrix failed"
gate S9 "PASS: runtime identity+membership contract; effective+inherited ACL append-only on both ledgers; live INSERT allowed, UPDATE/DELETE/TRUNCATE denied (42501)"

# ============================================================================
# S8 — verdict
# ============================================================================
{
  echo ""
  echo "## Separation acceptance matrix — $(date -u +'%Y-%m-%dT%H:%M:%SZ')"
  echo ""
  echo "| id | expected | actual | detail |"
  echo "|---|---|---|---|"
  awk -F'\t' '{printf "| %s | %s | %s | %s |\n", $1,$2,$3,$4}' "$TSV"
  echo ""
  echo "PROBES=$(wc -l < "$TSV") FAILURES=$FAILURES"
} >> "$SUMMARY"

if [ $FAILURES -gt 0 ]; then
  die VERDICT "$FAILURES probe(s) failed — see $TSV"
fi
# Only remove an explicitly created disposable database after every probe passes.
# A cleanup failure is a failed certification step, never a silent success.
if [ "$SEP_KEEP_DB" != "1" ]; then
  admin postgres postgres "DROP DATABASE $SEP_DB" >/dev/null || die S8 "certification database cleanup failed"
  # The database is removed, but cluster-wide login roles are intentionally
  # NOT deleted by this script. Do not misrepresent this as full cleanup.
  remaining_roles=$(admin postgres postgres "SELECT count(*) FROM pg_roles WHERE rolname IN ('sanad','sanad_migrator')") || die S8 "unable to inventory retained roles"
  printf 'S8_DATABASE_CLEANUP=COMPLETED\nS8_ROLE_CLEANUP=NOT_PERFORMED\nS8_RETAINED_ROLE_COUNT=%s\n' "$remaining_roles" >> "$SUMMARY"
  echo "::warning::S8: database removed; $remaining_roles certification login roles remain and require isolated-cluster disposal" >&2
else
  printf 'S8_DATABASE_CLEANUP=SKIPPED_BY_SEP_KEEP_DB\nS8_ROLE_CLEANUP=NOT_PERFORMED\n' >> "$SUMMARY"
fi
echo "=================================================================="
echo "SEPARATION PROBES: PASSED ($(wc -l < "$TSV") probes); CLUSTER CLEANUP: INCOMPLETE"
echo "Certification is NOT a production authorization; ephemeral roles remain pending isolated-cluster disposal."
echo "Artifacts: $ART (matrix.tsv, S1-migrate.log, S1-validate.log, summary.md)"
echo "=================================================================="
