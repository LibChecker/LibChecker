#!/usr/bin/env bash
set -euo pipefail

# Simplified Chinese is maintained directly in the repository.
git add -- ':(glob)app/src/main/res/values-*/strings.xml' ':(exclude)app/src/main/res/values-zh-rCN/strings.xml'

# Reuse only the head of an open bot PR. Closed PR branches are never a base.
prs=$(gh api --paginate "repos/$GITHUB_REPOSITORY/pulls?state=open&base=master&per_page=100" \
  --jq '.[] | select(.head.repo.full_name == .base.repo.full_name and .user.login == "github-actions[bot]"
    and (.head.ref | test("^crowdin_branch(-[0-9]+-[0-9]+)?$"))) | [.head.ref,.head.sha] | @tsv')
if [[ "$prs" == *$'\n'* ]]; then
  echo "::error::Multiple open Crowdin PRs. Resolve them before syncing."
  exit 1
fi

if git diff --cached --quiet; then
  if [[ -n "$prs" ]]; then
    echo "::warning::Crowdin matches master. Review the open translation PR before merging it."
  else
    echo "No translation changes against master."
  fi
  exit 0
fi

gh auth setup-git
base=$(git rev-parse HEAD)
title="New Crowdin translations by GitHub Action"
branch="crowdin_branch-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
expected=''
if [[ -n "$prs" ]]; then
  read -r branch expected <<< "$prs"
  git fetch --no-tags --depth=1 origin "refs/heads/$branch"
  committer=$(git show -s --format=%cn FETCH_HEAD)
  if [[ $(git rev-parse FETCH_HEAD) != "$expected" || $(git show -s --format=%s FETCH_HEAD) != "$title" ||
        ( "$committer" != 'github-actions[bot]' && "$committer" != 'Crowdin Bot' ) ]]; then
    echo "::error::Crowdin PR changed or contains a manual update. Review it before syncing."
    exit 1
  fi
  if git diff --cached --quiet FETCH_HEAD; then
    echo "Open translation PR is already up to date."
    exit 0
  fi
fi

git -c user.name='github-actions[bot]' -c user.email='41898282+github-actions[bot]@users.noreply.github.com' commit -m "$title"
check_master() {
  if [[ $(git ls-remote --exit-code origin refs/heads/master | cut -f1) != "$base" ]]; then
    echo "::error::master changed during the Crowdin sync. Rerun the workflow."
    exit 1
  fi
}

ref="refs/heads/$branch"
check_master
git push --force-with-lease="$ref:$expected" origin "HEAD:$ref"
if [[ -z "$expected" ]]; then
  check_master
  gh pr create --base master --head "$branch" --title "$title" --body '' --label enhancement --label documentation
fi
