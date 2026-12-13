#!/usr/bin/env python3
"""Print the CHANGELOG.md section for a version (e.g. 2026.12.13-beta) as release notes.

Usage: release_notes.py VERSION [CHANGELOG.md]
Falls back to the "Unreleased" section, then to a one-line note, so a release never fails on notes.
"""
import re
import sys


def section(text: str, title: str) -> str | None:
    m = re.search(rf"^## {re.escape(title)}\b.*?$(.*?)(?=^## |\Z)", text, re.M | re.S)
    return m.group(1).strip() if m else None


def main() -> None:
    version = sys.argv[1].removeprefix("v")
    path = sys.argv[2] if len(sys.argv) > 2 else "CHANGELOG.md"
    text = open(path, encoding="utf-8").read()
    body = section(text, version) or section(text, "Unreleased") or f"Hermes for Android {version}."
    print(body)


if __name__ == "__main__":
    main()
