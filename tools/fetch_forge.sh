#!/bin/sh
# Fetches the Forge rules engine and card scripts (GPL-3.0) that the app is built on.
# Usage: tools/fetch_forge.sh   -> creates ./forge (not part of this repository)
set -eu
TAG=forge-2.0.16
COMMIT=583714b8bfbd9cb04f8bc39ad95861190caf7691
cd "$(dirname "$0")/.."
[ -d forge/.git ] || git clone --depth 1 --branch "$TAG" --filter=blob:none --sparse \
    https://github.com/Card-Forge/forge.git forge
git -C forge sparse-checkout set forge-core/src/main forge-game/src/main forge-ai/src/main forge-gui/src/main \
    forge-gui/res/cardsfolder forge-gui/res/tokenscripts forge-gui/res/editions forge-gui/res/defaults \
    forge-gui/res/languages forge-gui/res/lists forge-gui/res/setlookup forge-gui/res/blockdata \
    forge-gui/res/ai forge-gui/res/formats forge-gui/res/quest/commanderprecons \
    "forge-gui/res/adventure/Realm of Legends/decks/starter/commanderprecon"
[ "$(git -C forge rev-parse HEAD)" = "$COMMIT" ] || { echo "Unexpected Forge commit" >&2; exit 1; }
