#!/usr/bin/env python3
"""Exercise account, installment, settlement and refund UI on a disposable AVD."""

from __future__ import annotations

import argparse
import secrets
import shutil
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
        smoke.type_field("Seu nome", "UiFinancialSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "cash account UI"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-digital")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "20,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "physical account UI"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-physical")
        smoke.hide_keyboard()
        smoke.tap_text("Físico")
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "transfer UI"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar transferência")
        smoke.wait_for("Nova transferência")
        smoke.type_field("Valor em reais", "1,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar transferência")
        smoke.wait_for_scrolled("Transferência registrada.", contains=True)

        smoke.step = "installment operation UI"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-smoke-installment")
        smoke.type_field("Valor total em reais", "12,34")
        smoke.hide_keyboard()
        smoke.replace_field("Quantidade de parcelas", "2")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("ui-smoke-installment", contains=True)

        smoke.step = "installment payment UI"
        smoke.tap_text("Registrar pagamento")
        smoke.wait_for("Registrar pagamento")
        smoke.wait_for("Confirmar pagamento")
        smoke.tap_text("Confirmar pagamento")
        smoke.wait_for_scrolled("Pagamento registrado.", contains=True)

        smoke.step = "pending refund UI"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar reembolso")
        smoke.wait_for("Registrar reembolso")
        smoke.type_field("Valor a devolver em reais", "2,00")
        smoke.hide_keyboard()
        smoke.type_field("Motivo", "ui-smoke-refund")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar reembolso pendente")
        smoke.wait_for_scrolled("Reembolso previsto.", contains=True)

        smoke.step = "refund receipt UI"
        smoke.scroll_to_top()
        smoke.tap_text("Confirmar recebimento/devolução")
        smoke.wait_for("OK")
        smoke.tap_text("OK")
        smoke.wait_for_scrolled("Recebimento de reembolso registrado.", contains=True)

        smoke.step = "restart before persistence verification"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Organizar")

        smoke.step = "verifying account, installment, payment and refund persistence"
        visible_values: set[str] = set()
        checks = ("ui-smoke-digital", "ui-smoke-physical", "ui-smoke-installment", "Pagamento · R$ 6,17", "Reembolso · R$ 2,00 · recebido em")
        for _ in range(28):
            nodes, _ = smoke.nodes()
            visible_values.update(
                smoke.value(node).replace("\u00a0", " ")
                for node in nodes if smoke.value(node)
            )
            if all(any(check in value for value in visible_values) for check in checks):
                print("AVD_UI_FINANCIAL_SMOKE_PASSED")
                return 0
            smoke.scroll_form()
        missing = [check for check in checks if not any(check in value for value in visible_values)]
        raise SmokeFailure(f"Persisted financial UI values were not found: {', '.join(missing)}.")
    except SmokeFailure as error:
        print(f"AVD_UI_FINANCIAL_SMOKE_FAILED: {error}", file=sys.stderr)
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
