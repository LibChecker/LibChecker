#!/usr/bin/env bash
set -euo pipefail

export PATH="$ANDROID_HOME/platform-tools:$PATH"
for attempt in 1 2; do
  code=0
  ANDROID_AVD_HOME="${AVD_HOME:?}" python3 .github/scripts/database_restore.py --check-api29-heap || code=$?
  if [[ $code == 0 ]]; then exit 0; fi
  # Only regenerate a confirmed 16 MiB snapshot. Never retry tests.
  if [[ $code != 16 || $attempt == 2 ]]; then exit "$code"; fi
  mv "${AVD_HOME:?}"/dev29_*.avd/snapshots/default_boot "$RUNNER_TEMP/invalid-snapshot-$attempt"
  ./gradlew --non-interactive :app:coreApi29Setup -Pandroid.testoptions.manageddevices.emulator.gpu="$GPU_MODE"
done
