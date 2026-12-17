#!/usr/bin/env python3
"""Verify cancellation of an unreceived sale through the isolated Kotlin UI."""

from __future__ import annotations

import argparse
import datetime as dt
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
    parser.add_argument("--adb", type=Path, help="Path to adb; defaults to the configured Android SDK")
    parser.add_argument("--timeout", type=int, default=180)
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
        smoke.type_field("Seu nome", "UiUnreceivedSaleSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "opening cash account"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-sale-cash")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "300,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "forecast receivable wording and cancellation"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-smoke-income-forecast")
        smoke.type_field("Valor total em reais", "50,00")
        smoke.hide_keyboard()
        smoke.tap_text("Entrada")
        smoke.assert_accessible_target("Entrada", "android.widget.RadioButton", selected=True)
        smoke.tap_text("Previsão")
        smoke.assert_accessible_target("Previsão", "android.widget.RadioButton", selected=True)
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("ui-smoke-income-forecast", contains=True)
        smoke.tap_text("Cancelar expectativa de recebimento")
        smoke.wait_for("Cancelar expectativa de recebimento?")
        smoke.wait_for("Apenas esta expectativa de recebimento será cancelada", contains=True)
        smoke.wait_for("nenhum pagamento ou reembolso será criado.", contains=True)
        smoke.tap_text("Voltar")
        smoke.tap_text("Cancelar expectativa de recebimento")
        smoke.wait_for("Cancelar expectativa de recebimento?")
        smoke.tap_text("Cancelar expectativa")
        smoke.wait_for_scrolled("Obrigações atualizadas sem apagar pagamentos históricos.", contains=True)

        smoke.step = "creating future unreceived sale"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar operação parcelada")
        smoke.wait_for("Nova operação parcelada")
        smoke.type_field("Descrição", "ui-smoke-unreceived-sale")
        smoke.type_field("Valor total em reais", "200,00")
        smoke.hide_keyboard()
        smoke.tap_text("Entrada")
        smoke.assert_accessible_target("Entrada", "android.widget.RadioButton", selected=True)
        today = dt.date.fromisoformat(smoke.shell("date", "+%F"))
        due_date = today + dt.timedelta(days=1)
        smoke.tap_text("Vencimento da primeira parcela", contains=True)
        smoke.select_day(due_date, today)
        smoke.tap_text("Salvar operação")
        smoke.wait_for_scrolled("ui-smoke-unreceived-sale", contains=True)

        smoke.step = "pending sale projection and unchanged cash"
        smoke.tap_text("Início")
        smoke.wait_for("Receita projetada no ano")
        smoke.wait_for_scrolled("R$ 200,00", contains=True)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        smoke.wait_for("ui-smoke-sale-cash")
        smoke.wait_for("R$ 300,00")

        smoke.step = "confirming cancellation without inventing a return"
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        smoke.tap_text("Cancelar recebimentos pendentes")
        smoke.wait_for("Cancelar recebimentos pendentes?")
        smoke.wait_for("Confirme que estes valores não são mais devidos.", contains=True)
        smoke.wait_for("registre a devolução em uma ação separada", contains=True)
        smoke.wait_for("este cancelamento não cria pagamentos nem devoluções.", contains=True)
        smoke.tap_text("Voltar")

        smoke.step = "individual receivable cancellation wording"
        smoke.tap_text("Cancelar recebível pendente")
        smoke.wait_for("Cancelar recebível pendente?")
        smoke.wait_for("Confirme que este recebimento não é mais devido.", contains=True)
        smoke.wait_for("registre a devolução em uma ação separada", contains=True)
        smoke.wait_for("este cancelamento não cria pagamentos nem devoluções.", contains=True)
        smoke.tap_text("Voltar")

        smoke.step = "declined cancellation leaves the sale and cash untouched"
        smoke.tap_text("Início")
        smoke.wait_for_scrolled("R$ 200,00", contains=True)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        smoke.wait_for("R$ 300,00")
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("ui-smoke-unreceived-sale", contains=True)
        smoke.wait_for_scrolled("Em aberto · R$ 200,00", contains=True)

        smoke.step = "confirming cancellation without inventing a return"
        smoke.scroll_to_top()
        smoke.tap_text("Cancelar recebimentos pendentes")
        smoke.wait_for("Cancelar recebimentos pendentes?")
        smoke.wait_for("Confirme que estes valores não são mais devidos.", contains=True)
        smoke.wait_for("registre a devolução em uma ação separada", contains=True)
        smoke.wait_for("este cancelamento não cria pagamentos nem devoluções.", contains=True)
        smoke.tap_text("Confirmar cancelamento")
        smoke.wait_for_scrolled("Pendências da operação canceladas", contains=True)

        smoke.step = "cash and receivable after cancellation"
        smoke.tap_text("Início")
        smoke.wait_for("Receita projetada no ano")
        smoke.wait_for_scrolled("R$ 0,00", contains=True)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        smoke.wait_for("R$ 300,00")
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("ui-smoke-unreceived-sale", contains=True)
        smoke.wait_for_scrolled("Nenhuma parcela em aberto.")

        smoke.step = "restart and verify cancelled sale persists"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.wait_for_scrolled("Receita projetada no ano")
        smoke.wait_for_scrolled("R$ 0,00", contains=True)
        smoke.tap_text("Visões")
        smoke.wait_for("Caixa por conta")
        smoke.wait_for("ui-smoke-sale-cash")
        smoke.wait_for("R$ 300,00")
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("ui-smoke-unreceived-sale", contains=True)
        smoke.wait_for_scrolled("Nenhuma parcela em aberto.")

        print("AVD_UI_UNRECEIVED_SALE_CANCEL_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_UNRECEIVED_SALE_CANCEL_FAILED: {error}", file=sys.stderr)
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
