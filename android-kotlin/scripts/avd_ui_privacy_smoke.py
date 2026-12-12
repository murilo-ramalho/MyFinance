#!/usr/bin/env python3
"""Verify secure window flags and background vault locking on an isolated AVD."""

from __future__ import annotations

import argparse
import re
import secrets
import string
import subprocess
import sys
import time
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def random_secret(length: int = 28) -> str:
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def assert_secure_window(smoke: UiSmoke) -> None:
    dump = smoke.shell("dumpsys", "window", "windows")
    window_blocks = dump.split("Window{")
    app_block = next(
        (block for block in window_blocks if PACKAGE in block and "MainActivity" in block),
        None,
    )
    if app_block is None:
        raise SmokeFailure("The main activity window was not listed by WindowManager.")
    flag_line = next((line.strip() for line in app_block.splitlines() if line.lstrip().startswith("fl=")), "")
    if not re.search(r"(?:^|\s)SECURE(?:\s|$)", flag_line):
        raise SmokeFailure("FLAG_SECURE was not set on the finance activity window.")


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
    try:
        smoke = UiSmoke(locate_adb(), args.serial, args.timeout)
        smoke.step = "emulator verification"
        if smoke.shell("getprop", "ro.kernel.qemu") != "1":
            raise SmokeFailure("The selected device is not an Android emulator.")
        safe_to_clear = True

        smoke.step = "isolated package setup"
        smoke.command("install", "-r", str(args.apk))
        smoke.shell("pm", "clear", PACKAGE)
        password = random_secret()

        smoke.step = "creating a synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "UiPrivacySmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=180)

        smoke.step = "creating a synthetic balance to protect"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-background-lock-cash")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "123,45")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "confirming synthetic balance is visible before backgrounding"
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        smoke.wait_for("ui-background-lock-cash")
        smoke.wait_for("R$ 123,45")
        assert_secure_window(smoke)

        smoke.step = "sending the finance app to the background"
        smoke.shell("input", "keyevent", "3")
        time.sleep(1.5)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        labels = [smoke.value(node) for node in smoke.nodes()[0] if smoke.value(node)]
        if any("ui-background-lock-cash" in label or "R$ 123,45" in label for label in labels):
            raise SmokeFailure("Financial details remained visible after resuming from the background.")

        smoke.step = "unlocking after the background transition"
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=180)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        smoke.wait_for("ui-background-lock-cash")
        smoke.wait_for("R$ 123,45")
        assert_secure_window(smoke)
        print("AVD_UI_PRIVACY_SMOKE_PASSED", flush=True)
        return 0
    except (SmokeFailure, OSError, subprocess.SubprocessError) as error:
        print(f"AVD_UI_PRIVACY_SMOKE_FAILED: {error}", file=sys.stderr, flush=True)
        return 1
    finally:
        if safe_to_clear:
            try:
                adb_path = locate_adb()
                subprocess.run([adb_path, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], check=False, capture_output=True, timeout=30)
                subprocess.run([adb_path, "-s", args.serial, "shell", "pm", "clear", PACKAGE], check=False, capture_output=True, timeout=60)
            except (SmokeFailure, OSError, subprocess.SubprocessError):
                pass


if __name__ == "__main__":
    raise SystemExit(main())
