#!/bin/bash
# Puts out/$NAME.apk into a draft release $TAG, unless that version is out already (.github/workflows/build.yml).
set -euo pipefail
say() { echo "::notice::$1"; }
# This installer refuses an EVR-Runtime release whose signed manifest has no kit. Published before both channels have one,
# it would leave players with an installer that can't install anything.
for feed in latest/download download/devtest; do
  curl -fsSL --retry 3 -m 60 "https://github.com/echo-vrce/EVR-Runtime/releases/$feed/manifest.signed.json" -o feed.json
  jq -e '.manifest | fromjson | .kit.sha256' feed.json >/dev/null ||
    { say "No draft release: EVR-Runtime's release at $feed has no signed kit yet, and this installer would refuse it. The APK is in this run's artifacts."; exit 0; }
done
if draft=$(gh release view "$TAG" --json isDraft --jq .isDraft 2>/dev/null); then
  [ "$draft" = true ] || { say "$TAG is published already. For a new version raise versionCode and versionName. The APK is in this run's artifacts."; exit 0; }
  gh release upload "$TAG" "out/$NAME.apk" --clobber
  gh release edit "$TAG" --draft --target "$GITHUB_SHA"
else
  gh release create "$TAG" "out/$NAME.apk" --draft --target "$GITHUB_SHA" --title "$NAME" --generate-notes
fi
say "$TAG is a draft under Releases. Write what is new (players see that text), then press Publish release."
