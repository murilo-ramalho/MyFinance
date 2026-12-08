#!/usr/bin/env python3
"""Exercise category, card, and planned acquisition conversion on an isolated AVD."""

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
        smoke.type_field("Seu nome", "UiAcquisitionSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "synthetic cash account"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-acquisition-cash")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "100,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "category creation"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Nova categoria")
        smoke.wait_for("Nova categoria")
        smoke.type_field("Nome", "ui-acquisition-category")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar categoria")
        smoke.wait_for_scrolled("Categoria salva.", contains=True)

        smoke.step = "card creation"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Cadastrar cartão")
        smoke.wait_for("Novo cartão")
        smoke.type_field("Nome do cartão", "ui-acquisition-card")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar cartão")
        smoke.wait_for_scrolled("Cartão salvo.", contains=True)

        smoke.step = "planning acquisition without cash impact"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Planejar aquisição")
        smoke.wait_for("Nova aquisição planejada")
        smoke.type_field("O que pretende adquirir", "ui-acquisition-plan")
        smoke.hide_keyboard()
        smoke.type_field("Valor estimado (opcional)", "35,00")
        smoke.hide_keyboard()
        smoke.type_field("Meta de valor (opcional)", "40,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar aquisição")
        smoke.wait_for_scrolled("Aquisição salva; ela ainda não altera o caixa.", contains=True)

        smoke.step = "converting planned acquisition to a card operation"
        smoke.tap_text("Converter em operação parcelada")
        smoke.wait_for("Forma de pagamento · Não informar")
        smoke.tap_text("Forma de pagamento · Não informar")
        smoke.tap_list_item("Crédito no cartão")
        smoke.tap_text("Cartão · Selecionar cartão")
        smoke.tap_list_item("ui-acquisition-card")
        smoke.tap_text("Categoria · Sem categoria")
        smoke.tap_list_item("ui-acquisition-category")
        smoke.replace_field("Quantidade de parcelas", "2")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("Aquisição convertida em operação; o histórico da intenção foi preservado.", contains=True)

        smoke.step = "SQLCipher persistence after process restart"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("ui-acquisition-category", contains=True)
        smoke.wait_for_scrolled("ui-acquisition-card", contains=True)
        smoke.wait_for_scrolled("Convertida em operação", contains=True)
        smoke.wait_for_scrolled("ui-acquisition-plan", contains=True)
        smoke.wait_for_scrolled("2 parcela(s)", contains=True)

        smoke.step = "cleanup of synthetic test profile"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        print("AVD_UI_ACQUISITION_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_ACQUISITION_SMOKE_FAILED: {error}", file=sys.stderr)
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
