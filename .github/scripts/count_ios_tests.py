"""Says how many iOS tests each module ran, and fails if a module that has them ran none.

Gradle fails by itself when it finds no test, but not when all of them are skipped. A module has iOS tests
when Kotlin built a test program for it, wherever its sources are.

Usage: count_ios_tests.py <test task>...    for example :sab:protocol:iosSimulatorArm64Test
"""
import os
import sys
from pathlib import Path
from xml.etree import ElementTree


def count(results):
    ran = failed = 0
    for report in results.glob("TEST-*.xml"):
        suite = ElementTree.parse(report).getroot()
        tests, skipped, failures, errors = (
            int(suite.get(name, 0)) for name in ("tests", "skipped", "failures", "errors")
        )
        ran += tests - skipped
        failed += failures + errors
    return ran, failed


def main(tasks):
    rows = ["| Module | iOS tests run | Failed |", "|---|---|---|"]
    empty = []
    for task in tasks:
        module, name = task.rsplit(":", 1)
        build = Path(*module.split(":")) / "build"
        ran, failed = count(build / "test-results" / name)
        has_tests = any((build / "bin").glob("iosSimulatorArm64/*/*.kexe"))
        if has_tests and not ran:
            empty.append(module)
        rows.append(f"| `{module}` | {ran if ran or has_tests else 'no tests built'} | {failed} |")

    summary = "\n".join(rows)
    print(summary)
    if path := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(path, "a", encoding="utf-8") as file:
            file.write(f"\n{summary}\n")
    for module in empty:
        print(f"::error title=No iOS test has run::{module} has iOS tests and none of them ran.")
    return 1 if empty else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
