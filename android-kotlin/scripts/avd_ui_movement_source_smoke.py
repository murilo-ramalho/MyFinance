#!/usr/bin/env python3
"""Exercise source actions for derived movement rows on a disposable AVD."""

from __future__ import annotations

import argparse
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
    parser.add_argument("--adb", type=Path, help="Path to adb; defaults to the configured Android SDK")
    parser.add_argument("--timeout", type=int, default=90)
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This test accepts emulator serials only.")
    if not args.apk.is_file():
        parser.error("Build the debug APK first or pass --apk.")

    safe_to_clear = False
    adb = ""
    try:
        adb = str(args.adb) if args.adb is not None else locate_adb()
        if args.adb is not None and not args.adb.is_file():
            raise SmokeFailure("The supplied adb executable does not exist.")
        smoke = UiSmoke(adb, args.serial, args.timeout)
        smoke.step = "emulator verification"
        if smoke.shell("getprop", "ro.kernel.qemu") != "1":
            raise SmokeFailure("The selected device is not an Android emulator.")
        safe_to_clear = True

        smoke.step = "isolated package setup"
        smoke.command("install", "-r", str(args.apk))
        smoke.shell("pm", "clear", PACKAGE)
        password = "".join(secrets.choice(string.ascii_lowercase + string.digits) for _ in range(28))

        smoke.step = "synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "UiMovementSource")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "cash account and operation setup"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-source-account")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "20,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-source-operation")
        smoke.type_field("Valor total em reais", "10,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("ui-source-operation", contains=True)

        smoke.step = "open pending obligation from derived movement"
        smoke.tap_text("Mov.")
        smoke.wait_for("Movimentações")
        smoke.wait_for_scrolled("ui-source-operation", contains=True)
        smoke.tap_text("Abrir origem")
        smoke.wait_for("Origem · ui-source-operation")
        smoke.tap_list_item("Registrar pagamento")
        smoke.wait_for("Registrar pagamento")
        smoke.wait_for("Confirmar pagamento")
        smoke.tap_text("Cancelar")

        smoke.step = "pay through the source action"
        smoke.tap_text("Mov.")
        smoke.wait_for("Movimentações")
        smoke.wait_for_scrolled("ui-source-operation", contains=True)
        smoke.tap_text("Abrir origem")
        smoke.wait_for("Origem · ui-source-operation")
        smoke.tap_list_item("Registrar pagamento")
        smoke.wait_for("Confirmar pagamento")
        smoke.tap_text("Confirmar pagamento")
        smoke.wait_for_scrolled("Pagamento registrado.", contains=True)

        smoke.step = "open payment correction from derived movement"
        smoke.tap_text("Mov.")
        smoke.wait_for("Movimentações")
        smoke.wait_for_scrolled("ui-source-operation · pagamento 1", contains=True)
        smoke.tap_text("Abrir origem")
        smoke.wait_for("Origem · ui-source-operation")
        smoke.tap_list_item("Corrigir pagamento")
        smoke.wait_for("Corrigir pagamento registrado")
        smoke.wait_for("Motivo obrigatório da correção")
        smoke.tap_text("Cancelar")

        smoke.step = "confirm cancelled correction preserved the payment"
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("Pagamento · R$ 10,00", contains=True)
        print("AVD_UI_MOVEMENT_SOURCE_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_MOVEMENT_SOURCE_SMOKE_FAILED: {error}", file=sys.stderr)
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
