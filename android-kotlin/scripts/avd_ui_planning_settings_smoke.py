#!/usr/bin/env python3
"""Verify profile name, cushion, planning horizon and time zone persist on an isolated AVD."""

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


def movement_date_label(smoke: UiSmoke) -> str:
    labels = [smoke.value(node).replace("\u00a0", " ") for node in smoke.nodes()[0] if smoke.value(node)]
    return next((label for label in labels if label.startswith("Lista:") and "Fato:" in label and "Caixa:" in label), "")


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
        password = random_secret()

        smoke.step = "creating a synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "PlanningSettingsSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=180)

        smoke.step = "creating a movement whose civil date must remain stable"
        smoke.tap_text("＋ Registrar movimentação")
        smoke.wait_for("Nova movimentação")
        smoke.type_field("Descrição", "ui-planning-date-preserved")
        smoke.type_field("Valor em reais", "1,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar movimentação")
        smoke.wait_for("Movimentação salva.")
        smoke.wait_for("ui-planning-date-preserved")
        original_date_label = movement_date_label(smoke)
        if not original_date_label:
            raise SmokeFailure("The synthetic movement's civil dates were not visible before changing the time zone.")

        smoke.step = "saving a nonnegative protected cushion"
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("Planejamento")
        smoke.tap_text("Ajustar margem de segurança")
        smoke.replace_field("Margem protegida em reais", "11,37")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar margem")
        smoke.wait_for_scrolled("Margem protegida · R$ 11,37", contains=True)

        smoke.step = "saving the planning horizon and time zone"
        smoke.tap_text("Configurar horizonte e fuso")
        smoke.tap_text("90 dias")
        smoke.replace_field("Fuso de planejamento", "America/Sao_Paulo")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar horizonte e fuso")
        smoke.wait_for_scrolled("Horizonte · 90 dias · fuso · America/Sao_Paulo", contains=True)

        smoke.step = "rejecting an invalid time zone without saving it"
        smoke.tap_text("Configurar horizonte e fuso")
        smoke.replace_field("Fuso de planejamento", "Invalid/Timezone")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar horizonte e fuso")
        smoke.scroll_to_top()
        smoke.wait_for("Fuso de planejamento inválido.")
        smoke.tap_text("Fechar calendário e horizonte")

        smoke.step = "saving a display name in the encrypted book"
        smoke.tap_text("Perfil")
        smoke.tap_text("Editar nome de exibição")
        smoke.replace_field("Nome de exibição (até 50 caracteres)", "PerfilTeste")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar nome de exibição")
        smoke.wait_for("Olá, PerfilTeste", contains=True)

        smoke.step = "reopening the app to check persisted preferences"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Olá, PerfilTeste", contains=True, timeout=180)

        smoke.step = "verifying the margin and calendar settings after restart"
        smoke.tap_text("Organizar")
        smoke.wait_for_scrolled("Margem protegida · R$ 11,37", contains=True)
        smoke.wait_for_scrolled("Horizonte · 90 dias · fuso · America/Sao_Paulo", contains=True)

        smoke.step = "verifying the saved movement date was not rewritten"
        smoke.tap_text("Mov.")
        smoke.wait_for("ui-planning-date-preserved")
        persisted_date_label = movement_date_label(smoke)
        if persisted_date_label != original_date_label:
            raise SmokeFailure("Changing the planning time zone rewrote an existing civil movement date.")

        print("AVD_UI_PLANNING_SETTINGS_SMOKE_PASSED", flush=True)
        return 0
    except (SmokeFailure, OSError, subprocess.SubprocessError) as error:
        print(f"AVD_UI_PLANNING_SETTINGS_SMOKE_FAILED: {error}", file=sys.stderr, flush=True)
        return 1
    finally:
        if safe_to_clear:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], check=False, capture_output=True, timeout=30)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], check=False, capture_output=True, timeout=60)
            except (OSError, subprocess.SubprocessError):
                pass


if __name__ == "__main__":
    raise SystemExit(main())
