#!/usr/bin/env python3
"""Exercise generic recurrence rules and forecast persistence on an isolated AVD."""

from __future__ import annotations

import argparse
import secrets
import string
import subprocess
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def random_secret(length: int = 28) -> str:
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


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

        smoke.step = "creating a synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "RecurrenceSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=180)

        smoke.step = "creating a cash account for generic recurrences"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-recurrence-cash")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "creating a bounded monthly recurrence"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Nova recorrência")
        smoke.wait_for("Nova recorrência")
        smoke.type_field("Nome da recorrência", "ui-smoke-monthly")
        smoke.type_field("Valor por ocorrência em reais", "25,00")
        smoke.hide_keyboard()
        smoke.replace_field("Quantidade máxima de ciclos · opcional", "2")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar recorrência")
        smoke.wait_for_scrolled("Recorrência salva.", contains=True)

        smoke.step = "creating a condition-only recurrence note"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Nova recorrência")
        smoke.wait_for("Nova recorrência")
        smoke.type_field("Nome da recorrência", "ui-smoke-condition")
        smoke.type_field("Valor por ocorrência em reais", "10,00")
        smoke.hide_keyboard()
        smoke.tap_text("Por condição")
        smoke.wait_for_scrolled("Condição a acompanhar")
        smoke.type_field("Condição a acompanhar", "estoque abaixo de 2 unidades")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar recorrência")
        smoke.wait_for_scrolled("Recorrência salva.", contains=True)
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("ui-smoke-condition", contains=True, timeout=60)

        smoke.step = "reopening the app to verify recurrence persistence"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=180)

        smoke.step = "verifying saved recurrence rules in Organizer"
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        smoke.wait_for_scrolled("ui-smoke-monthly", contains=True)
        smoke.wait_for_scrolled("ui-smoke-condition", contains=True)
        smoke.wait_for_scrolled("Sugestão por condição", contains=True)

        smoke.step = "verifying the first monthly forecast"
        smoke.tap_text("Mov.")
        smoke.wait_for("ui-smoke-monthly · recorrência", contains=True)
        smoke.wait_for("Previsão", contains=True)
        nodes, _ = smoke.nodes()
        labels = [smoke.value(node) for node in nodes if smoke.value(node)]
        if any("ui-smoke-condition" in label for label in labels):
            raise SmokeFailure("A condition-only rule created a movement or cash forecast.")

        smoke.step = "verifying the second monthly occurrence"
        smoke.tap_text("›")
        smoke.wait_for("ui-smoke-monthly · recorrência", contains=True)

        smoke.step = "verifying the recurrence count boundary"
        smoke.tap_text("›")
        smoke.wait_for("Nenhuma movimentação neste mês.")

        smoke.step = "materializing the first generic forecast for the pending-scope action"
        smoke.tap_repeated("‹", 2)
        smoke.wait_for("ui-smoke-monthly · recorrência", contains=True)
        smoke.tap_text("Ações da recorrência")
        smoke.tap_list_item("Materializar somente esta previsão")
        smoke.wait_for("Ocorrência criada como previsão.")
        smoke.wait_for("ui-smoke-monthly", contains=True)

        smoke.step = "reviewing recurrence actions on the materialized pending occurrence"
        smoke.tap_text("Ações da recorrência")
        smoke.tap_list_item("Cancelar somente esta ocorrência")
        smoke.wait_for("Cancelar esta ocorrência?")
        smoke.wait_for("Ocorrências selecionadas: 1 previsão(ões) e 0 compromisso(s).", contains=True)
        smoke.tap_text("Voltar")
        smoke.wait_for("ui-smoke-monthly", contains=True)

        smoke.tap_text("›")
        smoke.wait_for("ui-smoke-monthly · recorrência", contains=True)

        smoke.step = "canceling all materialized pending generic occurrences"
        smoke.tap_text("Ações da recorrência")
        smoke.tap_list_item("Cancelar todas as pendentes conhecidas")
        smoke.wait_for("Cancelar pendências conhecidas?")
        smoke.wait_for("Ocorrências selecionadas: 1 previsão(ões) e 0 compromisso(s).", contains=True)
        smoke.tap_text("Confirmar cancelamento")
        smoke.wait_for("Ocorrências pendentes conhecidas foram canceladas; a regra continua ativa.")
        smoke.wait_for("ui-smoke-monthly · recorrência", contains=True)

        smoke.step = "confirming pending cancellation leaves the first occurrence canceled"
        smoke.tap_text("‹")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.tap_text("›")
        smoke.wait_for("ui-smoke-monthly · recorrência", contains=True)

        smoke.step = "ending a bounded generic recurrence and checking the affected forecast count"
        smoke.tap_text("Ações da recorrência")
        smoke.tap_list_item("Encerrar a regra inteira")
        smoke.wait_for("Encerrar a regra inteira?")
        smoke.wait_for("Ocorrências selecionadas: 1 previsão(ões) e 0 compromisso(s).", contains=True)
        smoke.tap_text("Confirmar cancelamento")
        smoke.wait_for("A regra foi encerrada; ocorrências realizadas e pagamentos foram preservados.")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.tap_text("‹")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.tap_text("›")
        smoke.wait_for("Nenhuma movimentação neste mês.")

        smoke.step = "reopening the app to verify recurrence cancellation persistence"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=180)
        smoke.tap_text("Mov.")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.tap_text("›")
        smoke.wait_for("Nenhuma movimentação neste mês.")

        smoke.step = "creating an unbounded generic recurrence for the no-finite-count confirmation"
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        smoke.tap_text("＋ Nova recorrência")
        smoke.wait_for("Nova recorrência")
        smoke.type_field("Nome da recorrência", "ui-smoke-unbounded")
        smoke.type_field("Valor por ocorrência em reais", "7,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar recorrência")
        smoke.wait_for_scrolled("Recorrência salva.", contains=True)

        smoke.step = "confirming an unbounded rule reports no finite virtual count"
        smoke.tap_text("Mov.")
        smoke.tap_text("‹")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.tap_text("›")
        smoke.wait_for("ui-smoke-unbounded · recorrência", contains=True)
        smoke.tap_text("Ações da recorrência")
        smoke.tap_list_item("Encerrar a regra inteira")
        smoke.wait_for("Encerrar a regra inteira?")
        smoke.wait_for(
            "A contagem das previsões virtuais não foi calculada; a ação ainda interrompe a geração futura da regra.",
            contains=True,
        )
        smoke.tap_text("Confirmar cancelamento")
        smoke.wait_for("A regra foi encerrada; ocorrências realizadas e pagamentos foram preservados.")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.tap_text("›")
        smoke.wait_for("Nenhuma movimentação neste mês.")

        smoke.step = "reopening the app to verify unbounded rule termination persistence"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=180)
        smoke.tap_text("Mov.")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.tap_text("›")
        smoke.wait_for("Nenhuma movimentação neste mês.")

        smoke.step = "cleanup of the synthetic profile"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        print(f"AVD_UI_RECURRENCE_SMOKE_PASSED ({today})")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_RECURRENCE_SMOKE_FAILED: {error}", file=sys.stderr)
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
