#!/usr/bin/env python3
"""Exercise linked reserves, manual cash/investment transfers, and persistence on an isolated AVD."""

from __future__ import annotations

import argparse
import secrets
import subprocess
import string
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def assert_saved_reserve(smoke: UiSmoke, name: str, amount: str, destination: str) -> None:
    smoke.scroll_to_top()
    smoke.tap_text("Editar")
    smoke.wait_for("Editar reserva")
    saved_name = smoke.value(smoke.field("Nome da reserva"))
    saved_amount = smoke.value(smoke.field("Valor reservado"))
    if saved_name != name or saved_amount != amount:
        raise SmokeFailure(
            f"Reserve editor loaded '{saved_name}' / '{saved_amount}', expected '{name}' / '{amount}'."
        )
    smoke.wait_for(f"Destino · {destination}", contains=True)
    smoke.tap_text("Cancelar")


def assert_cash_account_balances(smoke: UiSmoke, expected: tuple[tuple[str, str], ...]) -> None:
    nodes, _ = smoke.nodes()
    values = [smoke.value(node) for node in nodes if smoke.value(node)]
    for account_name, expected_balance in expected:
        try:
            account_index = values.index(account_name)
        except ValueError as error:
            raise SmokeFailure(f"Cash account '{account_name}' was not visible in Views.") from error
        row_values = values[account_index + 1:account_index + 4]
        if expected_balance not in row_values:
            raise SmokeFailure(
                f"Cash account '{account_name}' showed {row_values!r}; expected balance {expected_balance!r}."
            )


def assert_safe_spend(smoke: UiSmoke, expected_amount: str) -> None:
    smoke.tap_text("Início")
    smoke.wait_for_scrolled("Disponível seguro")
    smoke.wait_for_scrolled("Até", contains=True)
    smoke.wait_for_scrolled(expected_amount)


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
    smoke: UiSmoke | None = None
    try:
        adb = str(args.adb) if args.adb is not None else locate_adb()
        if args.adb is not None and not args.adb.is_file():
            raise SmokeFailure("The supplied adb executable does not exist.")
        smoke = UiSmoke(adb, args.serial, args.timeout)
        smoke.step = "emulator verification"
        if smoke.shell("getprop", "ro.kernel.qemu") != "1":
            raise SmokeFailure("The selected device is not an Android emulator.")
        safe_to_clear = True
        smoke.step = "clearing residual keyboard state"
        smoke.hide_keyboard()

        smoke.step = "isolated package setup"
        smoke.command("install", "-r", str(args.apk))
        smoke.shell("pm", "clear", PACKAGE)
        password = "".join(secrets.choice(string.ascii_lowercase + string.digits) for _ in range(28))

        smoke.step = "synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "ReserveSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "two cash accounts with distinct synthetic opening balances"
        smoke.tap_text("Organizar")
        for account_name, opening_balance in (
            ("ui-smoke-reserve-cash", "500,00"),
            ("ui-smoke-reserve-other", "0,00"),
        ):
            smoke.scroll_to_top()
            smoke.tap_text("＋ Cadastrar conta")
            smoke.wait_for("Nova conta")
            smoke.type_field("Nome", account_name)
            smoke.hide_keyboard()
            smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", opening_balance)
            smoke.hide_keyboard()
            smoke.tap_text("Salvar conta")
            smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "synthetic investment account"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-reserve-investment")
        smoke.hide_keyboard()
        smoke.tap_text("Investimento")
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "configuring a 30-day safe-spend horizon"
        smoke.scroll_to_top()
        smoke.tap_text("Configurar horizonte e fuso")
        smoke.wait_for_scrolled("Horizonte do disponível")
        smoke.tap_text("30 dias")
        smoke.tap_text("Salvar horizonte e fuso")
        smoke.wait_for("Horizonte · 30 dias · fuso · device")

        smoke.step = "choosing a cash account as the reserve destination"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar reserva")
        smoke.wait_for("Nova reserva")
        smoke.type_field("Nome da reserva", "ui-smoke-emergency")
        smoke.hide_keyboard()
        smoke.tap_text("Destino · Caixa geral")
        smoke.wait_for("Onde reservar")
        smoke.tap_list_item("ui-smoke-reserve-cash")
        smoke.wait_for("Destino · ui-smoke-reserve-cash", contains=True)
        smoke.replace_field("Valor reservado", "250,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar reserva")
        smoke.wait_for_scrolled("Reserva salva.", contains=True)
        assert_saved_reserve(smoke, "ui-smoke-emergency", "250,00", "ui-smoke-reserve-cash")

        smoke.step = "editing the reserve amount and name"
        smoke.scroll_to_top()
        smoke.tap_text("Editar")
        smoke.wait_for("Editar reserva")
        smoke.replace_field("Nome da reserva", "ui-smoke-emergency-edited")
        smoke.hide_keyboard()
        smoke.replace_field("Valor reservado", "300,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar reserva")
        smoke.wait_for_scrolled("Reserva salva.", contains=True)
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "300,00", "ui-smoke-reserve-cash")

        smoke.step = "rejecting a reserve above the selected account balance without partial save"
        smoke.scroll_to_top()
        smoke.tap_text("Editar")
        smoke.wait_for("Editar reserva")
        smoke.replace_field("Valor reservado", "500,01")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar reserva")
        smoke.wait_for("Reserva maior que o saldo disponível nessa conta.", contains=True)
        smoke.tap_text("Cancelar")
        smoke.wait_for_scrolled("Reserva maior que o saldo disponível nessa conta.", contains=True)
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "300,00", "ui-smoke-reserve-cash")

        smoke.step = "confirming reserve edits leave the source cash unchanged"
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        assert_cash_account_balances(smoke, (
            ("ui-smoke-reserve-cash", "R$ 500,00"),
            ("ui-smoke-reserve-other", "R$ 0,00"),
        ))
        smoke.tap_text("Organizar")

        smoke.step = "recording a manual transfer to investment with the linked reserve retained"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar transferência")
        smoke.wait_for("Nova transferência")
        smoke.wait_for("Origem · ui-smoke-reserve-cash", contains=True)
        smoke.tap_text("Destino · ui-smoke-reserve-other", contains=True)
        smoke.wait_for("Conta de destino")
        smoke.tap_list_item("ui-smoke-reserve-investment · investimento")
        smoke.wait_for("Destino · ui-smoke-reserve-investment", contains=True)
        smoke.type_field("Valor em reais", "350,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar transferência")
        smoke.wait_for_scrolled("Transferência registrada.", contains=True)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        assert_cash_account_balances(smoke, (
            ("ui-smoke-reserve-cash", "R$ 150,00"),
            ("ui-smoke-reserve-other", "R$ 0,00"),
        ))
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("Caixa R$ 150,00 · investimentos R$ 350,00", contains=True)
        smoke.wait_for_scrolled("Patrimônio líquido financeiro · R$ 500,00", contains=True)
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "300,00", "ui-smoke-reserve-cash")
        smoke.step = "confirming safe spend subtracts the linked reserve after the investment transfer"
        assert_safe_spend(smoke, "-R$ 150,00")
        smoke.tap_text("Organizar")

        smoke.step = "recording transfer from an account with a linked reserve without special confirmation"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar transferência")
        smoke.wait_for("Nova transferência")
        smoke.wait_for("Origem · ui-smoke-reserve-cash", contains=True)
        smoke.wait_for("Destino · ui-smoke-reserve-other", contains=True)
        smoke.type_field("Valor em reais", "200,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar transferência")
        smoke.wait_for_scrolled("Transferência registrada.", contains=True)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        assert_cash_account_balances(smoke, (
            ("ui-smoke-reserve-cash", "-R$ 50,00"),
            ("ui-smoke-reserve-other", "R$ 200,00"),
        ))
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("Caixa R$ 150,00 · investimentos R$ 350,00", contains=True)
        smoke.wait_for_scrolled("Patrimônio líquido financeiro · R$ 500,00", contains=True)
        smoke.step = "recording one cent beyond the source cash balance without a blocking prompt"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar transferência")
        smoke.wait_for("Nova transferência")
        smoke.wait_for("Origem · ui-smoke-reserve-cash", contains=True)
        smoke.wait_for("Destino · ui-smoke-reserve-other", contains=True)
        smoke.type_field("Valor em reais", "0,01")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar transferência")
        smoke.wait_for_scrolled("Transferência registrada.", contains=True)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        assert_cash_account_balances(smoke, (
            ("ui-smoke-reserve-cash", "-R$ 50,01"),
            ("ui-smoke-reserve-other", "R$ 200,01"),
        ))
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("Caixa R$ 150,00 · investimentos R$ 350,00", contains=True)
        smoke.wait_for_scrolled("Patrimônio líquido financeiro · R$ 500,00", contains=True)
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "300,00", "ui-smoke-reserve-cash")

        smoke.step = "reopening the synthetic profile to verify reserve persistence"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        assert_cash_account_balances(smoke, (
            ("ui-smoke-reserve-cash", "-R$ 50,01"),
            ("ui-smoke-reserve-other", "R$ 200,01"),
        ))
        smoke.tap_text("Organizar")
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "300,00", "ui-smoke-reserve-cash")
        smoke.wait_for_scrolled("Caixa R$ 150,00 · investimentos R$ 350,00", contains=True)
        smoke.wait_for_scrolled("Patrimônio líquido financeiro · R$ 500,00", contains=True)
        smoke.step = "confirming safe-spend horizon and reserve after reopening the profile"
        assert_safe_spend(smoke, "-R$ 150,00")
        smoke.tap_text("Organizar")

        smoke.step = "releasing the reserve by setting it to zero"
        smoke.scroll_to_top()
        smoke.tap_text("Editar")
        smoke.wait_for("Editar reserva")
        smoke.replace_field("Valor reservado", "0,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar reserva")
        smoke.wait_for_scrolled("Reserva salva.", contains=True)

        smoke.step = "verifying release and unchanged cash after another restart"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Organizar")
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "0,00", "ui-smoke-reserve-cash")
        smoke.tap_text("Visões")
        assert_cash_account_balances(smoke, (
            ("ui-smoke-reserve-cash", "-R$ 50,01"),
            ("ui-smoke-reserve-other", "R$ 200,01"),
        ))
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("Caixa R$ 150,00 · investimentos R$ 350,00", contains=True)
        smoke.wait_for_scrolled("Patrimônio líquido financeiro · R$ 500,00", contains=True)
        smoke.step = "confirming safe spend after the reserve is released and the profile is reopened"
        assert_safe_spend(smoke, "R$ 150,00")

        print("AVD_UI_RESERVE_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_RESERVE_SMOKE_FAILED: {error}", file=sys.stderr)
        return 1
    finally:
        if safe_to_clear and smoke is not None:
            try:
                smoke.hide_keyboard()
            except Exception:
                pass
        if safe_to_clear and adb:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
