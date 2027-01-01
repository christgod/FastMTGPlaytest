# Fast MTG Playtest

An Android app for playtesting Magic: The Gathering decks one against one, normal or Commander. The opponent is Claude (with your own API key) or the built-in Forge AI (free, offline).

- Paste decklists from Moxfield, Archidekt or any plain list. The deck screen shows mana curve, lands, mana cards, creatures, colours and the chance of a good opening hand.
- Add any preconstructed Commander deck from 2011 to today, from a list that can be searched, filtered by colour and sorted.
- Let two computer players play a series of games against each other, Forge AI or Claude on either side, with live statistics.
- The opponent's plays pop up as they happen (tap one to go on), arrows show attackers, blockers and targets, and damage is animated.
- A bar in the middle shows the step of the turn and whose turn it is. Tap Claude's name to read its plan.
- Cards are coloured text boxes. Long press one to see the full card, downloaded from Scryfall when first needed.
- All rules are enforced by [Forge](https://github.com/Card-Forge/forge).

## Install

Download the APK from the [latest release](https://github.com/christgod/FastMTGPlaytest/releases/latest) and open it on a phone with Android 12 or newer. To play against Claude, add an API key from the Claude Console in the settings.

## How Claude plays

Claude gets the visible game state and a numbered list of legal options for each real decision: mulligans, spells, targets, modes, X, attacks, blocks, triggers, sacrifices, discards and so on. It never sees your hand, your library or face-down cards. Before its first decision in a game against you, Opus studies Claude's own deck once and writes a plan for it, whichever model plays. This can be switched off in the settings. Forge pays Claude's mana, and Forge's AI decides the rare choices that aren't covered, and any that Claude fails to answer.

The API key is stored encrypted on the phone and sent only to the Claude API. The game screen shows the estimated cost so far. If a safety filter stops a move on Opus or Sonnet, the API lets another Claude model answer.

## Build

Needs JDK 21 and the Android SDK (platform 37).

    tools/fetch_forge.sh
    ./gradlew :app:assembleRelease

Tests play whole games with stand-ins for you and for Claude, so they need no key:

    ./gradlew :engine:test
    CLAUDE_KEY_FILE=<file with a key> ./gradlew :engine:test --tests '*RealClaudeTest.haikuAgainstForge'   # one real, billed game, a few cents
    ./gradlew :app:connectedReleaseAndroidTest -PdeviceTest   # on a phone; uninstalls the app afterwards

Release APKs are signed with a key outside this repository, see `app/build.gradle.kts`.

## Modules

- `forge-engine` compiles the unmodified Forge sources and packs its card data.
- `engine` runs games: the table state for the screen, Claude's player, decks and statistics.
- `app` is the Android interface.

## Licence

GPL-3.0, because it contains Forge. Unofficial fan content, not approved or endorsed by Wizards of the Coast.
