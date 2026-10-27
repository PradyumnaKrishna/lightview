#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Lists Immich commits that touched the files we ported, since the commit each was
# last checked against. The list of files is the "Code ported from Immich" table in
# the architecture notes; after reviewing, move its commits forward.
#
# Usage: tools/upstream/immich-changes.sh
# Needs: gh, authenticated.
set -euo pipefail

repo=immich-app/immich
prefix=mobile/lib/presentation/widgets/timeline/
doc="$(dirname "$0")/../../docs/first-build-architecture.md"

# Table rows look like: | `ours` | `immich path` | `commit` |
rows=$(sed -n '/^### Code ported from Immich/,/^## /p' "$doc" | grep -E '^\| `app/' || true)
if [[ -z "$rows" ]]; then
  echo "No ported files found in $doc" >&2
  exit 1
fi

while IFS='|' read -r _ ours path commit _; do
  ours=$(tr -d ' `' <<<"$ours")
  path=$prefix$(tr -d ' `' <<<"$path")
  commit=$(tr -d ' `' <<<"$commit")
  since=$(gh api "repos/$repo/commits/$commit" --jq .commit.committer.date)
  changes=$(gh api "repos/$repo/commits?path=$path&since=$since&per_page=100" \
    --jq ".[] | select(.sha | startswith(\"$commit\") | not) | \"  \(.sha[0:7]) \(.commit.committer.date[0:10]) \(.commit.message | split(\"\n\")[0])\"")
  echo "$path → $ours (since $commit, $since)"
  echo "${changes:-  no changes}"
done <<<"$rows"
