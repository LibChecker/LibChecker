#!/usr/bin/env bash
set -euo pipefail

# Charts read every historical ci.json on main. Only the latest APKs are needed on ci.
cd assets-main
if [[ $(git rev-parse --is-shallow-repository) == true ]]; then
  git fetch --no-tags --unshallow origin refs/heads/main
fi
git fetch --no-tags --depth=1 origin refs/heads/ci:refs/heads/ci
git worktree add ../assets-ci ci
