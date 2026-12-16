#!/usr/bin/env python3
"""Verify synthetic vault data survives a signed Kotlin APK update on an isolated AVD."""

from __future__ import annotations

import argparse
import re
import secrets
import string
import subprocess
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def apk_package_version(apk: Path, adb: str) -> tuple[str, int]:
    adb_path = Path(adb)
    if not adb_path.is_file():
        raise SmokeFailure("The supplied adb executable does not exist.")
    sdk_root = adb_path.resolve().parent.parent
    aapt_candidates = sorted((sdk_root / "build-tools").glob("*/aapt"))
    if not aapt_candidates:
        raise SmokeFailure("Android build-tools aapt is required to verify APK identity and version.")
    try:
        result = subprocess.run(
            [str(aapt_candidates[-1]), "dump", "badging", str(apk)],
            check=False,
            capture_output=True,
            text=True,
            timeout=30,
        )
    except subprocess.TimeoutExpired as exc:
        raise SmokeFailure("aapt timed out while reading APK metadata.") from exc
    if result.returncode != 0:
        detail = (result.stderr or result.stdout).strip().replace("\n", " ")
        raise SmokeFailure(f"aapt could not read an APK's manifest ({detail}).")
    match = re.search(r"(?m)^package: name='([^']+)' versionCode='(\d+)'", result.stdout)
    if not match:
        raise SmokeFailure("aapt did not report the APK package name and version code.")
    return match.group(1), int(match.group(2))


def installed_version_code(smoke: UiSmoke) -> int:
    details = smoke.shell("dumpsys", "package", PACKAGE)
    match = re.search(r"(?m)^\s*versionCode=(\d+)\b", details)
    if not match:
        raise SmokeFailure("Android package manager did not report the installed version code.")
    return int(match.group(1))


def installed(smoke: UiSmoke) -> bool:
    return any(
        line.strip() == f"package:{PACKAGE}"
        for line in smoke.shell("pm", "list", "packages", PACKAGE).splitlines()
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for a disposable Android emulator")
    parser.add_argument("--old-apk", required=True, type=Path, help="Earlier Kotlin APK signed with the same debug key")
    parser.add_argument("--new-apk", required=True, type=Path, help="Updated Kotlin APK with the same application ID and signer")
    parser.add_argument("--adb", type=Path, help="Path to adb; defaults to the configured Android SDK")
    parser.add_argument("--timeout", type=int, default=90)
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This test accepts emulator serials only.")
    if not args.old_apk.is_file() or not args.new_apk.is_file():
        parser.error("Both earlier and updated APKs must exist.")

    safe_to_uninstall = False
    adb = ""
    try:
        adb = str(args.adb) if args.adb is not None else locate_adb()
        old_package, old_version_code = apk_package_version(args.old_apk, adb)
        new_package, new_version_code = apk_package_version(args.new_apk, adb)
        if old_package != PACKAGE or new_package != PACKAGE:
            raise SmokeFailure(f"Both APKs must use the isolated package {PACKAGE}.")
        if new_version_code <= old_version_code:
            raise SmokeFailure("The updated APK must have a higher versionCode than the earlier APK.")
        smoke = UiSmoke(adb, args.serial, args.timeout)
        smoke.step = "emulator verification"
        if smoke.shell("getprop", "ro.kernel.qemu") != "1":
            raise SmokeFailure("The selected device is not an Android emulator.")
        safe_to_uninstall = True

        smoke.step = "isolated package preparation"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        if installed(smoke):
            smoke.command("uninstall", PACKAGE)

        smoke.step = "installing the earlier Kotlin APK"
        smoke.command("install", "-r", str(args.old_apk))
        smoke.shell("pm", "clear", PACKAGE)
        if installed_version_code(smoke) != old_version_code:
            raise SmokeFailure("The installed earlier APK version does not match its manifest.")
        password = "".join(secrets.choice(string.ascii_lowercase + string.digits) for _ in range(28))

        smoke.step = "creating synthetic profile in the earlier APK"
        smoke.command("shell", "am", "start", "-S", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "ApkUpgradeSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "writing a synthetic record before APK update"
        smoke.tap_text("Mov.")
        smoke.tap_text("Nova movimentação", contains=True)
        smoke.wait_for("Nova movimentação")
        smoke.type_field("Descrição", "upgrade-smoke-record")
        smoke.type_field("Valor em reais", "37,41")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar movimentação")
        smoke.wait_for("upgrade-smoke-record")
        smoke.wait_for("R$ 37,41", contains=True)

        smoke.step = "installing updated APK over the same package"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("install", "-r", str(args.new_apk))
        if installed_version_code(smoke) != new_version_code:
            raise SmokeFailure("Android package manager did not update the isolated app version.")

        smoke.step = "reopening vault after APK update"
        smoke.command("shell", "am", "start", "-S", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=120)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "verifying record after APK update"
        smoke.tap_text("Mov.")
        smoke.wait_for("upgrade-smoke-record")
        smoke.wait_for("R$ 37,41", contains=True)
        print("AVD_UI_UPGRADE_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_UPGRADE_SMOKE_FAILED: {error}", file=sys.stderr)
        return 1
    finally:
        if safe_to_uninstall and adb:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "uninstall", PACKAGE], capture_output=True, timeout=30)
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
