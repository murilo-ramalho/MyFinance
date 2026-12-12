#!/usr/bin/env python3
"""Exercise forecast confirmation, preserved baseline and persistence on a disposable AVD."""

from __future__ import annotations

import argparse
import datetime as dt
import secrets
import string
import subprocess
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def visible_values(smoke: UiSmoke) -> set[str]:
    nodes, _ = smoke.nodes()
    return {smoke.value(node).replace("\u00a0", " ") for node in nodes if smoke.value(node)}


def assert_cash_balance(smoke: UiSmoke, expected: str) -> None:
    smoke.step = f"verifying cash account balance {expected}"
    smoke.tap_text("Visões")
    smoke.wait_for_scrolled("ui-smoke-digital")
    smoke.wait_for_scrolled(expected)
    values = visible_values(smoke)
    if "ui-smoke-digital" not in values or expected not in values:
        raise SmokeFailure(f"The expected digital account balance was not visible: {expected}.")


def open_organizer(smoke: UiSmoke) -> None:
    smoke.tap_text("Organizar")
    smoke.wait_for("Organizar")


def restart_and_unlock(smoke: UiSmoke, password: str) -> None:
    smoke.step = "restarting before confirmation persistence verification"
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
        smoke.type_field("Seu nome", "UiConfirmSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "creating a synthetic digital cash account"
        open_organizer(smoke)
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-digital")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "100,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "creating a two-installment forecast"
        open_organizer(smoke)
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-smoke-forecast")
        smoke.type_field("Valor total em reais", "24,00")
        smoke.hide_keyboard()
        smoke.replace_field("Quantidade de parcelas", "2")
        smoke.hide_keyboard()
        smoke.tap_text("Previsão")
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("Operação salva.", contains=True)
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("Previsão · Saída · R$ 24,00 · 2 parcela(s)", contains=True)
        smoke.wait_for_scrolled("Previsão-base R$ 24,00", contains=True)

        smoke.step = "confirming the forecast as a commitment"
        smoke.tap_text("Confirmar previsão como compromisso")
        smoke.wait_for("Confirmar previsão")
        smoke.replace_field("Total confirmado em reais", "26,00")
        smoke.hide_keyboard()
        today = dt.date.fromisoformat(smoke.shell("date", "+%F"))
        fact_date = today - dt.timedelta(days=1)
        smoke.tap_text("Data do fato (opcional)")
        smoke.select_day(fact_date, today)
        fact_label = fact_date.strftime("%d/%m/%Y")
        smoke.wait_for(f"Data do fato · {fact_label}")
        smoke.tap_text("Confirmar como compromisso")
        smoke.wait_for_scrolled("Previsão confirmada como compromisso.", contains=True)
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("Compromisso · Saída · R$ 26,00 · 2 parcela(s)", contains=True)
        smoke.wait_for_scrolled("Previsão-base R$ 24,00", contains=True)
        smoke.wait_for_scrolled(f"Fato {fact_label}", contains=True)
        if "Confirmar previsão como compromisso" in visible_values(smoke):
            raise SmokeFailure("The confirmation action remained available after the forecast became a commitment.")
        assert_cash_balance(smoke, "R$ 100,00")

        restart_and_unlock(smoke, password)
        smoke.step = "verifying commitment and preserved baseline after reopening"
        open_organizer(smoke)
        smoke.wait_for_scrolled("ui-smoke-forecast")
        smoke.wait_for_scrolled("Compromisso · Saída · R$ 26,00 · 2 parcela(s)", contains=True)
        smoke.wait_for_scrolled("Previsão-base R$ 24,00", contains=True)
        smoke.wait_for_scrolled("Em aberto · R$ 13,00", contains=True)
        assert_cash_balance(smoke, "R$ 100,00")

        print("AVD_UI_CONFIRMATION_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_CONFIRMATION_SMOKE_FAILED: {error}", file=sys.stderr)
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
