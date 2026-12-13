#!/usr/bin/env python3
"""Fails unless every ESPHome interop test really ran (CP2 of #38).

Usage: check-interop-results.py EXPECTED_COUNT

A JUnit test that is skipped counts as passed, so a green Gradle run does not show that the real
aioesphomeapi client ran. This reads the test report that Gradle wrote and fails when the number of
tests is not EXPECTED_COUNT, when any test was skipped, or when any test failed or errored.
"""

import sys
import xml.etree.ElementTree as ET

REPORT = (
    "app/build/test-results/testDebugUnitTest/"
    "TEST-com.tpn.displaylauncher.esphome.server.EsphomeInteropTest.xml"
)


def main() -> int:
    if len(sys.argv) != 2 or not sys.argv[1].isdigit():
        print(__doc__, file=sys.stderr)
        return 2
    expected = int(sys.argv[1])
    try:
        root = ET.parse(REPORT).getroot()
    except (OSError, ET.ParseError) as error:
        print(f"FAILED: cannot read {REPORT}: {error}", file=sys.stderr)
        return 1

    cases = list(root.iter("testcase"))
    ran = [
        case
        for case in cases
        if case.find("skipped") is None and case.find("failure") is None and case.find("error") is None
    ]
    skipped = [case.get("name") for case in cases if case.find("skipped") is not None]
    broken = [
        case.get("name")
        for case in cases
        if case.find("failure") is not None or case.find("error") is not None
    ]

    print(f"interop tests: {len(cases)} found, {len(ran)} passed, {len(skipped)} skipped, {len(broken)} failed")
    problems = []
    if len(cases) != expected:
        problems.append(f"expected {expected} tests, found {len(cases)}")
    if skipped:
        problems.append(f"skipped: {skipped}")
    if broken:
        problems.append(f"failed: {broken}")
    if len(ran) != expected:
        problems.append(f"expected {expected} tests to pass, {len(ran)} did")
    if problems:
        print("FAILED: " + "; ".join(problems), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
