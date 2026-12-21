#!/usr/bin/env python3
"""Media server coverage gate for the Android unit tests.

Reads the JaCoCo XML that `./gradlew -Pcoverage :app:createGithubDebugUnitTestCoverageReport`
writes, prints line coverage for each media server area, and fails when an area is below its floor.

Usage: python3 scripts/media-server-coverage.py [report.xml] [--summary FILE]
"""
import sys
import xml.etree.ElementTree as ET

REPORT = "app/build/reports/coverage/test/github/debug/report.xml"

# Area name -> (package prefixes, minimum line coverage %). Raise a floor when coverage rises;
# never lower one to make a change pass.
AREAS = {
    "Plex and Seerr clients, parsers, rules": (
        ["com/aeriotv/android/core/media/plex", "com/aeriotv/android/core/media/seerr",
         "com/aeriotv/android/core/media/state", "com/aeriotv/android/core/media/match",
         "com/aeriotv/android/core/media/requests", "com/aeriotv/android/core/media/server"],
        95.0,
    ),
    "Emby client, parser, rules": (["com/aeriotv/android/core/media/emby"], 95.0),
    "Jellyfin client, parser, rules": (["com/aeriotv/android/core/media/jellyfin"], 95.0),
    "Sync and sharing": (["com/aeriotv/android/core/media/share"], 95.0),
    "Media server core": (["com/aeriotv/android/core/media"], 90.0),
    "Media server screens' logic": (["com/aeriotv/android/feature/mediaserver"], 85.0),
}


def counters(pkg):
    covered = missed = 0
    for cls in pkg.findall("class"):
        for c in cls.findall("counter"):
            if c.get("type") == "LINE":
                covered += int(c.get("covered"))
                missed += int(c.get("missed"))
    return covered, missed


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    summary = None
    if "--summary" in sys.argv:
        summary = sys.argv[sys.argv.index("--summary") + 1]
        args = [a for a in args if a != summary]
    path = args[0] if args else REPORT
    root = ET.parse(path).getroot()
    packages = {p.get("name"): counters(p) for p in root.findall("package")}

    rows, failed = [], []
    for area, (prefixes, floor) in AREAS.items():
        cov = mis = 0
        for name, (c, m) in packages.items():
            # "Media server core" is the package itself only; sub-packages have their own areas.
            exact = area == "Media server core"
            if any((name == p) if exact else (name == p or name.startswith(p + "/")) for p in prefixes):
                cov += c
                mis += m
        total = cov + mis
        pct = 100.0 * cov / total if total else 100.0
        ok = pct + 1e-9 >= floor
        rows.append((area, cov, total, pct, floor, ok))
        if not ok:
            failed.append(area)

    lines = ["| Area | Lines covered | Coverage | Floor |", "|---|---|---|---|"]
    for area, cov, total, pct, floor, ok in rows:
        lines.append(f"| {area} | {cov}/{total} | {pct:.1f}% {'' if ok else '(below floor)'} | {floor:.0f}% |")
    print("\n".join(lines))
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write("### Media server coverage\n\n" + "\n".join(lines) + "\n")
    if failed:
        print("\nBelow floor: " + ", ".join(failed))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
