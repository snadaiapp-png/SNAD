#!/usr/bin/env bash
# Only the fresh GitHub-hosted recovery VM, before any source credential is bound.
# Do not call on a self-hosted/shared host. Do not modify fstab or weaken guards.
set -euo pipefail
export LC_ALL=C
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
fail() { printf '::error::%s\n' "$1" >&2; exit 1; }
[[ $# -eq 0 ]] || fail RECOVERY_SWAP_PREP_ARGUMENTS_INVALID
[[ "$(printenv GITHUB_ACTIONS || true)" == true &&
   "$(printenv RUNNER_ENVIRONMENT || true)" == github-hosted &&
   "$(printenv RUNNER_OS || true)" == Linux &&
   "$(printenv GITHUB_REPOSITORY || true)" == snadaiapp-png/SNAD ]] ||
   fail RECOVERY_SWAP_PREP_REQUIRES_DISPOSABLE_HOSTED_RUNNER
case "$(printenv GITHUB_EVENT_NAME || true)" in
  pull_request) ;;
  workflow_dispatch)
    [[ "$(printenv GITHUB_REF || true)" == refs/heads/main ]] ||
      fail RECOVERY_SWAP_PREP_REQUIRES_MAIN
    ;;
  *) fail RECOVERY_SWAP_PREP_CONTEXT_INVALID ;;
esac
for key in PRODUCTION_DATABASE_URL ISOLATED_RESTORE_DATABASE_URL G1_SOURCE_DATABASE_URL G1_TARGET_DATABASE_URL G1_RECOVERY_READONLY_DATABASE_URL G1_RECOVERY_POLICY_B64 G1_RECOVERY_POLICY_SIGNATURE_B64 G1_RECOVERY_SOURCE_CA_PEM_B64; do
  [[ -z "$(printenv "$key" || true)" ]] || fail RECOVERY_SWAP_PREP_SECRET_PRESENT
done
[[ -r /proc/swaps && -r /proc/meminfo ]] || fail RECOVERY_SWAP_STATE_UNREADABLE
read -r available swap_total swap_free < <(awk '
  /^MemAvailable:/ { a=$2 }
  /^SwapTotal:/ { t=$2 }
  /^SwapFree:/ { f=$2 }
  END { if (a=="" || t=="" || f=="") exit 1; print a,t,f }
' /proc/meminfo) || fail RECOVERY_SWAP_MEMORY_STATE_INVALID
[[ "$available" =~ ^[0-9]+$ && "$swap_total" =~ ^[0-9]+$ && "$swap_free" =~ ^[0-9]+$ ]] ||
  fail RECOVERY_SWAP_MEMORY_STATE_INVALID
(( swap_free <= swap_total )) || fail RECOVERY_SWAP_MEMORY_STATE_INVALID
used=$((swap_total - swap_free))
# Keep 2.5 GiB free in addition to memory potentially needed to page in
# current swap contents. The signed production budget is checked separately.
reserve=$((2560 * 1024))
(( available >= used + reserve )) || fail RECOVERY_SWAPOFF_INSUFFICIENT_MEMORY
entries=$(awk 'NR>1 { n++ } END { print n+0 }' /proc/swaps)
printf 'RECOVERY_SWAP_PREP_BEFORE entries=%s used_kib=%s available_kib=%s reserve_kib=%s\n' \
  "$entries" "$used" "$available" "$reserve"
if (( entries > 0 )); then
  sudo -n timeout 120 /usr/sbin/swapoff --all || fail RECOVERY_SWAPOFF_FAILED
fi
[[ "$(awk 'NR>1 { n++ } END { print n+0 }' /proc/swaps)" == 0 ]] ||
  fail RECOVERY_SWAP_STILL_ACTIVE
[[ "$(awk '/^SwapTotal:/ { print $2 }' /proc/meminfo)" == 0 ]] ||
  fail RECOVERY_SWAP_TOTAL_NOT_ZERO
available=$(awk '/^MemAvailable:/ { print $2 }' /proc/meminfo)
[[ "$available" =~ ^[0-9]+$ ]] && (( available >= reserve )) ||
  fail RECOVERY_SWAPOFF_POST_MEMORY_LIMIT
printf 'RECOVERY_SWAP_PREP_AFTER entries=0 swap_total_kib=0 available_kib=%s\n' "$available"
echo 'RECOVERY_HOST_SWAP_DISABLED_AND_VERIFIED=PASS'
