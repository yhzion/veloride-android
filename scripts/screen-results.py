#!/usr/bin/env python3
"""Says what the screen tests did, from the result files of Gradle: screen-results.py DIRECTORY

Fails if a test failed or if there are no results, so that a run without tests is not a success."""

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def reason(folder, test):
    """Why a test was skipped. The result file doesn't tell, the log of the test does."""
    for log in folder.rglob(f"logcat-{test}.txt"):
        found = re.search(r"AssumptionViolatedException: (.*)", log.read_text(errors="replace"))
        if found:
            return found[1]
    return "no reason given"


def main(folder):
    passed, failed, skipped = 0, [], []
    for file in sorted(folder.rglob("TEST-*.xml")):
        for case in ET.parse(file).iter("testcase"):
            name = f"{case.get('classname')}-{case.get('name')}"
            wrong = [part for part in case if part.tag in ("failure", "error")]
            if wrong:
                failed.append((name, wrong[0].text or wrong[0].get("message") or ""))
            elif case.find("skipped") is not None:
                skipped.append((name, reason(folder, name)))
            else:
                passed += 1
    for name, why in skipped:
        print(f"Skipped {name}: {why}")
    for name, stack in failed:
        print(f"Failed {name}\n{stack.rstrip()}")
    print(f"{passed} passed, {len(failed)} failed, {len(skipped)} skipped")
    return 0 if passed and not failed else 1


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(Path(sys.argv[1])))
