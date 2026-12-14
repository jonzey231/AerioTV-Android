#!/usr/bin/env bash
# Style check plus unit tests, printing only what failed. Full Gradle output: build/verify.log
# Usage: scripts/verify.sh [--quick] [--tests PATTERN]
# Env: VERIFY_BASE (ref to compare against), VERIFY_GRADLE_ARGS (extra Gradle arguments)
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2

quick=0
pattern=""
while [ $# -gt 0 ]; do
  case "$1" in
    --quick) quick=1 ;;
    --tests) pattern="${2:?--tests needs a pattern}"; shift ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

status=0

# Em dashes on lines this branch adds, including uncommitted and untracked files.
base="${VERIFY_BASE:-}"
if [ -z "$base" ]; then
  for ref in upstream/main origin/main main; do
    if git rev-parse --verify -q "$ref" >/dev/null; then base="$ref"; break; fi
  done
fi
from="$(git merge-base "${base:-HEAD}" HEAD 2>/dev/null || echo HEAD)"
dash=$'\xe2\x80\x94'
hits="$(
  git diff -U0 --no-color "$from" -- . |
    awk -v d="$dash" '/^\+\+\+ /{f=substr($0,7); next} /^\+/ && index($0,d){print f": "substr($0,2)}'
  git ls-files --others --exclude-standard -z | xargs -0 -r grep -IHn -- "$dash" 2>/dev/null
)"
if [ -n "$hits" ]; then
  echo "FAIL style: em dash (U+2014) in added lines:"
  printf '%s\n' "$hits" | head -20 | cut -c1-200
  status=1
fi

if [ -n "$pattern" ]; then
  tasks=(:app:testGithubDebugUnitTest --tests "$pattern")
elif [ "$quick" = 1 ]; then
  tasks=(:app:testGithubDebugUnitTest)
else
  tasks=(:app:testGithubDebugUnitTest :app:testPlayDebugUnitTest)
fi

mkdir -p build
log=build/verify.log
# shellcheck disable=SC2086
if ./gradlew --console=plain --continue ${VERIFY_GRADLE_ARGS:-} "${tasks[@]}" >"$log" 2>&1; then
  echo "OK tests: ${tasks[*]}"
else
  echo "FAIL build or tests. Summary (full log: $log):"
  grep -E -A3 '^e: |FAILED$|^\* What went wrong|tests completed' "$log" | cut -c1-240 | head -60
  status=1
fi
exit $status
