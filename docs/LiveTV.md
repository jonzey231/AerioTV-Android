# Live TV and live playback: a map

For agents and people changing the guide, a channel change, or what the player does when a stream
misbehaves. It says where things are and which class decides what; the code and each class's header
comment hold the detail and the measurements. Rules: `.claude/rules/guide.md`,
`.claude/rules/playback.md`. Guide rules shared with the Apple app: `docs/guide-semantics.md`.
How to work: the live-tv-change, live-tv-debugging and live-tv-screens skills.

Paths are under `app/src/main/java/com/aeriotv/android/`.

## 1. From a key press to the first frame

1. **Press.** A zap (D-pad Up or Down, number entry), a pick in the channel list or recents
   (`feature/player/PlayerScreen.kt`), or Select in the guide (`Navigation.kt`, when the tune starts in the
   mini player). Each calls `AerioExoPlayerHolder.markTunePress` first, so the
   trace starts at the real key event: `[TUNE] press`.
2. **Skip or tune.** If the holder already plays that channel and is not idle, nothing is opened
   (`[TUNE] prime skipped`). With Keep Recent Channels Live, a kept buffer is adopted with no new
   request (`AerioExoPlayerHolder.playRetainedLive`).
3. **`AerioExoPlayerHolder.playUrl`.** Bumps `primeGeneration` (every delayed job of the old tune is now stale), resets the watchdog, picks the learned start buffer for the channel
   (`GateSwitchingLoadControl` swaps it on the running player, no rebuild), builds the source and
   prepares. `[TUNE] playUrl`.
4. **The source.** A live raw-TS URL becomes a progressive source over the holder's own HTTP stack
   with a custom extractor chain: `safeTsExtractor` (survives corrupt audio headers), inside
   `SpliceResetTsExtractor` (a server-side switch handled as a fresh start, no new GET), inside
   `AudioOnlyTrackGuard` (a declared video track that never sends a picture), inside
   `ContinuousTsExtractor` (one timeline across the switch). HLS
   and DASH take Media3's own sources. Load errors go through `Live503LoadErrorPolicy`, so Media3
   never retries a 503 by itself.
5. **Open.** `LiveConnectionRegistry` holds the request (at most 3 s) until no other connection to
   the same channel is open; `StreamGate` refuses it while the server is rate-limiting. `[TUNE] open`.
6. **First byte.** `[TUNE] firstByte`. Until it arrives `LiveStreamFailover` counts the silence.
7. **Ready, first frame.** `[TUNE] ready`, then `[TUNE] press->firstFrame` with the whole
   breakdown. An audio-only channel counts its first audio as the first frame.

`PlaybackTracer` (`core/playback/PlaybackTrace.kt`) writes all of this in release builds and never
changes playback. Reading it, and what healthy numbers look like: the live-tv-debugging skill.

## 2. One player

- `AerioExoPlayerHolder` is a process singleton holding the one `ExoPlayer` for the main picture. It
  survives the player screen, the mini player and channel changes: screens detach the surface
  (`AerioExoPlayerHolder.detach`), and only an explicit close destroys it.
- The picture is one view for the activity's lifetime, `PersistentExoWindow`, mounted above the
  navigation host. `ExoWindowState` says hidden, fullscreen or mini; only size and position change.
  `MiniPlayerSession` remembers what the mini player shows.
- One connection per playing channel. A second GET makes a new client on the server and can hit a
  stream limit or a 503. Everything that could be solved by reopening is solved on the kept
  connection where possible (a stream switch, a re-tune to a kept channel).
- Multiview is the exception: each tile owns a player and its own `LiveStreamFailover`
  (`feature/multiview/MultiviewScreen.kt`), registered in `MultiviewTilePlayers`, with tile rules in
  `TileLive503Policy` and `TileLiveCalls`.
- Live Rewind tees the same bytes to disk (`TimeshiftController`); it never opens its own stream.

## 3. The recovery ladder

The holder's watchdog ticks once a second (`startWatchdog`); error callbacks arrive in its player
listener. The holder acts; a pure, unit-tested class decides. Every action logs `[RECOVER]`.

| Situation | Decided by | What happens |
|---|---|---|
| Connected but no bytes at the start | `LiveStreamFailover` (silence, not elapsed time; 28 s on a first tune, 12 s per later step, longer on a channel learned to start slowly) | Dispatcharr admin account: walk the channel's streams with change_stream on the kept connection. Others: "Reconnecting" status, then the rows below |
| Nothing decoded after a tune | `LiveNoProgressPolicy` | Bytes flowing: a local decoder fault, rebuild the player. True silence: walk, or one reload, then unavailable |
| No video frame, sound playing | the watchdog's no-frame steps | reload, then recreate the player; a dead surface rebuilds player and surface |
| Should "Reconnecting" show | `StallOverlayPolicy` | Status only; never by itself a reload |
| Buffer ran dry mid-play | `ResumeGatePolicy` | Hold until a cushion is back, or play on at once when the feed is below real time; the stall teaches the next tune's start buffer |
| Playhead and ingest both stale | the watchdog's stale check | In-place reload, at most three in a row |
| 503 | `Dispatcharr503` | "Channel is stopping": wait and retry the same URL within a budget. Anything else: walk or the standing retry |
| Connection limit (the server's exact 429 or 503 text) | `DispatcharrConnectionLimit` | A notice with Retry. No automatic retry, no walk |
| Rate limit, API key lockout, rejected key | `StreamGate`, `StreamAuth` | A countdown and one retry, or a notice |
| Stream ended cleanly | `StreamEndVerifier` | Reconnect on a growing backoff; stop only when the account is proved to be at its limit |
| Server switched the stream under the connection | `ContinuousTsExtractor`, `SpliceControl`, `ResumeGatePolicy.SwitchWindow` | Timestamps rebased, old buffer skipped, reloads suppressed while the switch settles |
| Video codec type changed across a switch | `CodecChangeRule` | Never in place: stop, wait for the decoder to release, settle, prepare again |
| Vendor codec process died | `CodecHalRecovery` | Settle, rebuild in the same mode, at most twice in 30 s |
| Declared video never arrives | `AudioOnlyGraceRule`, `AudioOnlyChannelMemory` | Drop the silent track and play audio; restart as video if a picture appears |
| A multiview tile's 503 | `TileLive503Policy` | The tile's own ladder |

Every rung ends somewhere a person can see: a status line (`AerioExoPlayerHolder.liveStatusText`,
drawn by `LiveFailoverStatusOverlay`), the connection notice, or `markStreamUnavailable`, which
stops the player and shows Channel Unavailable with a 5 s auto-retry owned by the holder (so it
runs in the background too) and a manual Retry. Words come from `PlaybackFailureCopy`.

Invariants across the ladder:
- A delayed action checks it still belongs to the same tune (`primeGeneration`, the channel id, a retry generation) before acting. A zap or close must leave nothing that can fire later.
- Budgets are counted (reloads, rebuilds, walk steps, 503 retries). Nothing retries without end
  except the visible unavailable retry.
- Two recoveries do not overlap: reloads are suppressed inside a switch window, a notice blocks
  re-priming until Retry.
- A bursty feed is normal on some proxies (seconds without bytes, then a burst). Only falling
  behind real time over minutes is starvation.

## 4. Launch

On a cold launch the guide paints channel rows with programs from what is on disk, and the network
refresh lands behind it without moving anything. `PlaylistViewModel.kt` does it in steps: cached
channel snapshot, a paint hold with a timeout, the first 60 then 300 channels' programs in a quick
window, the rest in chunks around the viewport, then the refresh. Measure before and
after any change on that path (the perf-measure skill, "Guide loading").

## 5. Where the guide's data comes from

- **Channels**: `PlaylistRepository.kt` fetches by source kind (Dispatcharr lists, Xtream Codes API,
  a streamed M3U through `M3UParser`), stores a snapshot per playlist and profile scope
  (`ChannelSnapshotDao`), and the view model holds the list. Order and groups:
  `feature/livetv/DisplayChannels.kt`.
- **Programs**: for Dispatcharr the server's grid plus XMLTV sources, merged in the order of
  `docs/guide-semantics.md` section 3; otherwise the playlist's XMLTV. Parsed as a stream
  (`core/parser/`), matched to channels once at ingest (`GuideMatchMaps`), deduplicated
  (`GuideMerge`), saved (`EpgProgrammeDao`).
- **Identity**: every channel has one canonical id; `GuideIdentityHash` over the loaded ids decides
  whether the stored guide still belongs to this channel list.
- **Reading**: `GuideCatalog` holds a `GuideIndex` per channel; the grid reads cells and holes from
  it and never sorts or groups on the main thread.
- **Drawing and focus**: `GuideGridState` owns focus and the timeline; `GuideGrid.kt` draws visible
  rows in one pass each; `GuideScreen.kt` decides loading, empty and error states.

## 6. Known gaps

- No test plays a stream: the holder and its watchdog are covered only by the pure rules they call
  and by device sessions.
- Rough edges in what people see: the live-tv-screens skill keeps the dated list.
