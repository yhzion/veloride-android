#!/usr/bin/env bash
# The screen tests for CI: scripts/screen-tests-ci.sh PARTS INDEX
# Joy leaves a press undone when the screen doesn't come to rest in time, and a shared machine is too slow for that now
# and then. So a failed test runs once more, alone on a fresh emulator, and CI warns about it. A test that fails twice
# fails CI, and so do a crash and more than three failures.
set -uo pipefail
cd "$(dirname "$0")/.."
results=app/build/outputs/androidTest-results
again=$(mktemp)
argument=-Pandroid.testInstrumentationRunnerArguments

run() {
    rm -rf "$results"
    local status=0
    ./scripts/gradle-ci.sh emulatorDebugAndroidTest -Pandroid.testoptions.manageddevices.emulator.gpu=swiftshader_indirect \
        "$argument.timeout_msec=300000" "$argument.listener=inc.fun.joyride.QuietEmulator" \
        "$argument.notAnnotation=inc.fun.joyride.NotOnCi" "$@" || status=1
    python3 scripts/screen-results.py "$results" "$again" || status=1
    return "$status"
}

run "$argument.numShards=$1" "$argument.shardIndex=$2" && exit 0
mapfile -t failed < "$again"
((${#failed[@]})) || exit 1
for test in "${failed[@]}"; do
    echo "Once more: $test"
    run "$argument.class=$test" || exit 1
    echo "::warning title=Passed only the second time::$test"
done
