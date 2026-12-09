#!/usr/bin/env bash
set -euo pipefail

git -C assets-main config --local user.email "41898282+github-actions[bot]@users.noreply.github.com"
git -C assets-main config --local user.name "github-actions[bot]"

git -C assets-ci add -- app-release.apk app-market-release.apk ci.json stable.json
git -C assets-main add -- ci.json stable.json
for chart in apk-size-history-light.svg apk-size-history-dark.svg; do
  if [[ -f "assets-main/$chart" ]]; then
    git -C assets-main add -- "$chart"
  fi
done

if ! git -C assets-ci diff --cached --quiet; then
  git -C assets-ci commit -m "Update APK assets"
fi
if ! git -C assets-main diff --cached --quiet; then
  git -C assets-main commit -m "Update APK metadata"
fi

git -C assets-main push --atomic origin refs/heads/ci:refs/heads/ci refs/heads/main:refs/heads/main
