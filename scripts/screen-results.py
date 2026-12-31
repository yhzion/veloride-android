#!/usr/bin/env python3
"""Says what the screen tests did, from the result files of Gradle: screen-results.py DIRECTORY

Gradle only names a report that is gone with the machine, and takes a run without any test for a success. This fails then."""

import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def main(folder):
    passed, failed = 0, 0
    for file in sorted(folder.rglob("TEST-*.xml")):
        for case in ET.parse(file).iter("testcase"):
            wrong = [part for part in case if part.tag in ("failure", "error")]
            if not wrong:
                passed += 1
                continue
            failed += 1
            print(f"Failed {case.get('classname')}#{case.get('name')}")
            print((wrong[0].text or wrong[0].get("message") or "").rstrip())
    print(f"{passed} passed, {failed} failed")
    return 0 if passed and not failed else 1


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(Path(sys.argv[1])))
