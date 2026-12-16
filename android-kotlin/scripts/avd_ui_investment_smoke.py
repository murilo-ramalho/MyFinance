#!/usr/bin/env python3
"""Exercise investment asset, trade and dividend UI persistence on an isolated AVD."""

from __future__ import annotations

import argparse
import datetime as dt
import secrets
import shutil
import string
import subprocess
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb, month_distance


def choose_date(smoke: UiSmoke, value: dt.date, initial: dt.date) -> None:
    smoke.wait_for("OK")
    month_change = month_distance(initial, value)
    if month_change > 0:
        smoke.advance_month_picker(month_change)
    elif month_change < 0:
        for _ in range(-month_change):
            smoke.tap_text("Previous month")
    smoke.select_day(value, value.replace(day=1))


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
        today = dt.date.fromisoformat(smoke.shell("date", "+%F"))
        expected_dividend_on = today - dt.timedelta(days=1)

        smoke.step = "synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "UiInvestmentSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "cash account UI"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-investment-cash")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "1000,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "investment asset UI"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Cadastrar ativo")
        smoke.wait_for("Cadastrar ativo")
        smoke.type_field("Nome do ativo", "ui-smoke-asset")
        smoke.hide_keyboard()
        smoke.ensure_visible("Valor de mercado por unidade (R$)")
        smoke.replace_field("Valor de mercado por unidade (R$)", "60,00")
        smoke.hide_keyboard()
        smoke.type_field("Provento estimado por unidade (R$)", "1,25")
        smoke.hide_keyboard()
        smoke.type_field("Periodicidade estimada em meses", "1")
        smoke.hide_keyboard()
        smoke.tap_text("Próximo pagamento estimado", contains=True)
        choose_date(smoke, expected_dividend_on, today)
        expected_dividend_label = expected_dividend_on.strftime("%d/%m/%Y")
        smoke.wait_for(f"Próximo pagamento estimado · {expected_dividend_label}")
        smoke.tap_text("Salvar ativo")
        smoke.wait_for_scrolled("Ativo e avaliação salvos.", contains=True)

        smoke.step = "investment purchase UI"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar aporte ou resgate")
        smoke.wait_for("Aporte ou resgate · ui-smoke-asset")
        smoke.type_field("Quantidade de unidades", "2")
        smoke.hide_keyboard()
        smoke.ensure_visible("Valor total da compra (R$)")
        smoke.type_field("Valor total da compra (R$)", "100,00")
        smoke.hide_keyboard()
        smoke.tap_text("Registrar aporte")
        smoke.wait_for_scrolled("Aporte registrado.", contains=True)

        smoke.step = "partial investment sale UI"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar aporte ou resgate")
        smoke.wait_for("Aporte ou resgate · ui-smoke-asset")
        smoke.tap_text("Resgate / venda")
        smoke.type_field("Quantidade de unidades", "0,5")
        smoke.hide_keyboard()
        smoke.ensure_visible("Valor líquido recebido (R$)")
        smoke.type_field("Valor líquido recebido (R$)", "35,00")
        smoke.hide_keyboard()
        smoke.ensure_visible("Custo de aquisição baixado (R$)")
        smoke.replace_field("Custo de aquisição baixado (R$)", "25,00")
        smoke.hide_keyboard()
        smoke.tap_text("Registrar resgate")
        smoke.wait_for_scrolled("Resgate registrado.", contains=True)

        smoke.step = "checking dividend estimate without posting cash"
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("Caixa R$ 935,00", contains=True)
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("Hipótese:", contains=True)
        smoke.wait_for_scrolled("R$ 1,25 por unidade", contains=True)

        smoke.step = "registering an actual linked dividend receipt"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar provento recebido")
        smoke.wait_for("Registrar provento recebido · ui-smoke-asset")
        smoke.type_field("Valor efetivamente recebido (R$)", "2,75")
        smoke.hide_keyboard()
        smoke.wait_for(f"Data esperada · {expected_dividend_label}")
        smoke.tap_text("Salvar recebimento")
        smoke.wait_for_scrolled("Provento recebido e registrado no caixa.", contains=True)

        smoke.step = "restart before persistence verification"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Organizar")

        smoke.step = "verifying investment position and cash persistence"
        visible_values: set[str] = set()
        checks = (
            "ui-smoke-investment-cash",
            "ui-smoke-asset",
            "Caixa R$ 937,75",
            "1,5 unidades",
            "custo R$ 75,00",
            "Mercado R$ 90,00",
            "realizado R$ 10,00",
            "Não realizado R$ 15,00",
        )
        for _ in range(35):
            nodes, _ = smoke.nodes()
            visible_values.update(
                smoke.value(node).replace("\u00a0", " ")
                for node in nodes if smoke.value(node)
            )
            if all(any(check in value for value in visible_values) for check in checks):
                print("AVD_UI_INVESTMENT_SMOKE_PASSED")
                return 0
            smoke.scroll_form()
        missing = [check for check in checks if not any(check in value for value in visible_values)]
        raise SmokeFailure(f"Persisted investment values were not found: {', '.join(missing)}.")
    except SmokeFailure as error:
        print(f"AVD_UI_INVESTMENT_SMOKE_FAILED: {error}", file=sys.stderr)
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
