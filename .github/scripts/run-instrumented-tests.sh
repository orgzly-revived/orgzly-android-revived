#!/usr/bin/env bash
set -o pipefail

# Job cancellation skips artifact uploads. Print diagnostics in the live job log
# while both the instrumentation and the emulator are still running.
dump_stall() {
    echo "::group::No Gradle output for five minutes - recent tests and window focus"
    timeout -k 2s 10s adb -e logcat -d -s TestRunner:I BookTest:I RetryTestRule:E MotionEvents:W | tail -n 50
    timeout -k 2s 10s adb -e shell dumpsys window | grep -E 'mCurrentFocus=|mFocusedApp='
    echo "::endgroup::"

    echo "::group::Android test process threads"
    # The listener runs on a separate thread and does not need access to /data/anr.
    timeout -k 2s 10s adb -e logcat -d -s StalledTest:W
    # The CI AOSP images allow su. ART can take longer to write the trace than
    # debuggerd -j waits, so request SIGQUIT and wait for the complete file.
    if ! timeout -k 2s 40s adb -e shell -T su 0 sh <<'ANDROID'
pid=$(pidof -s com.orgzlyrevived) || exit 1
started=$(date +%s)
kill -3 "$pid" || exit 1
for i in $(seq 1 30); do
    sleep 1
    for trace in /data/anr/trace_*; do
        if grep -qs "^----- end $pid -----" "$trace" && [ "$(stat -c %Y "$trace")" -ge "$started" ]; then
            cat "$trace"
            exit 0
        fi
    done
done
exit 1
ANDROID
    then
        echo "Could not collect the Android test process trace."
    fi
    echo "::endgroup::"

    echo "::group::Gradle threads"
    timeout -k 2s 15s jcmd org.gradle.launcher.daemon.bootstrap.GradleDaemon Thread.print
    echo "::endgroup::"
}

show_progress() {
    local line
    while true; do
        if IFS= read -r -t 300 line; then
            printf '%s\n' "$line"
        elif (( $? > 128 )); then
            # A timed-out read can contain part of a line. Keep forwarding the
            # build output after one dump, even if a diagnostic command fails.
            printf '%s' "$line"
            dump_stall </dev/null >&2
            cat
            return
        else
            printf '%s' "$line"
            return 0
        fi
    done
}

# Gradle keeps per-test Logcat files even when a retry succeeds.
report_retries() {
    local results=app/build/outputs/androidTest-results/connected
    [[ -d "$results" ]] || return 0
    find "$results" -type f -name 'logcat-*.txt' -exec awk '
        / E RetryTestRule: / {
            if (!found++) print "::group::Retry failures"
            print
        }
        / W RetryTestRule: .* passed on attempt [0-9]+$/ {
            sub(/^.* W RetryTestRule: /, "")
            gsub(/%/, "%25")
            print "::warning::" $0
        }
        END { if (found) print "::endgroup::" }
    ' {} +
}
trap report_retries EXIT

./gradlew --no-configuration-cache "connected${1}DebugAndroidTest" \
    -Pandroid.testInstrumentationRunnerArguments.listener=com.orgzly.android.StalledTestListener \
    --no-watch-fs --build-cache --info 2>&1 | show_progress || {
    mv ./build/reports ./build/test-reports
    ./gradlew pullScreenshot
    exit 1
}
