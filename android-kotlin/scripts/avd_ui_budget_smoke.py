#!/usr/bin/env python3
"""Run a synthetic Kotlin budget create, revision, and persistence journey on an AVD."""

from __future__ import annotations

import argparse
import datetime as dt
import secrets
import string
import subprocess
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for a disposable Android emulator")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK)
    parser.add_argument("--timeout", type=int, default=90)
    args = parser.parse_args()

    if not args.serial.startswith("emulator-"):
        parser.error("This test accepts emulator serials only.")
    if not args.apk.is_file():
        parser.error("Build the debug APK first or pass --apk.")

    safe_to_clear = False
    adb = ""
    try:
        adb = locate_adb()
        emulator = subprocess.run(
            [adb, "-s", args.serial, "shell", "getprop", "ro.kernel.qemu"],
            check=False,
            capture_output=True,
            text=True,
            timeout=30,
        )
        if emulator.returncode != 0 or emulator.stdout.strip() != "1":
            raise SmokeFailure("The selected device is not an Android emulator.")
        safe_to_clear = True
        smoke = UiSmoke(adb, args.serial, args.timeout)
        smoke.step = "isolated package installation"
        smoke.command("install", "-r", str(args.apk))
        smoke.shell("pm", "clear", PACKAGE)

        password = "".join(secrets.choice(string.ascii_lowercase + string.digits) for _ in range(24))
        smoke.step = "synthetic local profile creation"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "BudgetSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "creating a monthly budget in the UI"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Criar orçamento mensal")
        smoke.wait_for("Novo orçamento mensal")
        smoke.replace_field("Valor planejado em reais", "50,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar orçamento")
        smoke.step = "verifying the created budget summary"
        smoke.wait_for_scrolled("Base R$ 50,00 · planejado R$ 50,00", contains=True, timeout=120)

        smoke.step = "revising the monthly budget in the UI"
        smoke.tap_text("Revisar orçamento")
        smoke.wait_for("Revisar orçamento mensal")
        smoke.replace_field("Valor planejado em reais", "60,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar revisão")
        smoke.step = "verifying the preserved baseline after revision"
        smoke.wait_for_scrolled("Base R$ 50,00 · planejado R$ 60,00", contains=True, timeout=120)

        smoke.step = "SQLCipher persistence after process restart"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.step = "unlocking the synthetic profile"
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.step = "verifying the persisted monthly budget"
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("Base R$ 50,00 · planejado R$ 60,00", contains=True, timeout=120)

        smoke.step = "cleanup of the synthetic test profile"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        print("AVD_UI_BUDGET_SMOKE_PASSED")
        return 0
    except SmokeFailure as exc:
        print(f"AVD_UI_BUDGET_SMOKE_FAILED: {exc}", file=sys.stderr)
        return 1
    finally:
        if safe_to_clear:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
