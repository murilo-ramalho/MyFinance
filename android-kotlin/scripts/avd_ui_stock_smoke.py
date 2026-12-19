#!/usr/bin/env python3
"""Exercise stock, project and production-cost UI on a disposable AVD."""

from __future__ import annotations

import argparse
import secrets
import subprocess
import string
import sys
from pathlib import Path

from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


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

        smoke.step = "synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "UiStockSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "zero-balance cash account UI"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Cadastrar conta")
        smoke.wait_for("Nova conta")
        smoke.type_field("Nome", "ui-smoke-stock-cash")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar conta")
        smoke.wait_for_scrolled("Conta salva.", contains=True)

        smoke.step = "project UI"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Criar projeto")
        smoke.wait_for("Novo projeto")
        smoke.type_field("Nome do projeto", "ui-smoke-stock-project")
        smoke.type_field("Descrição", "ui-smoke-project-description")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar projeto")
        smoke.wait_for_scrolled("Projeto salvo.", contains=True)

        smoke.step = "editing project name and description"
        smoke.scroll_to_top()
        smoke.tap_text("Editar projeto")
        smoke.wait_for("Editar projeto")
        smoke.replace_field("Nome do projeto", "ui-smoke-stock-project-edited")
        smoke.hide_keyboard()
        smoke.replace_field("Descrição", "ui-smoke-project-description-edited")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar projeto")
        smoke.wait_for_scrolled("Projeto atualizado.", contains=True)

        smoke.step = "stock item UI"
        smoke.scroll_to_top()
        smoke.tap_text("Cadastrar item de estoque")
        smoke.wait_for("Novo item de estoque")
        smoke.type_field("Nome do item", "ui-smoke-stock")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar item")
        smoke.wait_for_scrolled("Item de estoque salvo.", contains=True)

        smoke.step = "stock purchase UI"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar compra para o estoque")
        smoke.wait_for("Compra para o estoque")
        smoke.type_field("Quantidade comprada", "2,5")
        smoke.type_field("Valor total da compra", "15,00")
        smoke.type_field("Valor atribuído a este item", "15,00")
        smoke.hide_keyboard()
        smoke.tap_text("Registrar compra")
        smoke.wait_for_scrolled("Compra e entrada no estoque registradas.", contains=True)

        smoke.step = "stock consumption UI"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar consumo ou perda")
        smoke.wait_for("Consumo ou perda de estoque")
        smoke.type_field("Quantidade", "1,25")
        smoke.hide_keyboard()
        smoke.tap_text("Registrar consumo")
        smoke.wait_for_scrolled("Consumo de estoque registrado.", contains=True)

        smoke.step = "stock loss UI"
        smoke.scroll_to_top()
        smoke.tap_text("Registrar consumo ou perda")
        smoke.wait_for("Consumo ou perda de estoque")
        smoke.tap_text("Perda")
        smoke.type_field("Quantidade", "0,25")
        smoke.hide_keyboard()
        smoke.tap_text("Registrar perda")
        smoke.wait_for_scrolled("Perda de estoque registrada.", contains=True)

        smoke.step = "production cost UI"
        smoke.scroll_to_top()
        smoke.tap_text("Informar custo de produção")
        smoke.wait_for("Informar custo produtivo")
        smoke.type_field("Descrição do custo", "ui-smoke-production-cost")
        smoke.hide_keyboard()
        smoke.replace_field("Valor em reais", "7,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar custo")
        smoke.wait_for_scrolled("Custo produtivo salvo.", contains=True)

        smoke.step = "restart before persistence verification"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.tap_text("Visões")

        smoke.step = "verifying cash after stock and production entries"
        home_values: set[str] = set()
        for _ in range(12):
            nodes, _ = smoke.nodes()
            home_values.update(smoke.value(node).replace("\u00a0", " ") for node in nodes if smoke.value(node))
            if "ui-smoke-stock-cash" in home_values and any("R$ 0,00" in value for value in home_values):
                break
            smoke.scroll_form()
        else:
            raise SmokeFailure("Stock purchase or production cost unexpectedly changed the cash balance.")
        smoke.tap_text("Organizar")

        smoke.step = "verifying project, stock, production cost and cash persistence"
        visible_values: set[str] = set()
        checks = (
            "ui-smoke-stock-project-edited",
            "ui-smoke-project-description-edited",
            "ui-smoke-stock",
            "Disponível · 1 un",
            "Comprado · R$ 15,00 · consumido 1,25 · perdas 0,25 un",
            "ui-smoke-production-cost · R$ 7,00",
            "Vendas registradas R$ 0,00 · custos informados R$ 7,00",
            "Resultado dos valores informados -R$ 7,00",
            "Este resultado não garante dinheiro recebido",
        )
        for _ in range(45):
            nodes, _ = smoke.nodes()
            visible_values.update(
                smoke.value(node).replace("\u00a0", " ")
                for node in nodes if smoke.value(node)
            )
            if all(any(check in value for value in visible_values) for check in checks):
                print("AVD_UI_STOCK_SMOKE_PASSED")
                return 0
            smoke.scroll_form()
        missing = [check for check in checks if not any(check in value for value in visible_values)]
        raise SmokeFailure(f"Persisted stock values were not found: {', '.join(missing)}.")
    except SmokeFailure as error:
        print(f"AVD_UI_STOCK_SMOKE_FAILED: {error}", file=sys.stderr)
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
