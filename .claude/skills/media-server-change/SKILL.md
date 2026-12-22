---
name: media-server-change
description: Start here for any change or fix to the media server feature (Plex, Emby, Jellyfin, Seerr, server titles in Movies and TV Shows, watch state shared with a server, sharing server setup between devices). Takes it from the request to a ready PR - where to look, which layer to change, which tests and checks to run, what the Apple and Roku apps need.
---
# Make a media server change

The rules are in `.claude/rules/media-server.md`, the reasons in `docs/MediaServers.md`. This is the
order of work.

## 1. Know what is asked
- Say the behavior in one sentence a person using the app would recognize, with the servers
  involved. Then answer: what happens with no server, with one, with several, with a server that is
  off, and on a second profile? Most faults in this feature were one of those left unasked.
- A visible change (anything but a badge or play button that follows the existing rules) needs the
  maintainer's yes on a mockup first. See the media-server-screens skill.
- For a fault, find the cause first with the media-server-debugging skill. Do not patch the screen
  where it shows.

## 2. Find the place
Read the section of `docs/MediaServers.md` for the area, then search; do not read the large files
whole (`OnDemandViewModel.kt`, `DispatcharrSyncManager.kt`, `DriveSyncManager.kt`, `Navigation.kt`).

| The change is about | Start in | Doc section |
|---|---|---|
| What one server answers or is sent | That server's client and parser; `MediaBrowserParser` for Emby and Jellyfin | 2, 7a, 7b |
| Which titles show, duplicates, matching | `MediaServerLibrary`, `TitleMatcher` | 4 |
| Position, watched marks, next episode | `MediaServerWatch`, `WatchRules`, `ServerContinue`, `WatchProgressViewModel` | 5 |
| A title's page | `TitleDetailParts.kt`, `ServerTitleSource`, `MovieDetailScreen`, `SeriesDetailScreen` | 5a |
| Playing, quality, errors | `ServerPlayViewModel`, `ServerQuality.kt`, the session's `fixFor` | 2, 5 |
| Requests | `SeerrRepository`, `RequestRepository`, `RequestRules` | top of the doc |
| Sign-in, profiles | `MediaServerStore`, `MediaScope`, the kind's provider | 3a, 5 |
| Settings rows, sign-in steps, where the remote goes there | `MediaServerSettingsScreen`, `UserServerSteps.kt`, the kind's settings section | media-server-screens skill |
| What other devices receive | `MediaServerShare`, `SharedSetup`, `UserAccountSync`, `SyncableMarks` | 6 |
| Words and badges | `ServerNaming`, `PlayLabels`, `SourceBadge`, `DetailCopy`, `BadgeKind` | 7 |

Fix it at the lowest layer that is wrong, for every server kind. If only one kind needs it, it goes
in that kind's package. A decision (which copy, which episode, which label) goes in a small pure
object with its own test, not in a composable or a view model.

## 3. Test first
Write the failing test before the fix, at the lowest level that shows it (media-server-mocks skill).
A rule that holds for every kind goes in `ServerScenarios`; one about mixes in `ServerMixTest`; one
about a server that is off or an account that changes in `ServerTroubleTest`.

## 4. Check
```bash
./gradlew :app:testGithubDebugUnitTest --tests '*WatchRulesTest*'    # the tests you touched, while working
./gradlew :app:testGithubDebugUnitTest --tests 'com.aeriotv.android.core.media.*' --tests 'com.aeriotv.android.feature.mediaserver.*'
./gradlew :app:testGithubDebugUnitTest --tests '*BudgetsTest' --tests '*QueryPlanTest' --tests '*AgentGuidanceTest'
./gradlew -Pcoverage :app:testGithubDebugUnitTest :app:createGithubDebugUnitTestCoverageReport    # before the PR
python3 scripts/media-server-coverage.py
```
- Gradle runs on JDK 21. A new worktree has no `local.properties`: set `ANDROID_HOME`. On Windows,
  "Unable to establish loopback connection" goes away with
  `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=<a short folder that exists>`; use `python` where
  `python3` is missing.
- Timing checks (`-Pbench`) fail falsely on a busy machine. Run them alone, twice, before calling a
  change slow or fast.
- For behavior on a screen, use an emulator and the fake server
  (`scripts/fake-emby/fake_emby.py`), on a TV emulator with D-pad keys only. Never use someone's own
  TV, server or account unless they said so for this task.
- If the maintainer asked for no build, or a check could not run, say so in the PR. Never write
  "tested" for something that was not run.

## 5. Review
Run on the finished diff, and fix or answer every finding:
- the media-server-reviewer agent, always;
- the performance-reviewer agent, when a path people wait on changed;
- the media-server-parity agent, when behavior, wording, synced data or a shared cases file changed.

## 6. The other apps
The feature exists in the Android, Apple and Roku apps, with the same behavior and wording. Shared
between them are `sync-cases.json` and `title-match-cases.json` (in
`app/src/test/resources/media-server/`) and `docs/DispatcharrSyncSchema.md`: a change to one is made
in every repo that holds a copy. Devices in one home run different versions, so check what an app
without this change does with new data (doc section 6). When the change could not be tried on a
sibling's device, its PR says so.

## 7. Guidance and PR
- Update `docs/MediaServers.md`, the rule and the skills in the same change when they are now wrong,
  or silent about something the next person would get wrong. A new class that others must go through
  belongs in the doc's map. `AgentGuidanceTest` catches renamed things, not missing ones.
- One subject per PR. Say what a person saw before and sees now, how it was checked, what was not
  checked, the before and after table for a path people wait on, and what the other apps need.
- No tokens, addresses, names or real library contents in code, fixtures, screenshots or the PR.
