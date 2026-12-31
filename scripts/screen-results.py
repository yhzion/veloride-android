#!/usr/bin/env python3
"""Says what the screen tests did, from the result files of Gradle: screen-results.py DIRECTORY AGAIN

Gradle only names a report that is gone with the machine, and takes a run without any test for a success. This fails then.
Writes the failed tests that may run once more to the file AGAIN."""

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

# What the device said about the app and about what can come between a test and its screen.
TELLING = re.compile(r"joyride|veloride|\bRide\b|ANR|isn't responding|MediaProjection|PowerManager|lowmemorykiller|FATAL|AndroidRuntime", re.I)
LINES = 80
MOST_AGAIN = 3


def main(folder, again):
    passed, failed, crashed = 0, [], False
    for file in sorted(folder.rglob("TEST-*.xml")):
        for case in ET.parse(file).iter("testcase"):
            wrong = [part for part in case if part.tag in ("failure", "error")]
            if not wrong:
                passed += 1
                continue
            failed.append(f"{case.get('classname')}#{case.get('name')}")
            told = (wrong[0].text or wrong[0].get("message") or "").strip()
            # A crash says nothing about itself, and the tests after it never ran.
            crashed = crashed or not told
            print(f"Failed {failed[-1]}", told or "The app or the test run crashed.", sep="\n")
            for log in folder.rglob(f"logcat-{case.get('classname')}-{case.get('name')}.txt"):
                lines = [line for line in log.read_text(errors="replace").splitlines() if TELLING.search(line)]
                print("::group::Device log", *(line[:400] for line in lines[-LINES:]), "::endgroup::", sep="\n")
    print(f"{passed} passed, {len(failed)} failed")
    again.write_text("" if crashed or len(failed) > MOST_AGAIN else "".join(f"{name}\n" for name in failed))
    return 0 if passed and not failed else 1


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    sys.exit(main(Path(sys.argv[1]), Path(sys.argv[2])))
