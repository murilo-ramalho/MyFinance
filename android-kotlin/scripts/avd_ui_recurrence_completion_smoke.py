#!/usr/bin/env python3
"""Verify day-interval and after-completion recurrence rules in an isolated AVD."""

from __future__ import annotations

import argparse
import calendar
import datetime as dt
import secrets
import string
import subprocess
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def random_secret(length: int = 28) -> str:
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def add_one_month(value: dt.date) -> dt.date:
    year = value.year + (1 if value.month == 12 else 0)
    month = 1 if value.month == 12 else value.month + 1
    return value.replace(year=year, month=month, day=min(value.day, calendar.monthrange(year, month)[1]))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for a disposable Android emulator")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK)
    parser.add_argument("--timeout", type=int, default=120)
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
        password = random_secret()
        today = smoke.shell("date", "+%F")
        today_date = dt.date.fromisoformat(today)

        smoke.step = "creating a synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "RecurrenceCompletionSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=180)

        smoke.step = "creating a cash account for synthetic recurrence rules"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-recurrence-cash")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "creating a bounded seven-day recurrence"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Nova recorrência")
        smoke.wait_for("Nova recorrência")
        smoke.type_field("Nome da recorrência", "ui-smoke-interval")
        smoke.type_field("Valor por ocorrência em reais", "9,00")
        smoke.hide_keyboard()
        smoke.tap_text("Intervalo em dias")
        smoke.replace_field("Intervalo em dias", "7")
        smoke.hide_keyboard()
        smoke.replace_field("Quantidade máxima de ciclos · opcional", "3")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar recorrência")
        smoke.wait_for_scrolled("Recorrência salva.", contains=True)

        smoke.step = "creating an after-completion monthly recurrence"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Nova recorrência")
        smoke.wait_for("Nova recorrência")
        smoke.type_field("Nome da recorrência", "ui-smoke-after-completion")
        smoke.type_field("Valor por ocorrência em reais", "8,00")
        smoke.hide_keyboard()
        smoke.tap_text("Após execução")
        smoke.tap_text("Salvar recorrência")
        smoke.wait_for_scrolled("Recorrência salva.", contains=True)

        smoke.step = "reopening the app to verify recurrence rules persist"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=180)
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("ui-smoke-interval", contains=True)
        smoke.wait_for_scrolled("A cada 7 dias", contains=True)
        smoke.wait_for_scrolled("3 ciclos", contains=True)
        smoke.wait_for_scrolled("ui-smoke-after-completion", contains=True)
        smoke.wait_for_scrolled("ainda não registrada", contains=True)

        smoke.step = "recording a real completion without creating a payment"
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("Registrar execução real")
        smoke.wait_for_scrolled("Registrar execução não confirma um pagamento.", contains=True)
        smoke.tap_text("Registrar execução real")
        smoke.select_day(today_date, today_date.replace(day=1))
        smoke.wait_for_scrolled("Execução registrada. O próximo ciclo parte desta data.", contains=True)

        smoke.step = "reopening the app to verify completion persistence"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=180)
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled(
            f"Última execução real: {today_date.day:02d}/{today_date.month:02d}/{today_date.year} · 1 ciclos confirmados",
            contains=True,
        )

        smoke.step = "confirming completion did not create a current-month payment"
        smoke.tap_text("Mov.")
        smoke.wait_for("Movimentações")
        smoke.wait_for_scrolled("ui-smoke-interval · recorrência", contains=True)
        labels = [smoke.value(node) for node in smoke.nodes()[0] if smoke.value(node)]
        if any("ui-smoke-after-completion" in label for label in labels):
            raise SmokeFailure("Recording a recurrence completion created a same-month movement or payment.")

        smoke.step = "verifying the next-month forecast is reanchored to completion"
        smoke.tap_text("›")
        smoke.wait_for("ui-smoke-after-completion · recorrência", contains=True)
        smoke.wait_for("Previsão", contains=True)
        expected = add_one_month(today_date)
        expected_label = expected.strftime("%d/%m/%Y")
        smoke.wait_for(
            f"Lista: {expected_label} · Fato: — · Previsto: {expected_label} · Caixa: {expected_label}",
            contains=True,
        )

        smoke.step = "cleanup of the synthetic profile"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        print(f"AVD_UI_RECURRENCE_COMPLETION_PASSED ({today})")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_RECURRENCE_COMPLETION_FAILED: {error}", file=sys.stderr)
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
