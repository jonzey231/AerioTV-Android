---
name: live-tv-change
description: Start here for any change or fix to Live TV or live playback (the guide, the channel list, channel changes, the player and its recovery, the mini player, multiview, Live Rewind, the launch of the Live TV tab). Takes it from the request to a ready PR - where the code lives, which layer to change, which tests and checks to run, when a device is needed, what the Apple and Roku apps need.
---
# Make a Live TV or playback change

The rules are in `.claude/rules/guide.md` and `.claude/rules/playback.md`, the map in
`docs/LiveTV.md`, the guide's rules in `docs/guide-semantics.md`. This is the order of work.

## 1. Know what is asked
- Say the behavior in one sentence a person holding a remote would recognize. Then answer: what
  happens on a TV and on a phone, on Dispatcharr, Xtream Codes and a plain M3U, with 8,000 and 50,000
  channels, with no guide data, on a second profile, with the mini player up, and when the server is
  slow or refuses? Most faults here were one of those left unasked.
- A visible change needs the maintainer's yes on a mockup first, phone and TV. See the
  live-tv-screens skill.
- For a fault, find the cause first with the live-tv-debugging skill. A playback fault is proved
  from a log line or a failing test, never from reading the code and guessing.

## 2. Find the place
Search first; never read these whole: `AerioExoPlayerHolder.kt` (6,600 lines), `PlaylistViewModel.kt`,
`PlayerScreen.kt`, `GuideScreen.kt`, `GuideGrid.kt`, `MultiviewScreen.kt`, `ChannelListScreen.kt`,
`PlaylistRepository.kt`.

| The change is about | Start in |
|---|---|
| Guide grid drawing, cells, the time header, the now-line | `feature/livetv/grid/GuideGrid.kt` |
| Guide focus, D-pad moves, the timeline viewport | `GuideGridState`, `GuideGridRows` (pure; `docs/guide-semantics.md` section 6) |
| What the guide screen shows and when (loading, empty, error, the paint hold) | `feature/livetv/grid/GuideScreen.kt`, `feature/livetv/EmptyGroupNotice.kt` |
| The Channel Preview banner | `GuidePreviewBanner`, placed by `GuideScreen.kt`; the hint strip above it by `MainScaffold.kt` |
| Groups, sorting, search, number entry | `feature/livetv/` (`GroupSidebar.kt`, `DisplayChannels.kt`, `LiveSearchMatcher.kt`, `ChannelNumberEntry.kt`) |
| The list view of channels | `feature/channels/ChannelListScreen.kt` |
| Loading channels and guide data, refresh, launch | `feature/playlist/PlaylistViewModel.kt`, `PlaylistRepository.kt` |
| Matching programs to channels, merge, staleness | `core/guide/` (`GuideMatchMaps`, `GuideMerge`, `GuideIdentityHash`, `GuideCatalog`, `GuideIndex`) |
| Parsing M3U and XMLTV | `core/parser/` |
| A tune, the player, buffering, every recovery | `AerioExoPlayerHolder`, and the pure class that decides (table in `docs/LiveTV.md` section 3) |
| What the player screen shows: chrome, status line, failure cards | `feature/player/` (`PlayerScreen.kt`, `LoadingDetailLine.kt`, `ConnectionLimitCard.kt`, `PlayerChromeOverlay.kt`) |
| Failure wording | `PlaybackFailureCopy`, `PrePlayFailure` |
| The mini player | `feature/miniplayer/`, `PersistentExoWindow`, `ExoWindowState` |
| Multiview tiles (each has its own player) | `feature/multiview/`, `TileLive503Policy`, `MultiviewTileFailover` |
| Live Rewind, Keep Recent Channels Live | `core/timeshift/` (`TimeshiftController`, `RewindStoragePolicy`) |
| Frame rate matching, judder | `DisplayFrameRateMatcher` |

Fix it at the lowest layer that is wrong. Read the header comment of a playback class before
changing it: most record a measured failure, the device and date, and an approach that was tried
and removed. Do not bring a removed approach back without new measurements.

## 3. Test first, as a pure class
A decision (stalled or not, wait or walk, hold or play, which cell takes focus, which words show)
goes in a small object with no Android types and its own unit test: `StallOverlayPolicy`,
`LiveNoProgressPolicy`, `ResumeGatePolicy`, `CodecChangeRule`, `TileLive503Policy`, `GuideGridState`.
The holder, the view model and the composable only feed it values and act on the answer.
- Write the failing test first, with the numbers from the log that showed the fault, and name the
  device and date in the class comment, as the existing ones do.
- New logic goes in a new file. Do not grow the large files, and do not split one in passing.

## 4. Check
```bash
./gradlew :app:testGithubDebugUnitTest --tests '*StallOverlayPolicyTest*'   # the tests you touched
./gradlew :app:testGithubDebugUnitTest --tests 'com.aeriotv.android.core.playback.*' --tests 'com.aeriotv.android.core.guide.*' --tests 'com.aeriotv.android.feature.livetv.*' --tests 'com.aeriotv.android.feature.player.*'
bash scripts/verify.sh                                                      # before the PR
```
- Setup failures (JDK 21, `ANDROID_HOME`, the Windows loopback error): the verify skill.
- A change on a path people wait on (launch, the guide's first rows, scrolling, a channel change)
  needs before and after numbers. How to take them: the perf-measure skill. Do not repeat a measurement method here;
  use its.

## 5. On a device
Unit tests cannot show a tune, a stall, judder or TV focus. For any change to the holder, a recovery
rule, the player screen, the mini player or guide focus:
- Use a release-like build (`assembleGithubPerf`), never a debug build, for anything timed.
- Play for ten minutes on one channel and zap ten times, before and after, same device and channel.
  Read the `[TUNE]`, `[PERF]`, `[STALL]`, `[JUDDER]` and `[RECOVER]` lines (live-tv-debugging skill,
  section 3, which also has reference numbers).
- TV work is checked on a TV or a TV emulator with D-pad keys only.
- Never use someone's TV, server or account unless they said so for this task. Ask, and turn the TV
  off afterwards. Never uninstall the app from it: that erases playlists and settings.
- An emulator has no real stream. Say so; do not write "tested" for playback an emulator never played.

## 6. Review
Run on the finished diff, and fix or answer every finding:
- the live-tv-reviewer agent, always;
- the perf-reviewer agent, when a path people wait on changed;
- the live-tv-parity agent, when behavior, wording, guide rules or recovery timing changed.

## 7. The other apps
Live TV exists in the Android, Apple and Roku apps. The guide's rules are shared
(`docs/guide-semantics.md`: change the rule there first, then each app). Much of the player's
recovery was ported from the Apple app and class comments name the Apple commit; a change to a
shared threshold (first-byte budgets, 503 handling, the stall and resume rules) is a change for
Apple too. Say in the PR what each sibling needs. Roku has no device here: its change is checked
by its test harness only, with no screenshots, and its PR says so.

## 8. Guidance and PR
- Update `docs/LiveTV.md`, the two rules and the Live TV skills in the same change when they are now
  wrong or silent about something the next person would get wrong. A new policy class goes in the
  doc's recovery table. Nothing checks these files against
  the code, so a renamed class has to be fixed here by hand.
- One subject per PR. Say what a person saw before and sees now, how it was checked (tests, device,
  build type), what was not checked, the before and after table, and what the other apps need.
- No stream addresses, server names, channel lineups of a real provider, or tokens in code,
  fixtures, screenshots, logs or the PR.
