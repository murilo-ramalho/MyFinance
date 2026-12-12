#!/usr/bin/env python3
"""Exercise reserve creation, editing, limits, release, and persistence on an isolated AVD."""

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
        smoke.type_field("Seu nome", "ReserveSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "two cash accounts with distinct synthetic opening balances"
        smoke.tap_text("Organizar")
        for account_name, opening_balance in (
            ("ui-smoke-reserve-cash", "30,00"),
            ("ui-smoke-reserve-other", "70,00"),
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
        smoke.replace_field("Valor reservado", "20,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar reserva")
        smoke.wait_for_scrolled("Reserva salva.", contains=True)
        assert_saved_reserve(smoke, "ui-smoke-emergency", "20,00", "ui-smoke-reserve-cash")

        smoke.step = "editing the reserve amount and name"
        smoke.scroll_to_top()
        smoke.tap_text("Editar")
        smoke.wait_for("Editar reserva")
        smoke.replace_field("Nome da reserva", "ui-smoke-emergency-edited")
        smoke.hide_keyboard()
        smoke.replace_field("Valor reservado", "25,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar reserva")
        smoke.wait_for_scrolled("Reserva salva.", contains=True)
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "25,00", "ui-smoke-reserve-cash")

        smoke.step = "rejecting a reserve above the selected account balance without partial save"
        smoke.scroll_to_top()
        smoke.tap_text("Editar")
        smoke.wait_for("Editar reserva")
        smoke.replace_field("Valor reservado", "30,01")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar reserva")
        smoke.wait_for("Reserva maior que o saldo disponível nessa conta.", contains=True)
        smoke.tap_text("Cancelar")
        smoke.wait_for_scrolled("Reserva maior que o saldo disponível nessa conta.", contains=True)
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "25,00", "ui-smoke-reserve-cash")

        smoke.step = "confirming cash did not change when the reserve changed"
        smoke.tap_text("Visões")
        smoke.wait_for_scrolled("R$ 100,00", contains=True)
        nodes, _ = smoke.nodes()
        visible = [smoke.value(node) for node in nodes if smoke.value(node)]
        if not all(name in visible for name in ("ui-smoke-reserve-cash", "ui-smoke-reserve-other")):
            raise SmokeFailure("Both cash accounts were not visible while verifying unchanged balances.")

        smoke.step = "reopening the synthetic profile to verify reserve persistence"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Organizar")
        assert_saved_reserve(smoke, "ui-smoke-emergency-edited", "25,00", "ui-smoke-reserve-cash")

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
        smoke.wait_for_scrolled("R$ 100,00", contains=True)

        print("AVD_UI_RESERVE_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_RESERVE_SMOKE_FAILED: {error}", file=sys.stderr)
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
