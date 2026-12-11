#!/usr/bin/env bash
# Publishes the files in DIR as the rolling GitHub release TAG (GitHub Actions, with gh):
#
#   tools/publish_release.sh TAG TITLE DIR LIST NOTES
#
# LIST is the file in DIR that names the others (library.json, app.json). It is uploaded last, so it
# never points at a file that isn't there yet; files the release has but DIR doesn't are removed.
# The tag moves to $GITHUB_SHA. Needs GH_TOKEN and GH_REPO (contents: write).
set -euo pipefail
tag="$1" title="$2" dir="$3" list="$4" notes="$5"
ls -l "$dir"
test -s "$dir/$list"
if ! gh release view "$tag" >/dev/null 2>&1; then
  gh release create "$tag" --prerelease --target "$GITHUB_SHA" --title "$title" --notes "$notes"
else
  gh api -X PATCH "repos/$GH_REPO/git/refs/tags/$tag" -f sha="$GITHUB_SHA" -F force=true >/dev/null \
    || echo "(couldn't move the tag $tag; the files are still replaced)"
fi
find "$dir" -type f ! -name "$list" -print0 | xargs -0 -r gh release upload "$tag" --clobber
gh release upload "$tag" "$dir/$list" --clobber
gh release view "$tag" --json assets --jq '.assets[].name' | while read -r name; do
  [ -e "$dir/$name" ] || gh release delete-asset "$tag" "$name" --yes
done
echo "published $tag from $GITHUB_SHA"
