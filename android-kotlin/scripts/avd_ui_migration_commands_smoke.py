#!/usr/bin/env python3
"""Exercise migration-only operation promotion and recurrence revision on an isolated AVD."""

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
    MONTH_NAMES_PT_BR,
    PACKAGE,
    SmokeFailure,
    UiSmoke,
    locate_adb,
    month_at_offset,
    month_distance,
)


def random_secret(length: int = 28) -> str:
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def visible_values(smoke: UiSmoke) -> set[str]:
    nodes, _ = smoke.nodes()
    return {smoke.value(node).replace("\u00a0", " ") for node in nodes if smoke.value(node)}


def assert_cash_position(smoke: UiSmoke, expected: str) -> None:
    smoke.step = f"verifying consolidated cash position {expected}"
    smoke.tap_text("Visões")
    smoke.wait_for_scrolled(expected, contains=True)
    values = visible_values(smoke)
    if not any(expected in value for value in values):
        raise SmokeFailure(f"The expected consolidated cash position was not visible: {expected}.")


def restart_and_unlock(smoke: UiSmoke, password: str) -> None:
    smoke.step = "restarting before persistence verification"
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
        password = random_secret()
        today = dt.date.fromisoformat(smoke.shell("date", "+%F"))

        smoke.step = "creating a synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "MigrationCommandsSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "creating a synthetic cash account"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-migration-cash")
        smoke.hide_keyboard()
        smoke.replace_field("Saldo na abertura do livro (pode ser negativo)", "100,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "creating a realized movement before promotion"
        smoke.tap_text("Mov.")
        smoke.tap_text("Nova movimentação", contains=True)
        smoke.wait_for("Nova movimentação")
        smoke.type_field("Descrição", "ui-migration-promoted")
        smoke.type_field("Valor em reais", "5,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar movimentação")
        smoke.wait_for_scrolled("Movimentação salva.", contains=True)
        assert_cash_position(smoke, "R$ 95,00")

        smoke.step = "promoting the movement while preserving its existing cash event"
        smoke.tap_text("Mov.")
        smoke.wait_for_scrolled("ui-migration-promoted")
        smoke.tap_text("Gerenciar como operação")
        smoke.wait_for("Gerenciar como operação")
        smoke.wait_for("o pagamento existente continua registrado", contains=True)
        smoke.tap_text("Converter")
        smoke.wait_for_scrolled("Movimentação convertida em operação.", contains=True)
        smoke.wait_for("ui-migration-promoted · pagamento 1", contains=True)
        assert_cash_position(smoke, "R$ 95,00")

        smoke.step = "creating a bounded simple monthly series"
        smoke.tap_text("Mov.")
        smoke.tap_text("Nova movimentação", contains=True)
        smoke.wait_for("Nova movimentação")
        smoke.type_field("Descrição", "ui-migration-series")
        smoke.type_field("Valor em reais", "10,00")
        smoke.hide_keyboard()
        smoke.tap_text("Mensal")
        initial_end_month = month_at_offset(today, 1)
        final_series_month = month_at_offset(today, 2)
        smoke.tap_text("Repetir mensalmente até", contains=True)
        smoke.wait_for("OK")
        compact_picker = smoke.advance_month_picker(month_distance(initial_end_month, final_series_month))
        # The compact spinner keeps day 1 selected; calendar mode needs a day tap.
        if not compact_picker:
            smoke.tap_text("1")
        smoke.tap_text("OK")
        final_month_label = (
            f"Repetir mensalmente até {MONTH_NAMES_PT_BR[final_series_month.month - 1]} "
            f"{final_series_month.year}"
        )
        smoke.wait_for(final_month_label)
        smoke.tap_text("Salvar movimentação")
        smoke.wait_for_scrolled("Movimentação salva.", contains=True)
        smoke.wait_for("ui-migration-series", contains=True)

        smoke.step = "revising the selected and future occurrences"
        smoke.scroll_to_top()
        smoke.tap_text("›")
        smoke.wait_for("ui-migration-series", contains=True)
        smoke.tap_text("Ações da série")
        smoke.wait_for("Revisar esta e as próximas ocorrências")
        smoke.tap_list_item("Revisar esta e as próximas ocorrências")
        smoke.wait_for("Descrição desta e das próximas ocorrências")
        smoke.replace_field("Descrição desta e das próximas ocorrências", "ui-migration-series-v2")
        smoke.replace_field("Valor por ocorrência em reais", "16,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar revisão da série")
        smoke.wait_for_scrolled("Esta e as próximas ocorrências da série foram revisadas.", contains=True)
        smoke.wait_for("ui-migration-series-v2", contains=True)
        smoke.wait_for("Ações da série")

        smoke.step = "verifying the unmaterialized future occurrence uses the revision"
        smoke.scroll_to_top()
        smoke.tap_text("›")
        smoke.wait_for("ui-migration-series-v2", contains=True)
        values = visible_values(smoke)
        if not any("R$ 16,00" in value for value in values):
            raise SmokeFailure("The revised amount did not appear on the next virtual occurrence.")

        restart_and_unlock(smoke, password)
        assert_cash_position(smoke, "R$ 85,00")
        smoke.step = "verifying revision persistence after process restart"
        smoke.tap_text("Mov.")
        smoke.tap_text("›")
        smoke.tap_text("›")
        smoke.wait_for("ui-migration-series-v2", contains=True)
        values = visible_values(smoke)
        if not any("R$ 16,00" in value for value in values):
            raise SmokeFailure("The revised amount did not persist after process restart.")
        smoke.tap_text("‹")
        smoke.wait_for("ui-migration-series-v2", contains=True)
        smoke.tap_text("‹")
        smoke.wait_for("ui-migration-series", contains=True)
        smoke.wait_for("ui-migration-promoted · pagamento 1", contains=True)

        smoke.step = "cleaning the synthetic profile"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        print("AVD_UI_MIGRATION_COMMANDS_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_MIGRATION_COMMANDS_SMOKE_FAILED: {error}", file=sys.stderr)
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
