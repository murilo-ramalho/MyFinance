#!/usr/bin/env python3
"""Check the merged release APK remains isolated and has no Internet permission."""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
DEFAULT_APK = ROOT / "android-kotlin/app/build/outputs/apk/release/app-release-unsigned.apk"
EXPECTED_PACKAGE = "br.com.myfinance.kotlin.isolated"


def locate_aapt(explicit: Path | None) -> Path:
    if explicit is not None:
        if explicit.is_file():
            return explicit
        raise FileNotFoundError(f"aapt not found at {explicit}.")

    path_binary = shutil.which("aapt")
    if path_binary:
        return Path(path_binary)

    sdk_roots = {
        Path(value)
        for value in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"))
        if value
    }
    sdk_roots.add(Path.home() / "Android" / "Sdk")
    candidates = [binary for root in sdk_roots for binary in (root / "build-tools").glob("*/aapt") if binary.is_file()]
    if not candidates:
        raise FileNotFoundError("Could not find aapt; pass --aapt or set ANDROID_HOME.")

    def version_key(binary: Path) -> tuple[int, ...]:
        version = binary.parent.name
        return tuple(int(part) for part in re.findall(r"\d+", version))

    return max(candidates, key=version_key)


def run_aapt(aapt: Path, *arguments: str) -> str:
    result = subprocess.run(
        [str(aapt), *arguments],
        check=False,
        capture_output=True,
        text=True,
        timeout=30,
    )
    if result.returncode != 0:
        message = result.stderr.strip() or result.stdout.strip() or f"aapt exited {result.returncode}."
        raise RuntimeError(message)
    return result.stdout


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK)
    parser.add_argument("--aapt", type=Path)
    args = parser.parse_args()

    try:
        apk = args.apk.resolve(strict=True)
        if apk.suffix.lower() != ".apk":
            raise ValueError("The artifact must be an APK.")
        aapt = locate_aapt(args.aapt)
        badging = run_aapt(aapt, "dump", "badging", str(apk))
        package_line = next((line for line in badging.splitlines() if line.startswith("package:")), None)
        match = re.match(
            r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'",
            package_line or "",
        )
        if match is None:
            raise ValueError("Could not read package identity and version from the APK manifest.")
        package, version_code, version_name = match.groups()
        if package != EXPECTED_PACKAGE:
            raise ValueError(f"APK package must remain isolated as {EXPECTED_PACKAGE}; found {package}.")
        if int(version_code) < 1:
            raise ValueError("APK versionCode must be positive.")
        if "incomplete" not in version_name.lower():
            raise ValueError("APK must remain marked incomplete until release identity receives human review.")

        permissions = run_aapt(aapt, "dump", "permissions", str(apk))
        declared = {
            permission
            for permission in re.findall(r"^\s*uses-permission(?:-sdk-\d+)?: name='([^']+)'", permissions, re.MULTILINE)
        }
        if "android.permission.INTERNET" in declared:
            raise ValueError("Release APK declares android.permission.INTERNET.")
    except (FileNotFoundError, OSError, subprocess.TimeoutExpired, RuntimeError, ValueError) as error:
        print(f"APK manifest policy check failed: {error}", file=sys.stderr)
        return 1

    print(f"APK manifest policy passed: isolated package {package}, versionCode {version_code}, versionName {version_name}.")
    print("The merged APK does not declare android.permission.INTERNET.")
    print("This check verifies manifest metadata only; it does not audit runtime code or release signing.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
