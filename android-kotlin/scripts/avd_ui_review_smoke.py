#!/usr/bin/env python3
"""Exercise operation review, audited payment correction, and cancellation on a disposable AVD."""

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
        smoke.type_field("Seu nome", "UiReviewSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "cash account UI"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-review-cash")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "50,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "installment and partial payment UI"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-review-original")
        smoke.type_field("Valor total em reais", "12,00")
        smoke.hide_keyboard()
        smoke.replace_field("Quantidade de parcelas", "2")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("ui-review-original", contains=True)

        smoke.tap_text("Registrar pagamento")
        smoke.wait_for("Registrar pagamento")
        smoke.replace_field("Valor pago em reais (aceita pagamento parcial)", "3,00")
        smoke.hide_keyboard()
        smoke.tap_text("Confirmar pagamento")
        smoke.wait_for_scrolled("Pagamento registrado.", contains=True)

        smoke.step = "operation review UI"
        smoke.scroll_to_top()
        smoke.tap_text("Revisar operação")
        smoke.wait_for("Revisar operação")
        smoke.replace_field("Valor total em reais", "14,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar revisão")
        smoke.wait_for_scrolled("Operação revisada.", contains=True)

        smoke.step = "audited payment correction UI"
        smoke.scroll_to_top()
        smoke.tap_text("Corrigir pagamento")
        smoke.wait_for("Corrigir pagamento registrado")
        smoke.replace_field("Valor efetivo em reais", "2,00")
        smoke.hide_keyboard()
        smoke.type_field("Motivo obrigatório da correção", "Ajuste sintético conferido")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar correção auditada")
        smoke.wait_for_scrolled("Pagamento corrigido com auditoria.", contains=True)

        smoke.step = "confirmed operation cancellation UI"
        smoke.scroll_to_top()
        smoke.tap_text("Cancelar parcelas pendentes desta operação")
        smoke.wait_for("Dispensar parcelas pendentes?")
        smoke.tap_text("Confirmar dispensa")
        smoke.wait_for_scrolled("Pendências da operação canceladas; pagamentos históricos foram preservados.", contains=True)

        smoke.step = "restart before persistence verification"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Organizar")

        smoke.step = "verifying revised operation, corrected payment and canceled obligations persist"
        visible_values: set[str] = set()
        checks = ("R$ 14,00", "Pagamento · R$ 2,00", "Nenhuma parcela em aberto.")
        for _ in range(28):
            nodes, _ = smoke.nodes()
            visible_values.update(
                smoke.value(node).replace("\u00a0", " ")
                for node in nodes if smoke.value(node)
            )
            if all(any(check in value for value in visible_values) for check in checks):
                print("AVD_UI_REVIEW_SMOKE_PASSED")
                return 0
            smoke.scroll_form()
        missing = [check for check in checks if not any(check in value for value in visible_values)]
        raise SmokeFailure(f"Persisted operation review or payment history was not found: {', '.join(missing)}.")
    except SmokeFailure as error:
        print(f"AVD_UI_REVIEW_SMOKE_FAILED: {error}", file=sys.stderr)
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
