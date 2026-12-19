#!/usr/bin/env bash
# Run a Gradle command, and run it again when it failed because a repository answered with the
# status 429 (Too Many Requests), as Maven Central sometimes does (#474). Gradle itself tries such
# a request three times in about three seconds, and then it fails the build. This script waits
# 60 seconds before the next try, and it tries at most three times. A failure without the 429 text,
# for example a failed test, ends the script at once with the exit code of the command.
#
# Usage: .github/scripts/retry-on-429.sh <command> [<argument>...]
set -uo pipefail

max_tries=3
pause_seconds=60
output=$(mktemp)
trap 'rm -f "$output"' EXIT

for try in $(seq "$max_tries"); do
    "$@" 2>&1 | tee "$output"
    status=${PIPESTATUS[0]}
    if [ "$status" -eq 0 ] || ! grep -q 'Received status code 429 from server' "$output"; then
        exit "$status"
    fi
    if [ "$try" -lt "$max_tries" ]; then
        echo "::warning::Try $try of $max_tries failed with the status 429. The next try starts in $pause_seconds seconds."
        sleep "$pause_seconds"
    fi
done
exit "$status"
