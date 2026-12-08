#!/usr/bin/env bash
# Refresh assets/ from the desktop repo (thaumiel-cat/cat-companion-tui), the
# single source of game content. Usage: scripts/sync-assets.sh [path-to-desktop-checkout]
# Without a path it clones the desktop repo's default branch with `gh`.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
src="${1:-}"
if [ -z "$src" ]; then
  src="$(mktemp -d)"
  trap 'rm -rf "$src"' EXIT
  gh repo clone thaumiel-cat/cat-companion-tui "$src" -- --depth 1 --quiet
fi
rm -rf "$here/assets"
cp -r "$src/assets" "$here/assets"
git -C "$src" rev-parse HEAD > "$here/assets/.upstream-commit"
echo "assets/ now matches cat-companion-tui@$(cat "$here/assets/.upstream-commit")"
echo "Run ./gradlew :core:test to check every file still loads."
