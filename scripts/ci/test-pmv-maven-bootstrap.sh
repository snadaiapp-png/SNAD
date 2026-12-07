#!/usr/bin/env bash
# Fault-injection tests: no network and no bypass of the real SHA512 check.
set -euo pipefail
script="$(cd "$(dirname "$0")" && pwd)/setup-pmv-maven.sh"
bash -n "$script"
root="$(mktemp -d)"
trap 'rm -rf -- "$root"' EXIT
mkdir "$root/bin" "$root/tmp"
cat > "$root/bin/curl" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
out=""
url=""
retry=0
limit=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --output) out="$2"; shift 2;;
    --retry) [[ "$2" = 3 ]] && retry=1; shift 2;;
    --retry-max-time) [[ "$2" = 120 ]] && limit=1; shift 2;;
    https://*) url="$1"; shift;;
    *) shift;;
  esac
done
[[ "$retry" = 1 && "$limit" = 1 && -n "$out" && -n "$url" ]]
printf '%s\n' "$url" >> "$MOCK_LOG"
if [[ "$MOCK_CASE" = corrupt && "$url" = https://repo1.maven.org/* ]]; then
  printf '%s' 'not the Apache Maven release' > "$out"
  exit 0
fi
# Simulate curl's terminal HTTP failure after its own bounded retry policy.
exit 22
MOCK
chmod 700 "$root/bin/curl"
run_case() {
  local mode="$1" token="$2" count="$3"
  : > "$root/path"
  : > "$root/env"
  : > "$root/requests"
  if PATH="$root/bin:$PATH" RUNNER_TEMP="$root/tmp" GITHUB_PATH="$root/path" \
       GITHUB_ENV="$root/env" MOCK_CASE="$mode" MOCK_LOG="$root/requests" \
       bash "$script" > "$root/output" 2>&1; then
    echo "::error::BOOTSTRAP_NEGATIVE_CASE_UNEXPECTED_SUCCESS:$mode"
    exit 1
  fi
  grep -Fq "$token" "$root/output"
  test "$(wc -l < "$root/requests")" -eq "$count"
  grep -q '^https://repo.maven.apache.org/' "$root/requests"
  grep -q '^https://repo1.maven.org/' "$root/requests"
  if [[ "$mode" = unavailable ]]; then
    grep -q '^https://archive.apache.org/' "$root/requests"
  else
    ! grep -q '^https://archive.apache.org/' "$root/requests"
  fi
  test ! -s "$root/path"
  test ! -s "$root/env"
  test -z "$(find "$root/tmp" -mindepth 1 -print -quit)"
  echo "MAVEN_BOOTSTRAP_NEGATIVE_CASE=$mode:PASS"
}
run_case unavailable MAVEN_BOOTSTRAP_ALL_SOURCES_UNAVAILABLE 3
run_case corrupt MAVEN_DISTRIBUTION_SHA512_MISMATCH 2
