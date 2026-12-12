#!/usr/bin/env python3
"""Verify obligation rescheduling preserves its due date across an app restart."""

from __future__ import annotations

import argparse
import datetime as dt
import secrets
import string
import subprocess
import sys
from pathlib import Path

from avd_ui_smoke import (
    ACTIVITY,
    DEFAULT_APK,
    PACKAGE,
    SmokeFailure,
    UiSmoke,
    locate_adb,
    month_distance,
)


def choose_date(smoke: UiSmoke, value: dt.date, initial: dt.date) -> None:
    smoke.wait_for("OK")
    month_change = month_distance(initial, value)
    if month_change > 0:
        smoke.advance_month_picker(month_change)
    elif month_change < 0:
        for _ in range(-month_change):
            smoke.tap_text("Previous month")
    smoke.select_day(value, value.replace(day=1))


def restart_and_unlock(smoke: UiSmoke, password: str) -> None:
    smoke.step = "restarting before obligation date persistence verification"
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
        today = dt.date.fromisoformat(smoke.shell("date", "+%F"))
        planned_on = today + dt.timedelta(days=7)

        smoke.step = "synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "UiRescheduleSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "creating a synthetic cash account"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-reschedule-cash")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "100,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "creating an open synthetic commitment"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-reschedule-obligation")
        smoke.type_field("Valor total em reais", "21,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("Operação salva.", contains=True)

        smoke.step = "rescheduling while preserving the original due date"
        smoke.tap_text("Reagendar sem alterar vencimento")
        choose_date(smoke, planned_on, today)
        smoke.wait_for_scrolled("Pagamento reagendado; o vencimento original foi preservado.", contains=True)
        original_label = f"Vencimento original · {today.strftime('%d/%m/%Y')}"
        planned_label = f"Pagamento previsto · {planned_on.strftime('%d/%m/%Y')}"
        smoke.wait_for_scrolled(original_label, contains=True)
        smoke.wait_for_scrolled(planned_label, contains=True)

        smoke.step = "reopening the date picker at the saved planned date"
        smoke.tap_text("Reagendar sem alterar vencimento")
        smoke.wait_for("OK")
        smoke.tap_text("OK")
        smoke.wait_for_scrolled("Pagamento reagendado; o vencimento original foi preservado.", contains=True)
        smoke.wait_for_scrolled(original_label, contains=True)
        smoke.wait_for_scrolled(planned_label, contains=True)

        restart_and_unlock(smoke, password)
        smoke.step = "verifying both obligation dates after restart"
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("ui-reschedule-obligation")
        smoke.wait_for_scrolled(original_label, contains=True)
        smoke.wait_for_scrolled(planned_label, contains=True)

        print("AVD_UI_RESCHEDULE_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_RESCHEDULE_SMOKE_FAILED: {error}", file=sys.stderr)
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
