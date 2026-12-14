# AerioTV for Android

Native IPTV client in Kotlin and Jetpack Compose. One package, `com.aeriotv.android`, serves phones,
tablets and Android TV / Google TV. Backends: Dispatcharr, Xtream Codes and plain M3U. There is a
sibling Apple app, and the two are kept in feature and wording parity.

## Layout
Root: `app/src/main/java/com/aeriotv/android/`
- `core/`: logic (cast, data, debug, guide, network, parser, playback, preferences, profiles,
  security, setup, sync, timeshift, tv, update and more)
- `feature/`: Compose screens and view models, one folder per area
- `MainActivity.kt`, `Navigation.kt`, `AerioTVApplication.kt`
- Flavors (`distribution`): `github` (in-app updater, `app/src/github`) and `play` (no updater)
- Tests: `app/src/test` (both flavors), `app/src/testGithub`
- Long reference: `docs/`. Read a file there only when the task needs it.

Area notes in `.claude/rules/` load by themselves when you touch matching files.

## Large files
Many files run to thousands of lines. Search first, then read only the range you need. Do not read
these whole: `AerioExoPlayerHolder.kt`, `PlaylistRepository.kt`, `DispatcharrClient.kt`,
`MainScaffold.kt`, `MultiviewScreen.kt`, `PlaylistViewModel.kt`, `OnDemandViewModel.kt`,
`PlayerScreen.kt`, `AppPreferences.kt`, `DispatcharrSyncManager.kt`.

Put new logic in a new, small file with a unit test instead of growing these. Do not split an
existing large file as a side effect of another change.

## Verify
`bash scripts/verify.sh` runs the style check and unit tests for both flavors and prints only
failures. Run it before saying a change is done. For behavior on a device, see the `device-logs`
skill. Say what you did not test.

## Rules
1. No em dashes (U+2014) in code, comments, copy, docs or commit messages.
2. No emojis in commits, PRs, issues, release notes or the README.
3. US spelling in user-facing copy: "program". XMLTV element names are exempt.
4. User-facing copy says AerioTV. Never name other IPTV apps in copy.
5. Do not fix a problem by changing the server (Dispatcharr) or asking users to change profiles or
   settings there. The app tolerates what the server sends.
6. Parity with the Apple app: same menus, wording, cards, sheets and gestures, except where the
   platform dictates. If a change needs an Apple counterpart, say so in the PR.
7. Measure before concluding. Do not guess at a cause or blame the user's setup.
8. Keep the codec patent notice in the README and the Licenses screen. Cast transcoding uses
   platform decoders and encoders only.
9. Never commit credentials, stream URLs, keystores or `local.properties`.
10. Version bumps, release signing and store uploads happen only when a maintainer asks.
11. Commit messages explain why.

## Keeping this current
If a change makes this file or a file in `.claude/rules/` wrong, fix it in the same PR. Add only
what an agent could not learn quickly from the code, and keep this file under 100 lines.
