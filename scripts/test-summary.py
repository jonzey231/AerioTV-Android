#!/usr/bin/env python3
"""Summarise JUnit XML results as Markdown: totals, media server totals, and every failure.

Usage: python3 scripts/test-summary.py app/build/test-results/testGithubDebugUnitTest
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET

MEDIA = ("com.aeriotv.android.core.media", "com.aeriotv.android.feature.mediaserver")


def main():
    folder = sys.argv[1]
    total = failed = skipped = media = media_failed = 0
    failures = []
    for path in sorted(glob.glob(os.path.join(folder, "*.xml"))):
        suite = ET.parse(path).getroot()
        for case in suite.iter("testcase"):
            cls = case.get("classname", "")
            total += 1
            is_media = cls.startswith(MEDIA)
            media += is_media
            if case.find("skipped") is not None:
                skipped += 1
            problem = case.find("failure") if case.find("failure") is not None else case.find("error")
            if problem is not None:
                failed += 1
                media_failed += is_media
                message = (problem.get("message") or "").strip().splitlines()[:3]
                failures.append(f"- `{cls}.{case.get('name')}`: " + " / ".join(message))
    print("### Unit tests\n")
    print(f"- All: {total} run, {failed} failed, {skipped} skipped")
    print(f"- Media server: {media} run, {media_failed} failed\n")
    if failures:
        print("#### Failures\n")
        print("\n".join(failures[:100]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
