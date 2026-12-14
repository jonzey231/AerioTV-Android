#!/usr/bin/env bash
# This app's logcat lines, filtered, capped and with credentials redacted.
# Usage: scripts/device-logs.sh [-s SERIAL] [-p PACKAGE] [-g REGEX] [-n LINES] [--clear]
#        scripts/device-logs.sh --redact   (redact stdin)
set -uo pipefail

# Same patterns as core/debug/LogSanitizer.kt.
redact() {
  perl -pe '
    s{(://)[^/\@\s]+\@}{$1***\@}g;
    s{(/(?:live|movie|series|timeshift)/)[^/\s]+/[^/\s]+(/)}{$1***/***$2}gi;
    s{\b((?:Authorization|X-API-Key|Cookie|Set-Cookie|Proxy-Authorization)\s*:\s*)[^\r\n]+}{$1***}gi;
    s{\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\b}{eyJ***}g;
    s{"(access|refresh|token|api[_-]?key|password|secret|auth)"\s*:\s*"[^"]+"}{"$1":"***"}gi;
    s{\b(Bearer|ApiKey|Api-Key|Token)\s+[A-Za-z0-9._=-]{8,}}{$1 ***}gi;
    s{([?&](?:api[_-]?key|key|token|auth|authkey|sig|signature|password|pass|pwd|secret|hash|username|user)=)[^&\s]+}{$1***}gi;
  '
}

serial=""
package=com.aeriotv.android
filter=""
lines=150
clear=0
while [ $# -gt 0 ]; do
  case "$1" in
    -s) serial="${2:?}"; shift ;;
    -p) package="${2:?}"; shift ;;
    -g) filter="${2:?}"; shift ;;
    -n) lines="${2:?}"; shift ;;
    --clear) clear=1 ;;
    --redact) redact; exit ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

adb="$(command -v adb || echo "${ANDROID_HOME:-${LOCALAPPDATA:-}/Android/Sdk}/platform-tools/adb")"
run() { "$adb" ${serial:+-s "$serial"} "$@"; }

if ! run get-state >/dev/null 2>&1; then
  echo "No single ready device. Pass -s SERIAL. Devices:" >&2
  "$adb" devices -l >&2
  exit 1
fi

if [ "$clear" = 1 ]; then run logcat -c && echo "cleared"; exit; fi

pid="$(run shell pidof -s "$package" | tr -d '\r')"
if [ -z "$pid" ]; then
  echo "$package is not running. Recent crashes:"
  run logcat -d -b crash | redact | tail -n "$lines" | cut -c1-300
  exit
fi

run logcat -d -v time --pid="$pid" |
  { if [ -n "$filter" ]; then grep -E -- "$filter"; else cat; fi; } |
  redact | tail -n "$lines" | cut -c1-300
