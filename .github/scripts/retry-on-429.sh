#!/usr/bin/env bash
# Run a Gradle command, and run it again when the output shows a failed download. Two texts start
# a new try:
#   - "Received status code 429 from server": a repository answered with the status 429 (Too Many
#     Requests), as Maven Central sometimes does (#474). Gradle itself tries such a request three
#     times in about three seconds, and then it fails the build.
#   - "Could not resolve all files for configuration": a failed dependency resolution. The
#     IntelliJ Platform Gradle Plugin can print this line with no cause when the Plugin Verifier
#     does not resolve, and then the task verifyPlugin fails with "executable not found".
# The script waits 60 seconds before the next try (RETRY_PAUSE_SECONDS sets another pause), and it
# tries at most three times. A failure without one of the texts, for example a failed test, ends
# the script at once with the exit code of the command.
#
# Usage: .github/scripts/retry-on-429.sh <command> [<argument>...]
set -uo pipefail

max_tries=3
pause_seconds=${RETRY_PAUSE_SECONDS:-60}
output=$(mktemp)
trap 'rm -f "$output"' EXIT

for try in $(seq "$max_tries"); do
    "$@" 2>&1 | tee "$output"
    status=${PIPESTATUS[0]}
    if [ "$status" -eq 0 ] || ! grep -qE 'Received status code 429 from server|Could not resolve all files for configuration' "$output"; then
        exit "$status"
    fi
    if [ "$try" -lt "$max_tries" ]; then
        echo "::warning::Try $try of $max_tries failed with a download error. The next try starts in $pause_seconds seconds."
        sleep "$pause_seconds"
    fi
done
exit "$status"
