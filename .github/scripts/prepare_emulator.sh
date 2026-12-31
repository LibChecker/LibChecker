#!/usr/bin/env bash
set -euo pipefail

export PATH="$ANDROID_HOME/platform-tools:$PATH"
python3 .github/scripts/android_watchdog.py "$API" ./gradlew --non-interactive --console=plain \
  :app:assembleFossDebug :app:assembleFossDebugAndroidTest ":app:coreApi${API}Setup" \
  -Pandroid.testoptions.manageddevices.emulator.gpu="$GPU_MODE"
image=$(find "$HOME" "$RUNNER_TEMP" -type f -name "dev${API}_*.ini" -print -quit)
test -n "$image"
echo "avd_home=$(dirname "$image")" >> "$GITHUB_OUTPUT"
