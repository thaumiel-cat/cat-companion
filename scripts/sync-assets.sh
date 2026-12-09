#!/usr/bin/env bash
# Refresh assets/ from a checkout of the desktop repo, the source of the game
# content. Usage: scripts/sync-assets.sh path-to-desktop-checkout
#
# bases/, cats/, accessories/, cat_parts/ and outdoors/ are Android-only (the cats are
# hand-drawn region masks for high-resolution ASCII; outdoors/ is the focus run), so they are kept. Files that changed upstream in those
# folders are listed so they can be merged by hand.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
src="${1:?usage: scripts/sync-assets.sh path-to-desktop-checkout}"
tmp=()
trap 'rm -rf "${tmp[@]}"' EXIT
own=(bases cats accessories cat_parts outdoors)
keep="$(mktemp -d)"
tmp+=("$keep")
for d in "${own[@]}"; do cp -r "$here/assets/$d" "$keep/$d"; done
old="$(cat "$here/assets/.upstream-commit" 2>/dev/null || true)"

rm -rf "$here/assets"
cp -r "$src/assets" "$here/assets"
for d in "${own[@]}"; do rm -rf "$here/assets/$d"; cp -r "$keep/$d" "$here/assets/$d"; done
git -C "$src" rev-parse HEAD > "$here/assets/.upstream-commit"
echo "assets/ now matches desktop@$(cat "$here/assets/.upstream-commit"), except ${own[*]}."

# Upstream changes in the Android-only folders, to merge by hand.
if [ -n "$old" ] && git -C "$src" cat-file -e "$old" 2>/dev/null; then
  changed="$(git -C "$src" diff --name-status "$old" HEAD -- "${own[@]/#/assets/}")"
else
  changed="$(for d in "${own[@]}"; do diff -rq "$src/assets/$d" "$here/assets/$d" 2>/dev/null | grep -v '^Files .* differ$' || true; done)"
fi
if [ -n "$changed" ]; then
  echo "Upstream changes in Android-only folders (merge new cats/accessories by hand):"
  echo "$changed"
fi
echo "Run ./gradlew :core:test to check every file still loads."
