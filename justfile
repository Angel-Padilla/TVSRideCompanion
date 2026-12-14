# Task runner. `just --list` to see recipes.

# Bump version (major|minor|patch, default patch): updates versionName +
# versionCode, commits, tags vX.Y.Z, and pushes. The tag push triggers a CI
# build whose APK is a workflow artifact. No GitHub Release is published;
# that needs a manual dispatch with the owner's permission (see AGENTS.md).
bump part="patch":
    bash tools/bump-version.sh {{part}}

# Preview a bump without changing anything.
bump-dry part="patch":
    DRY_RUN=1 bash tools/bump-version.sh {{part}}
