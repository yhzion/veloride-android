#!/usr/bin/env bash
# Gradle for CI: scripts/gradle-ci.sh TASK...
# Maven Central turns the shared machines away now and then ("Too Many Requests"). Only then it tries again, three times
# in all. Every other failure stands.
set -uo pipefail
cd "$(dirname "$0")/.."
log=$(mktemp)
for wait in 60 180 0; do
    ./gradlew --no-daemon --no-build-cache --console=plain "$@" 2>&1 | tee "$log" && exit 0
    [[ $wait != 0 ]] && grep -q "Received status code 429" "$log" || exit 1
    echo "Maven Central is busy. Trying again in $wait seconds."
    sleep "$wait"
done
