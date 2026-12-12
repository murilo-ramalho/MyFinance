#!/usr/bin/env python3
"""Verify that canceling an installment operation preserves four paid installments on an isolated AVD."""

from __future__ import annotations

import argparse
import datetime as dt
import secrets
import string
import subprocess
import sys
import time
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
        smoke.type_field("Seu nome", "UiCancelSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "cash account UI"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-cancel-cash")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "50,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "create 12-installment operation"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-cancel-12")
        smoke.type_field("Valor total em reais", "12,00")
        smoke.hide_keyboard()
        smoke.replace_field("Quantidade de parcelas", "12")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("ui-cancel-12", contains=True)

        today_text = smoke.shell("date", "+%F")
        today = dt.date.fromisoformat(today_text)
        paid_dates: list[dt.date] = []
        for position in range(1, 5):
            smoke.step = f"settle installment {position} of 12"
            smoke.scroll_to_top()
            smoke.tap_text("Registrar pagamento")
            smoke.wait_for(f"Parcela {position}/12", contains=True)
            paid_on = today - dt.timedelta(days=position - 1)
            smoke.tap_text("Data efetiva", contains=True)
            smoke.select_day(paid_on, paid_on.replace(day=1))
            smoke.tap_text("Confirmar pagamento")
            smoke.wait_for_scrolled("Pagamento registrado.", contains=True)
            paid_dates.append(paid_on)

        smoke.step = "review collective cancellation before confirmation"
        smoke.scroll_to_top()
        smoke.tap_text("Cancelar parcelas pendentes desta operação")
        smoke.wait_for("Dispensar parcelas pendentes?")
        smoke.wait_for("8 parcela(s), R$ 8,00 em aberto.", contains=True)
        smoke.tap_text("Voltar")
        time.sleep(0.5)

        smoke.step = "confirm cancellation of only the eight pending installments"
        smoke.scroll_to_top()
        smoke.tap_text("Cancelar parcelas pendentes desta operação")
        smoke.wait_for("Dispensar parcelas pendentes?")
        smoke.wait_for("8 parcela(s), R$ 8,00 em aberto.", contains=True)
        smoke.tap_text("Confirmar dispensa")
        smoke.wait_for_scrolled("Pendências da operação canceladas; pagamentos históricos foram preservados.", contains=True)
        smoke.wait_for_scrolled("Nenhuma parcela em aberto.")

        smoke.step = "restart and unlock before persistence verification"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Organizar")

        smoke.step = "verify four distinct settlements and no open installments after restart"
        smoke.wait_for_scrolled("Nenhuma parcela em aberto.")
        smoke.scroll_to_top()
        payment_rows: set[str] = set()
        for _ in range(24):
            nodes, _ = smoke.nodes()
            payment_rows.update(
                smoke.value(node)
                for node in nodes
                if smoke.value(node).startswith("Pagamento ·") and "ui-cancel-12" not in smoke.value(node)
            )
            if len(payment_rows) >= 4:
                break
            smoke.scroll_form()

        expected_dates = {value.strftime("%d/%m/%Y") for value in paid_dates}
        stored_dates = {
            date_text
            for row in payment_rows
            for date_text in expected_dates
            if date_text in row
        }
        if len(payment_rows) != 4 or stored_dates != expected_dates:
            raise SmokeFailure(
                "Expected four distinct historical payments after restart; "
                f"found {len(payment_rows)} rows and {len(stored_dates)} expected dates."
            )
        smoke.wait_for_scrolled("Nenhuma parcela em aberto.")
        print("AVD_UI_CANCELLATION_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_CANCELLATION_SMOKE_FAILED: {error}", file=sys.stderr)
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
