#!/usr/bin/env bash
set -euo pipefail

flavor=$1
case "$flavor" in
  foss|market) variant="${flavor^}Release" ;;
  *) echo "Unknown release flavor: $flavor" >&2; exit 1 ;;
esac

args=()
verify=()
if [[ "$DISTRIBUTE" == true ]]; then
  : "${SIGNING_KEY:?}" "${ORG_GRADLE_PROJECT_releaseStorePassword:?}" \
    "${ORG_GRADLE_PROJECT_releaseKeyAlias:?}" "${ORG_GRADLE_PROJECT_releaseKeyPassword:?}"
  if [[ "$GITHUB_REF_TYPE" == tag ]]; then
    args+=("-PpublicationTag=$GITHUB_REF_NAME")
  fi
  export ORG_GRADLE_PROJECT_releaseStoreFile="$RUNNER_TEMP/release.jks"
  trap 'rm -f "$ORG_GRADLE_PROJECT_releaseStoreFile"' EXIT
  (umask 077 && printf '%s' "$SIGNING_KEY" | base64 --decode > "$ORG_GRADLE_PROJECT_releaseStoreFile")
  unset SIGNING_KEY
  verify+=(--publication)
  task="app:distribute$variant"
  directory="app/build/outputs/distribution/${flavor}Release"
  info="$directory/release-info.json"
else
  task="app:assemble$variant"
  directory="app/build/outputs/apk/$flavor/release"
  info=app/build/outputs/release-info.json
  if [[ "$flavor" == market ]]; then
    args+=(-x :app:uploadCrashlyticsMappingFileMarketRelease)
  fi
fi

./gradlew --non-interactive "$task" "${args[@]}"
python3 .github/scripts/read_apk_info.py "$directory" "$flavor" --info "$info" "${verify[@]}"
