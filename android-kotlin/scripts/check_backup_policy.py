#!/usr/bin/env python3
"""Check that Android system backup excludes every private app data domain."""

from __future__ import annotations

import sys
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "android-kotlin/app/src/main"
ANDROID_NS = "http://schemas.android.com/apk/res/android"
DOMAINS = {
    "root",
    "file",
    "database",
    "sharedpref",
    "external",
    "device_root",
    "device_file",
    "device_database",
    "device_sharedpref",
}


def android_attr(element: ET.Element, name: str) -> str | None:
    return element.get(f"{{{ANDROID_NS}}}{name}")


def excluded_domains(parent: ET.Element) -> set[str]:
    rules = [(child.tag, child.get("domain", ""), child.get("path", "")) for child in parent]
    expected = {("exclude", domain, ".") for domain in DOMAINS}
    if len(rules) != len(expected) or set(rules) != expected:
        raise ValueError("Each private storage domain must have exactly one full-domain exclusion.")
    return {domain for _, domain, _ in rules}


def main() -> int:
    try:
        manifest = ET.parse(APP / "AndroidManifest.xml").getroot()
        application = manifest.find("application")
        if application is None:
            raise ValueError("Manifest has no application element.")
        if android_attr(application, "allowBackup") != "false":
            raise ValueError("android:allowBackup must remain false.")
        if android_attr(application, "fullBackupContent") != "@xml/backup_rules":
            raise ValueError("Legacy fullBackupContent rules are not wired in the manifest.")
        if android_attr(application, "dataExtractionRules") != "@xml/data_extraction_rules":
            raise ValueError("Android 12+ dataExtractionRules are not wired in the manifest.")

        legacy = ET.parse(APP / "res/xml/backup_rules.xml").getroot()
        if legacy.tag != "full-backup-content":
            raise ValueError("Legacy backup rules use the wrong root element.")
        excluded_domains(legacy)

        extraction = ET.parse(APP / "res/xml/data_extraction_rules.xml").getroot()
        if extraction.tag != "data-extraction-rules":
            raise ValueError("Android 12+ rules use the wrong root element.")
        section_list = list(extraction)
        sections = {section.tag: section for section in section_list}
        if len(section_list) != 2 or set(sections) != {"cloud-backup", "device-transfer"}:
            raise ValueError("Cloud backup and device transfer must be explicitly controlled.")
        if sections["cloud-backup"].get("disableIfNoEncryptionCapabilities") != "true":
            raise ValueError("Cloud backup must require system encryption capabilities.")
        for section in sections.values():
            excluded_domains(section)
    except (ET.ParseError, OSError, ValueError) as error:
        print(f"Android backup policy check failed: {error}", file=sys.stderr)
        return 1

    print("Android system backup excludes app data for legacy, cloud, and device-transfer rules.")
    print("This source check does not exercise an Android backup transport or the manual SAF backup flow.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
