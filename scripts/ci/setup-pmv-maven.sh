#!/usr/bin/env bash
# PMV B/C/D: deterministic Maven distribution bootstrap; not a dependency retry.
set -euo pipefail
umask 077
: "$RUNNER_TEMP" "$GITHUB_PATH" "$GITHUB_ENV"
version=3.9.9
# Pinned from the official Apache release archive, not from the download mirror.
# https://archive.apache.org/dist/maven/maven-3/3.9.9/binaries/apache-maven-3.9.9-bin.tar.gz.sha512
sha512=a555254d6b53d267965a3404ecb14e53c3827c09c3b94b5678835887ab404556bfaf78dcfe03ba76fa2508649dca8531c74bca4d5846513522404d48e8c4ac8b
filename=apache-maven-3.9.9-bin.tar.gz
work="$(mktemp -d "$RUNNER_TEMP/snad-pmv-maven.XXXXXXXX")"
published=0
cleanup() {
  local rc=$?
  if [[ "$published" != 1 ]]; then rm -rf -- "$work"; else rm -f -- "$work/$filename"; fi
  return "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

urls=(
  "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$version/$filename"
  "https://repo1.maven.org/maven2/org/apache/maven/apache-maven/$version/$filename"
  "https://archive.apache.org/dist/maven/maven-3/$version/binaries/$filename"
)
selected=""
for url in "$@"; do
  echo "::error::MAVEN_BOOTSTRAP_UNEXPECTED_ARGUMENT"
  exit 1
done
for url in "${urls[@]}"; do
  rm -f -- "$work/$filename"
  # curl retries HTTP 429/5xx using bounded exponential backoff.
  if ! curl --fail --silent --show-error --location \
       --proto '=https' --proto-redir '=https' \
       --connect-timeout 10 --max-time 60 --retry 3 --retry-max-time 120 \
       --output "$work/$filename" "$url"; then
    echo "::warning::MAVEN_DISTRIBUTION_DOWNLOAD_FAILED:$url"
    continue
  fi
  if ! printf '%s  %s\n' "$sha512" "$work/$filename" | sha512sum --check --status; then
    echo "::error::MAVEN_DISTRIBUTION_SHA512_MISMATCH:$url"
    exit 1
  fi
  selected="$url"
  break
done
[[ -n "$selected" ]] || { echo "::error::MAVEN_BOOTSTRAP_ALL_SOURCES_UNAVAILABLE"; exit 1; }

tar -xzf "$work/$filename" --no-same-owner --no-same-permissions -C "$work"
home="$work/apache-maven-$version"
test -x "$home/bin/mvn"
# Do not accept a different preinstalled Maven or publish unverified binaries.
actual="$(MAVEN_HOME="$home" M2_HOME="$home" "$home/bin/mvn" --version)"
# Maven may emit terminal control codes; version line begins Apache Maven.
grep -Eq 'Apache Maven 3\.9\.9([[:space:]]|$)' <<< "$actual" || {
  echo "::error::MAVEN_BOOTSTRAP_VERSION_MISMATCH"; exit 1;
}
printf '%s\n' "$home/bin" >> "$GITHUB_PATH"
printf 'MAVEN_HOME=%s\nM2_HOME=%s\n' "$home" "$home" >> "$GITHUB_ENV"
published=1
echo "MAVEN_BOOTSTRAP_VERIFIED=3.9.9"
echo "MAVEN_BOOTSTRAP_SOURCE=$selected"
