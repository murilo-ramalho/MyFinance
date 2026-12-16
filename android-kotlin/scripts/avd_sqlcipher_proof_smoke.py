#!/usr/bin/env python3
"""Run the debug SQLCipher proof on a disposable Android emulator."""

from __future__ import annotations

import argparse
import subprocess
import sys
import time
from pathlib import Path

from avd_ui_smoke import DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


PROOF_ACTIVITY = f"{PACKAGE}/br.com.myfinance.kotlin.CipherProofActivity"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for a disposable Android emulator")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK)
    parser.add_argument("--timeout", type=int, default=300)
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This test accepts emulator serials only.")
    if not args.apk.is_file():
        parser.error("Build the debug APK first or pass --apk.")

    safe_to_clear = False
    adb = ""
    try:
        adb = locate_adb()
        smoke = UiSmoke(adb, args.serial, args.timeout)
        smoke.step = "emulator verification"
        if smoke.shell("getprop", "ro.kernel.qemu") != "1":
            raise SmokeFailure("The selected device is not an Android emulator.")
        safe_to_clear = True

        smoke.step = "isolated debug package setup"
        installed_packages = smoke.shell("pm", "list", "packages", PACKAGE).splitlines()
        if f"package:{PACKAGE}" in installed_packages:
            smoke.shell("am", "force-stop", PACKAGE)
            smoke.command("uninstall", PACKAGE)
        smoke.command("install", "-r", str(args.apk))
        smoke.shell("pm", "clear", PACKAGE)
        smoke.step = "SQLCipher and migration proof"
        smoke.command("shell", "am", "start", "-S", "-f", "0x10008000", "-n", PROOF_ACTIVITY)

        deadline = time.monotonic() + args.timeout
        while time.monotonic() < deadline:
            labels = [smoke.value(node) for node in smoke.nodes()[0] if smoke.value(node)]
            if "SQLCIPHER_PROOF_PASSED" in labels:
                print("SQLCIPHER_PROOF_PASSED")
                return 0
            failure = next((label for label in labels if label.startswith("SQLCIPHER_PROOF_FAILED_")), None)
            if failure:
                raise SmokeFailure(f"The debug proof reported {failure}.")
            time.sleep(1)
        raise SmokeFailure("The SQLCipher proof did not finish before the timeout.")
    except SmokeFailure as error:
        print(f"SQLCIPHER_PROOF_FAILED: {error}", file=sys.stderr)
        return 1
    finally:
        if safe_to_clear and adb:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
