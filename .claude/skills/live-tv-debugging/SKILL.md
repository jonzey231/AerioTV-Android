---
name: live-tv-debugging
description: Find the cause of a Live TV or live playback fault from what a person sees - a channel that will not start or stays black, a false or missing "Reconnecting", judder, sound with no picture, a decoder fault, a picture that freezes or jumps when the server switches streams, a guide that is blank or late, a TV remote that loses focus, a slow channel change. Use before changing code for any such report, and to read [TUNE], [PERF], [FEED], [JUDDER], [STALL], [FAILOVER] and [RECOVER] log lines.
---
# Debug a Live TV or playback fault

Do not guess, and do not blame the server, the provider or the person's setup: the app tolerates
what the server sends (`CLAUDE.md` rule 5). Prove the cause with a log line or a failing test, then
fix it (live-tv-change skill). The map of the tune path and the recovery ladder is `docs/LiveTV.md`.

## 1. Pin it down
Which device and Android version; TV or phone; Dispatcharr (admin or standard account), Xtream
Codes or plain M3U; one channel or all; a first tune after launch or a later zap; fullscreen, mini
player or a multiview tile; how long into playback; whether another device was watching on the
same account. Then get the log of one occurrence. A fault that cannot be seen in a log is not yet
understood.

## 2. From what is seen to the code
| Seen | Look at | Log lines |
|---|---|---|
| Channel does not start: spinner, then "Channel Unavailable" | `LiveStreamFailover` (silent-start deadline, stream walk), `LiveNoProgressPolicy`, the holder's `markStreamUnavailable` | `[TUNE]` stops before `firstByte`; `[FAILOVER]`; `[NO-DATA]`; `[UNAVAILABLE]` |
| A 503 from Dispatcharr | `Dispatcharr503` (two meanings: "stopping", retry the same URL; anything else, move on), `Live503LoadErrorPolicy`, the holder's `handleLive503`; tiles: `TileLive503Policy` | `[RECOVER] 503 reason=`, `[FAILOVER] 503 reason=` |
| Connection limit card, or a stream that ends and is not retried | `DispatcharrConnectionLimit` (only the server's exact 429 and 503 texts), `StreamEndVerifier` (clean end at the limit), `ConnectionLimitCard` | `[LIMIT]`, `[RECOVER] clean end`, `[RECOVER] connection limit` |
| "Too many requests", a countdown before the stream opens | `StreamGate` (rate limit and API key lockout), `StreamAuth` (rejected key) | `[RATE]`, tag AerioStreamGate |
| Black screen with sound, or black after a channel change | the watchdog's no-frame steps (`forceReload`, `recreateForBlackScreen`, `rebuildPlayerAndSurface`), `PersistentExoWindow` | `[BLACKSCREEN]`, `[RECOVER] surface dead`, `[SURFACE]` |
| "Reconnecting" flashes on a healthy channel | `StallOverlayPolicy` (the frozen clock starts when playback was told to run, not at the tune) | `[STALL] playback stalled` followed within a second by `[STALL] cleared` |
| Frozen picture and no "Reconnecting" | `StallOverlayPolicy.isStalled`, the thresholds beside `STALL_OVERLAY_FROZEN_MS` in the holder | `[PERF]` shows pos not moving, no `[STALL]` |
| Long pause after a stall, or playback that will not resume | `ResumeGatePolicy` (may a hold arm, when must it end) | `[HOLDBACK] resume gate armed / released / skipped` |
| Judder, uneven motion | `DisplayFrameRateMatcher` (did the display follow the content rate), GC pauses | `[JUDDER]`, `[PERF] render= maxGap= dropped=`, tag AerioFpsMatch |
| Sound but no picture on a channel that has video; radio channel that spins | `AudioOnlyGraceRule` (when a silent video track is dropped), `AudioOnlyTrackGuard`, `AudioOnlyChannelMemory` | `[AUDIO-ONLY]` |
| Decoder error, picture gone after a codec change, all tiles die at once | `CodecChangeRule` (a codec type change is never done in place), `CodecHalRecovery` (vendor codec process died) | `[CODEC]`, `[RECOVER] codec` |
| Picture freezes, jumps or goes green when the server switches streams | `ContinuousTsExtractor` (rebases time across a source change), `SpliceResetTsExtractor`, `SwitchSkipMediaSource`, `ResumeGatePolicy.SwitchWindow` | `[SWITCH]` |
| A corrupt audio frame reconnects the stream | `safeTsExtractor` | `[TS-AUDIO` |
| Guide blank, late, or names without programs at launch | the launch steps in `PlaylistViewModel.kt` | `[LAUNCH]`, `[STARTUP]`, `[GUIDE]`, `guide batch:` |
| Programs on the wrong channel, or none for one channel | `GuideMatchMaps`, `GuideMerge`; `docs/guide-semantics.md` sections 1 to 3 | none: reproduce in `GuideMergeTest` or `GuideIdentityTest` with the two channels' ids |
| TV remote focus lost, or jumping by itself | `TvFocusTrace`, `GuideGridState` (the grid is the only focus owner), `EmptyGroupNotice` (why an empty grid needs a focusable node) | tag AerioFocus: `[FOCUS]`, `[KEY]`, `[ANCHOR]`, `[RESTORE]` |
| Slow channel change | the `[TUNE]` breakdown below; `LiveConnectionRegistry` (waits for the old connection), `GateSwitchingLoadControl`, the learned start buffer | `[TUNE] press->firstFrame`, `[SINGLE-CONN]`, `[HOLDBACK] start gate` |
| Failure text names a server or shows a raw error | `PlaybackFailureCopy`, `PrePlayFailure`; guide and list errors: `PlaylistViewModel.kt` | `[FAILURE]` has the category |

## 3. Reading the trace
`PlaybackTracer` (`PlaybackTrace.kt`) ships in release builds and only observes. One tag:
```bash
bash scripts/device-logs.sh -s SERIAL -g 'AerioTrace|AerioExoPlayer|AerioFpsMatch' -n 300
```
One tune, in order. Every `+N ms` counts from the key press:
- `[TUNE] press ch=` the real key event (zap, number entry, list or guide pick).
- `[TUNE] playUrl +N url-kind=` the holder took the URL. Time before this is the app's own: the
  screen, releasing the last stream, a player rebuild.
- `[TUNE] open +N` the request went out. `[TUNE] firstByte +N` the server's first byte: the gap
  from open is the server and the provider, not the app.
- `[TUNE] format` size, declared rate, codec, decoder. `[TUNE] ready +N` the player has enough.
- `[TUNE] press->firstFrame Nms | playUrl= open= firstByte= ready= frame=` the summary. Compare
  these, never a stopwatch.

Steady playback, one pair every 15 s while playing:
- `[PERF] stalls= dropped=+new(total) buffered= liveOffset= bw= pos= render= maxGap= procOffset=`.
  `render` is frames drawn per second, `maxGap` the longest time between two frames.
- `[FEED] Nkbps avg over 30s, worst gap Nms without bytes`, and `[FEED] gap Nms without bytes` when
  one gap passes 2 s.
- `[JUDDER] max frame gap Nms (K gaps > Tms)` a frame came later than 2.5 frame intervals (never in
  the first 2 s of a tune); `[JUDDER] audio underrun`.
- `[STALL] at +N pos= buffered= liveOffset=` a rebuffer after the first frame, then `[STALL]
  recovered after Nms`. The holder adds `[STALL] playback stalled`, `starving`, `fed`, `cleared` for
  the "Reconnecting" overlay.
- `[FAILOVER]` every step of the stream walk and its silent-start budget.
- `[RECOVER] <what> ch=` every action a watchdog or error handler took: reload, re-prime, rebuild,
  stop. No `[RECOVER]` line means nothing acted.

## 4. What healthy looks like
Measured 2026-12-22, Chromecast HD, Dispatcharr, release build:
- Press to first frame 1.8 to 2.5 s on a warm zap, 4.0 to 6.7 s on the first tunes after launch.
  The server's first byte was 1.4 to 3.1 s of that.
- A 7-minute session: 0 stalls, 0 dropped frames, render 30.5 fps, one 121 ms judder line that
  coincided with a 76 ms GC pause.
- This proxy delivers in bursts: gaps of 8 to 10 s without bytes are routine and the buffer swings
  between 5 and 14 s. That is normal there and not a fault by itself. A feed is starved only when it
  falls behind real time over minutes.

Numbers from another device, server or build type are not comparable. Take your own before and after.

## 5. Capture
- The device-logs skill installs a build and reads its log. Never dump raw logcat: it is huge and can
  hold playlist credentials. Read every line before it goes into an issue or PR.
- A timed session: the perf-measure skill, "Playback session". Raise the log buffer
  first, play ten minutes, zap ten times.
- Ask before using someone's TV, every time, and turn it off when done. Never uninstall the app.

## 6. Before you call it fixed
- A unit test of the pure class fails without the fix, with the numbers from the log.
- The same log lines, taken after the fix on the same device and channel, show the fault gone and
  nothing else moved: tune time, stalls, judder count.
- The same mistake is not in the multiview tile path, the mini player, or the Apple app's player.
- Every way the fault can end still shows a person something: a status line, a card, or a picture.
