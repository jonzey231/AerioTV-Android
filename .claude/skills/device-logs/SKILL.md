---
name: device-logs
description: Install a build on an Android phone or TV and read its logs. Use for playback, casting, guide or crash problems, or to confirm behavior on a real device.
---
# Device logs

Never dump raw `adb logcat`: it is huge and can contain playlist credentials. Use the script, which
limits output to this app and redacts credentials.

```bash
adb devices -l                                   # pick the serial first
adb -s SERIAL logcat -G 32M                      # before a playback session
bash scripts/device-logs.sh -s SERIAL --clear    # then reproduce
bash scripts/device-logs.sh -s SERIAL -g 'AerioCast|CastReceiver' -n 150
```

Options: `-p` package (for a side-by-side build), `-g` regex filter, `-n` maximum lines (default 150).

Install: `./gradlew :app:assembleGithubDebug`, then
`adb -s SERIAL install -r app/build/outputs/apk/github/debug/app-github-debug.apk` and
`adb -s SERIAL shell am force-stop com.aeriotv.android` before relaunching. A signature mismatch
needs an uninstall, which erases app data: ask first.

Redaction is pattern based. Look over lines before pasting them into an issue or PR.
