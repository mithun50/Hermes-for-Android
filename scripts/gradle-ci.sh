#!/usr/bin/env bash
# Run Gradle in CI; on failure retry once with fresh dependency resolution and --info, so a flaky
# repository (or a cached "not found") doesn't fail the build, and a real failure shows its cause.
set -uo pipefail
./gradlew --console=plain "$@" && exit 0
echo "::warning::Gradle failed; retrying once with --refresh-dependencies --info"
./gradlew --console=plain --refresh-dependencies --info "$@" > gradle-retry.log 2>&1
rc=$?
grep -E "Could not|Received status|FAILURE|What went wrong|BUILD (SUCCESSFUL|FAILED)" gradle-retry.log | head -60
exit $rc
