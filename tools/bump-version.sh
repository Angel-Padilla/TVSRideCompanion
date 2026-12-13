#!/usr/bin/env bash
# Bump versionName/versionCode, commit, tag, and push.
#
# Usage: tools/bump-version.sh [major|minor|patch]   (default: patch)
#
# Reads versionCode/versionName from app/build.gradle.kts, increments the
# requested semver part (resetting the rest), bumps versionCode by one,
# commits the change, creates annotated tag vX.Y.Z, and pushes commit + tag.
# Pushing a v* tag triggers CI, which attaches the APK as a workflow
# artifact ONLY. Debug builds are not published as GitHub Releases; a
# Release is created only when the owner explicitly dispatches the workflow
# with publish_release=true from the tag (see AGENTS.md "Repository and
# releases").
#
# Requires a clean tree on master. Dry run: DRY_RUN=1 tools/bump-version.sh minor
set -euo pipefail

PART="${1:-patch}"
case "$PART" in
  major|minor|patch) ;;
  *) echo "usage: $0 [major|minor|patch]" >&2; exit 2 ;;
esac

ROOT="$(git rev-parse --show-toplevel)"
cd "$ROOT"

BRANCH="$(git branch --show-current)"
[ "$BRANCH" = "master" ] || { echo "refusing: not on master ($BRANCH)" >&2; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "refusing: tree is dirty" >&2; git status --short >&2; exit 1; }

FILE="app/build.gradle.kts"
CODE="$(grep -oP 'versionCode = \K[0-9]+' "$FILE")"
NAME="$(grep -oP 'versionName = "\K[0-9]+\.[0-9]+\.[0-9]+' "$FILE")"
IFS=. read -r MA MI PA <<<"$NAME"

case "$PART" in
  major) MA=$((MA + 1)); MI=0; PA=0 ;;
  minor) MI=$((MI + 1)); PA=0 ;;
  patch) PA=$((PA + 1)) ;;
esac
NEW="$MA.$MI.$PA"
NEWCODE=$((CODE + 1))

# A release without changelog notes ships with only auto-generated PR titles
# (direct commits are invisible there). Require the section up front; add it
# in its own commit before bumping.
grep -q "^## v$NEW[[:space:]]" CHANGELOG.md || {
  echo "refusing: no '## v$NEW' section in CHANGELOG.md" >&2
  echo "add the release notes section first, then re-run" >&2
  exit 1
}
# Refuse before committing anything if the tag already exists anywhere:
# a bump commit followed by a failed tag step would otherwise be bumped
# a second time by a retry.
if git rev-parse -q --verify "refs/tags/v$NEW" >/dev/null; then
  echo "refusing: tag v$NEW already exists locally" >&2; exit 1
fi
if [ -n "$(git ls-remote --tags origin "v$NEW" 2>/dev/null)" ]; then
  echo "refusing: tag v$NEW already exists on origin" >&2; exit 1
fi

sed -i "s/versionCode = $CODE/versionCode = $NEWCODE/" "$FILE"
sed -i "s/versionName = \"$NAME\"/versionName = \"$NEW\"/" "$FILE"
# Keep the README status line on the same version (it drifted to v0.3.0
# while the app was at v0.3.8).
sed -i -E "s/Current release: \*\*v[0-9]+\.[0-9]+\.[0-9]+\*\* \(versionCode [0-9]+, [0-9-]+\)/Current release: **v$NEW** (versionCode $NEWCODE, $(date +%F))/" README.md

echo "bump: $NAME ($CODE) -> $NEW ($NEWCODE)"

if [ "${DRY_RUN:-0}" = "1" ]; then
  git diff --stat
  git checkout -q -- "$FILE" README.md
  echo "dry run: reverted, not committing"
  exit 0
fi

git add "$FILE" README.md
git commit -q -m "release: bump to $NEW ($NEWCODE)"
git tag -a "v$NEW" -m "v$NEW"
# Atomic: a failed tag push must not leave a version bump on master with no
# release, and a retry must not bump a second time.
git push -q --atomic origin master "v$NEW"
echo "pushed master + tag v$NEW — CI will attach the APK as a workflow artifact (no GitHub Release)"
