#!/usr/bin/env bash
# Run Gradle in CI; on failure retry once from a clean slate (new daemon, no configuration cache,
# fresh dependency resolution) with --info, so a flaky repository doesn't fail the build and a
# real failure leaves its full log in gradle-retry.log (uploaded as an artifact by the workflow).
set -uo pipefail
./gradlew --console=plain "$@" && exit 0
echo "::warning::Gradle failed; retrying once with a fresh daemon, no configuration cache, --refresh-dependencies"
./gradlew --stop >/dev/null 2>&1 || true
./gradlew --console=plain --no-configuration-cache --refresh-dependencies --info --stacktrace "$@" > gradle-retry.log 2>&1
rc=$?
if [ $rc -ne 0 ]; then
  echo "::group::retry: resolution errors"
  grep -nE -B2 -A8 "What went wrong|Could not (GET|HEAD|resolve|find)|Received status|Caused by" gradle-retry.log | head -200
  echo "::endgroup::"
else
  echo "retry succeeded"
fi
exit $rc
