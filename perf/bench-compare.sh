#!/bin/bash
# Times a branch and this one on the same machine and fails when this one is slower.
# See docs/Performance.md, section 4.
#
#   perf/bench-compare.sh <branch or commit> [extra Gradle arguments]
#
# The other branch is checked out under build/bench-base and removed at the end. Only committed
# work of the other branch is timed; this one is timed as it is on disk.
set -u
[ $# -ge 1 ] || { echo "usage: $0 <branch or commit> [gradle arguments]"; exit 2; }
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root" || exit 2
base=$(git rev-parse --verify --quiet "$1^{commit}") || { echo "No such branch or commit: $1"; exit 2; }
shift
other="$root/build/bench-base"
cleanup() { git worktree remove --force "$other" 2>/dev/null; git worktree prune; }
trap cleanup EXIT
cleanup
git worktree add --quiet --detach "$other" "$base" || exit 2
# CI has its JDK, and Gradle's plugin site sometimes refuses its machines.
[ -z "${CI:-}" ] || sed -i '/foojay-resolver-convention/d' "$other/settings.gradle.kts"
[ -f local.properties ] && grep '^sdk.dir' local.properties > "$other/local.properties"

time_other() {
    # Its own stored numbers go first, so a recording that fails cannot pass for a fresh one.
    rm -f "$other"/perf/baselines/jvm/*.json
    (cd "$other" && ./gradlew --console=plain :app:testGithubDebugUnitTest --tests '*BenchmarkTest' \
        -PbenchRecord -PbenchAllowSlower "$@")
    if ls "$other"/perf/baselines/jvm/*.json >/dev/null 2>&1; then return 0; fi
    echo "The other branch has no benchmarks: only memory and the drift limit are checked."
}
time_this() {
    ./gradlew --console=plain :app:testGithubDebugUnitTest --tests '*BenchmarkTest' \
        -Pbench "-PbenchBase=$bench_base" "$@"
}
bench_base="$other/perf/baselines/jvm"
command -v cygpath >/dev/null && bench_base=$(cygpath -m "$bench_base")

for round in 1 2; do
    echo "== Round $round: $(git rev-parse --short "$base"), then this branch"
    time_other "$@"
    if time_this "$@"; then echo "== Not slower"; exit 0; fi
done
echo "== Slower in both rounds"
exit 1
