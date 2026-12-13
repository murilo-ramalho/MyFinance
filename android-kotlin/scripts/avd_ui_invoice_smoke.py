#!/usr/bin/env python3
"""Exercise card invoice refunds, payments and persistence on a disposable AVD."""

from __future__ import annotations

import argparse
import secrets
import shutil
import string
import subprocess
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def visible_values(smoke: UiSmoke) -> set[str]:
    nodes, _ = smoke.nodes()
    return {smoke.value(node) for node in nodes if smoke.value(node)}


def assert_cash_balance(smoke: UiSmoke, expected: str) -> None:
    smoke.step = f"verifying cash account balance {expected}"
    smoke.tap_text("Visões")
    smoke.wait_for_scrolled("ui-smoke-digital")
    smoke.wait_for_scrolled(expected)
    values = visible_values(smoke)
    if "ui-smoke-digital" not in values or expected not in values:
        raise SmokeFailure(f"The expected digital account balance was not visible: {expected}.")


def open_organizer(smoke: UiSmoke) -> None:
    nodes, _ = smoke.nodes()
    tabs = [
        node for node in nodes
        if smoke.value(node) == "Organizar"
        and node.attrib.get("class") == "android.view.View"
        and smoke.bounds(node)[1] < smoke.height // 3
    ]
    if tabs:
        # Compose exposes the tab's bounds without a clickable flag in this AVD.
        smoke.tap(tabs[0])
    else:
        smoke.shell("input", "tap", str(smoke.width * 69 // 100), str(smoke.height * 13 // 100))
    smoke.wait_for("Importar movimentações CSV")


def open_invoice_editor(smoke: UiSmoke) -> None:
    smoke.step = "opening the current card invoice editor"
    smoke.tap_text("Registrar pagamento da fatura")
    smoke.wait_for("Registrar pagamento de fatura")


def restart_and_unlock(smoke: UiSmoke, password: str) -> None:
    smoke.step = "restarting before invoice persistence verification"
    smoke.command("shell", "am", "force-stop", PACKAGE)
    smoke.command("shell", "am", "start", "-n", ACTIVITY)
    smoke.wait_for("Desbloquear cofre", timeout=90)
    smoke.type_field("Senha local", password, password=True)
    smoke.hide_keyboard()
    smoke.tap_text("Desbloquear com senha")
    smoke.wait_for("Início", timeout=120)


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
        smoke.type_field("Seu nome", "UiInvoiceSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "creating digital cash account"
        open_organizer(smoke)
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-digital")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "100,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "creating a synthetic credit card"
        open_organizer(smoke)
        smoke.tap_text("＋ Cadastrar cartão")
        smoke.wait_for("Novo cartão")
        smoke.type_field("Nome do cartão", "ui-smoke-credit-card")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar cartão")
        smoke.wait_for_scrolled("Cartão salvo.", contains=True)

        smoke.step = "creating a two-installment credit-card purchase"
        open_organizer(smoke)
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-smoke-card-purchase")
        smoke.type_field("Valor total em reais", "24,00")
        smoke.hide_keyboard()
        smoke.replace_field("Quantidade de parcelas", "2")
        smoke.hide_keyboard()
        smoke.tap_text("Forma de pagamento · Não informar")
        smoke.tap_list_item("Crédito no cartão")
        smoke.tap_text("Cartão · Selecionar cartão")
        smoke.tap_list_item("ui-smoke-credit-card")
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("Operação salva.", contains=True)

        assert_cash_balance(smoke, "R$ 100,00")

        smoke.step = "requesting a pending credit-card refund"
        open_organizer(smoke)
        smoke.tap_text("Registrar reembolso")
        smoke.wait_for("Registrar reembolso")
        smoke.type_field("Valor a devolver em reais", "4,00")
        smoke.hide_keyboard()
        smoke.type_field("Motivo", "ui-smoke-card-credit")
        smoke.hide_keyboard()
        smoke.tap_text("Crédito no cartão")
        smoke.tap_text("Salvar reembolso pendente")
        smoke.wait_for_scrolled("Reembolso previsto.", contains=True)

        smoke.step = "confirming the card refund credit"
        open_organizer(smoke)
        smoke.tap_text("Confirmar recebimento/devolução")
        smoke.wait_for("OK")
        smoke.tap_text("OK")
        smoke.wait_for_scrolled("Recebimento de reembolso registrado.", contains=True)
        assert_cash_balance(smoke, "R$ 100,00")

        smoke.step = "checking card invoice before payment"
        open_organizer(smoke)
        open_invoice_editor(smoke)
        smoke.wait_for_scrolled("Em aberto R$ 12,00 · crédito disponível R$ 4,00 · a pagar após crédito R$ 8,00", contains=True)
        smoke.replace_field("Valor pago em dinheiro", "8,01")
        smoke.hide_keyboard()
        smoke.tap_text("Confirmar pagamento da fatura", contains=True)
        smoke.wait_for("Pagamento maior que a fatura após créditos.")
        smoke.replace_field("Valor pago em dinheiro", "3,00")
        smoke.hide_keyboard()
        smoke.tap_text("Confirmar pagamento da fatura", contains=True)
        smoke.wait_for_scrolled("Pagamento da fatura registrado.", contains=True)
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("em aberto R$ 5,00 · crédito disponível R$ 0,00 · a pagar R$ 5,00", contains=True)
        assert_cash_balance(smoke, "R$ 97,00")

        restart_and_unlock(smoke, password)
        smoke.step = "verifying partial invoice payment and card credit persisted"
        open_organizer(smoke)
        smoke.wait_for_scrolled("ui-smoke-card-purchase")
        smoke.wait_for_scrolled("Reembolso · R$ 4,00 · recebido em", contains=True)
        smoke.scroll_to_top()
        open_invoice_editor(smoke)
        smoke.wait_for_scrolled("Em aberto R$ 5,00 · crédito disponível R$ 0,00 · a pagar após crédito R$ 5,00", contains=True)

        smoke.step = "paying the remaining invoice amount"
        smoke.replace_field("Valor pago em dinheiro", "5,00")
        smoke.hide_keyboard()
        smoke.tap_text("Confirmar pagamento da fatura", contains=True)
        smoke.wait_for_scrolled("Pagamento da fatura registrado.", contains=True)
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("em aberto R$ 0,00 · crédito disponível R$ 0,00 · a pagar R$ 0,00", contains=True)
        assert_cash_balance(smoke, "R$ 92,00")

        restart_and_unlock(smoke, password)
        smoke.step = "verifying completed current invoice and next installment persisted"
        open_organizer(smoke)
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("ui-smoke-card-purchase")
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("em aberto R$ 0,00 · crédito disponível R$ 0,00 · a pagar R$ 0,00", contains=True)
        smoke.wait_for_scrolled("Parcela 2/2", contains=True)
        smoke.wait_for_scrolled("Vencimento original ·", contains=True)
        smoke.wait_for_scrolled("Em aberto · R$ 12,00", contains=True)
        assert_cash_balance(smoke, "R$ 92,00")
        print("AVD_UI_INVOICE_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_INVOICE_SMOKE_FAILED: {error}", file=sys.stderr)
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
