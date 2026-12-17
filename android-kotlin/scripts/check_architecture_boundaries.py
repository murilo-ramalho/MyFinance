#!/usr/bin/env python3
"""Check that the financial domain stays platform/persistence independent."""

from __future__ import annotations

import re
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
DOMAIN = ROOT / "android-kotlin/domain/src/main/kotlin"
APP_SOURCES = ROOT / "android-kotlin/app/src/main/java"

DOMAIN_RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("Android API", re.compile(r"\b(?:android|androidx)\.")),
    (
        "database/SQL API",
        re.compile(
            r"\b(?:SQLiteDatabase|SQLiteOpenHelper|SqlCipherBookDatabase|"
            r"execSQL|rawQuery|compileStatement|openDatabase)\b|"
            r"\b(?:net\.zetetic|org\.sqlite)\."
        ),
    ),
    (
        "network API",
        re.compile(r"\b(?:java|javax)\.net\.|\b(?:HttpURLConnection|URLConnection|Socket)\b"),
    ),
    (
        "global/system clock",
        re.compile(
            r"\b(?:LocalDate|LocalDateTime|Instant|OffsetDateTime|ZonedDateTime|YearMonth)\s*\.\s*now\s*\(|"
            r"\bClock\s*\.\s*system(?:UTC|DefaultZone)?\s*\(|"
            r"\bClock\.System\.now\s*\(|"
            r"\bSystem\s*\.\s*(?:currentTimeMillis|nanoTime)\s*\(|"
            r"\bDate\s*\(\s*\)|"
            r"\bCalendar\s*\.\s*getInstance\s*\("
        ),
    ),
)

UI_RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    (
        "direct database/SQL access",
        re.compile(
            r"\b(?:SQLiteDatabase|SQLiteOpenHelper|SqlCipherBookDatabase|"
            r"execSQL|rawQuery|compileStatement|openDatabase)\b|"
            r"\b(?:net\.zetetic|org\.sqlite)\."
        ),
    ),
)


def find_violations(path: Path, rules: tuple[tuple[str, re.Pattern[str]], ...]) -> list[str]:
    violations: list[str] = []
    for line_number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        for label, pattern in rules:
            if pattern.search(line):
                violations.append(f"{path.relative_to(ROOT)}:{line_number}: forbidden {label}")
    return violations


def main() -> int:
    domain_sources = sorted(DOMAIN.rglob("*.kt"))
    if not domain_sources:
        print(f"No Kotlin domain sources found under {DOMAIN.relative_to(ROOT)}.", file=sys.stderr)
        return 2
    app_sources = sorted(APP_SOURCES.rglob("*.kt"))
    ui_sources: list[Path] = []
    for source in app_sources:
        content = source.read_text(encoding="utf-8")
        if "@Composable" in content or "androidx.compose." in content:
            ui_sources.append(source)
    if not ui_sources:
        print(f"No Compose Kotlin sources found under {APP_SOURCES.relative_to(ROOT)}.", file=sys.stderr)
        return 2

    violations = [
        violation
        for source in domain_sources
        for violation in find_violations(source, DOMAIN_RULES)
    ]
    violations.extend(
        violation
        for source in ui_sources
        for violation in find_violations(source, UI_RULES)
    )
    if violations:
        print("Architecture boundary check failed:", file=sys.stderr)
        print("\n".join(violations), file=sys.stderr)
        return 1

    print(
        f"Architecture boundaries passed: {len(domain_sources)} domain Kotlin files are free of "
        f"Android, database/SQL, network and global-clock APIs; {len(ui_sources)} Compose source files "
        "have no direct SQL access."
    )
    print("This static check does not prove runtime architecture or behavior.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
