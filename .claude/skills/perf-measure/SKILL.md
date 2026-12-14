---
name: perf-measure
description: Measure app startup, UI frames and playback smoothness before and after a performance change.
---
# Measure performance

Measure before changing anything and again after, on the same device. Put both numbers in the PR
description (and in `docs/perf/README.md` if the repository has it). Never estimate a number that was not measured. No device connected
(`adb devices -l` is empty) means ask the user, not skip.

## Build
```bash
./gradlew :app:assembleGithubPerf
adb -s SERIAL install -r app/build/outputs/apk/github/perf/app-github-perf.apk
adb -s SERIAL shell am force-stop com.aeriotv.android
```
`perf` is release settings signed with the debug key, so it installs over a debug build without
erasing app data. Never measure frame timing on a debug build.

## Playback session
`adb -s SERIAL logcat -G 32M`, play 10 minutes, then read:
```bash
bash scripts/device-logs.sh -s SERIAL -g 'AerioTrace|AerioFpsMatch'
```
(Without that script: `adb -s SERIAL logcat -d -s AerioTrace AerioFpsMatch`.)
- `[PERF]` every 15 s: fps, max frame gap, processing offset
- `[JUDDER]`: count the lines
- `[STALL]`: rebuffers
- `[TUNE] firstByte +Nms`: press to first byte
- `AerioFpsMatch`: the frame rate class chosen

GC count: `adb -s SERIAL logcat -d --pid=$(adb -s SERIAL shell pidof com.aeriotv.android) | grep -c "GC freed"`.

## Guide loading
```bash
adb -s SERIAL logcat -d | grep -E "\[STARTUP\] refresh|\[GUIDE\] first paint"
```
A channel and guide refresh can run right after launch and compete with the stored guide read, so
note whether one was running and take at least three runs before comparing.

## Memory and crashes
`adb -s SERIAL shell dumpsys meminfo com.aeriotv.android`, and count `OutOfMemoryError` in the
app's log. Low-memory TVs can finish a session with no crash and still be throwing it.

## Keep the device's data
Install with `adb install -r` and never uninstall without asking: that erases the playlists and
settings on someone's TV. Instrumented tests can uninstall the app too. A screenshot taken during
playback can show black blocks where the video is; ask the person watching before calling it a fault.

## Cold start
Fresh `adb install -r`, wait 30 s, then 10 runs of
`adb shell am force-stop com.aeriotv.android` and
`adb shell am start -W -n com.aeriotv.android/.MainActivity`. Take the median `TotalTime`.

## Compose stability
```bash
./gradlew :app:assembleGithubRelease -PcomposeReports
```
Reports land in `app/build/compose_reports/`.
