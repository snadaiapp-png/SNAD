#!/usr/bin/env bash
# Retry Maven ONLY when it failed fetching artifacts with Central HTTP 429.
# Stop immediately for compiler, Flyway, SQL, test or other non-429 failures.
# For flyway:migrate, avoid replay if the log indicates migration execution.
set -euo pipefail
: "${RUNNER_TEMP:?RUNNER_TEMP is required}"
[[ "$#" -ge 1 ]] || { echo "Usage: $0 <mvn args>" >&2; exit 2; }
max_attempts=3
for ((attempt=1; attempt<=max_attempts; attempt++)); do
  log="$RUNNER_TEMP/pmv-hrm-maven-attempt-${attempt}.log"
  echo "Maven invocation attempt $attempt/$max_attempts (SHA=${GITHUB_SHA:-unknown})"
  set +e
  mvn "$@" >"$log" 2>&1
  status=$?
  set -e
  cat "$log"
  if [[ $status -eq 0 ]]; then
    exit 0
  fi
  if ! grep -Eq 'status code: 429|Too Many Requests \(429\)' "$log"; then
    echo "::error::Maven failed with non-429 error (exit $status); not retrying"
    exit "$status"
  fi
  # A Flyway execution should not be replayed solely because a later
  # dependency request saw 429. Require a human investigation in that case.
  if [[ " $* " == *" flyway:migrate "* ]] &&
     grep -Eiq 'Migrating schema|Successfully applied|Successfully migrated|Migration of schema' "$log"; then
    echo "::error::429 appeared after Flyway migration execution began; no automatic replay"
    exit "$status"
  fi
  if (( attempt == max_attempts )); then
    echo "::error::Maven Central 429 persisted after $max_attempts attempts"
    exit "$status"
  fi
  delay=$(( 15 * (2 ** (attempt - 1)) ))
  echo "::warning::Maven Central returned HTTP 429; retrying in ${delay}s (attempt $attempt/$max_attempts)"
  sleep "$delay"
done
