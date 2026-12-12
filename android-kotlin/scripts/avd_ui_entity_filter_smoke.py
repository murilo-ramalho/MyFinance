#!/usr/bin/env python3
"""Verify category/project ID filters through the UI on an isolated AVD."""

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

        smoke.step = "creating a synthetic local profile"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "EntityFilterSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.wait_for("Início", timeout=180)

        smoke.step = "creating a project to expose stable entity IDs in UI choices"
        smoke.tap_text("Organizar")
        smoke.tap_text("＋ Criar projeto")
        smoke.wait_for("Novo projeto")
        smoke.type_field("Nome do projeto", "ui-filter-project")
        smoke.type_field("Descrição", "Projeto sintético para filtros por ID")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar projeto")
        smoke.wait_for_scrolled("Projeto salvo.", contains=True)

        smoke.step = "creating a movement linked to the project/category IDs"
        smoke.tap_text("Mov.")
        smoke.tap_text("＋ Nova movimentação")
        smoke.wait_for("Nova movimentação")
        smoke.type_field("Descrição", "ui-filter-project-target")
        smoke.type_field("Valor em reais", "1,00")
        smoke.hide_keyboard()
        smoke.tap_text("Categoria · Sem categoria")
        smoke.tap_list_item("Projeto · ui-filter-project")
        smoke.tap_text("Salvar movimentação")
        smoke.wait_for_scrolled("ui-filter-project-target", contains=True)

        smoke.step = "creating a decoy movement without project/category links"
        smoke.scroll_to_top()
        smoke.tap_text("＋ Nova movimentação")
        smoke.wait_for("Nova movimentação")
        smoke.type_field("Descrição", "ui-filter-project-decoy")
        smoke.type_field("Valor em reais", "2,00")
        smoke.hide_keyboard()
        smoke.tap_text("Salvar movimentação")
        smoke.wait_for_scrolled("ui-filter-project-decoy", contains=True)

        smoke.step = "reopening the app before entity-ID filter checks"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=180)
        smoke.tap_text("Mov.")
        smoke.wait_for_scrolled("ui-filter-project-target", contains=True)
        smoke.wait_for_scrolled("ui-filter-project-decoy", contains=True)

        smoke.step = "selecting the project category by its UI entity ID"
        smoke.tap_text("Filtrar")
        smoke.wait_for("Filtrar movimentações")
        smoke.tap_text("Categoria · Todas")
        smoke.tap_list_item("Projeto")
        smoke.type_field("Buscar por descrição", "ui-filter-project-target")
        smoke.hide_keyboard()
        smoke.tap_text("Aplicar filtros")
        smoke.wait_for("ui-filter-project-target", contains=True)
        labels = [smoke.value(node) for node in smoke.nodes()[0] if smoke.value(node)]
        if any("ui-filter-project-decoy" in label for label in labels):
            raise SmokeFailure("Selecting the project category by UI did not exclude an unclassified movement.")

        smoke.step = "confirming the project category rejects an unlinked movement"
        smoke.tap_text("Filtrar · 2 filtros")
        smoke.replace_field("Buscar por descrição", "ui-filter-project-decoy")
        smoke.hide_keyboard()
        smoke.tap_text("Aplicar filtros")
        smoke.wait_for("Nenhuma movimentação corresponde aos filtros ativos.")

        smoke.step = "isolating the project ID selector"
        smoke.tap_text("Filtrar · 2 filtros")
        smoke.tap_text("Categoria · Projeto")
        smoke.tap_list_item("Todas")
        smoke.tap_text("Projeto · Todos")
        smoke.tap_list_item("ui-filter-project")
        smoke.tap_text("Aplicar filtros")
        smoke.wait_for("Nenhuma movimentação corresponde aos filtros ativos.")

        smoke.step = "confirming the project ID includes only its linked movement"
        smoke.tap_text("Filtrar · 2 filtros")
        smoke.replace_field("Buscar por descrição", "ui-filter-project-target")
        smoke.hide_keyboard()
        smoke.tap_text("Aplicar filtros")
        smoke.wait_for("ui-filter-project-target", contains=True)
        labels = [smoke.value(node) for node in smoke.nodes()[0] if smoke.value(node)]
        if any("ui-filter-project-decoy" in label for label in labels):
            raise SmokeFailure("Selecting the project ID did not exclude the unlinked movement.")

        smoke.step = "cleanup of the synthetic profile"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        print("AVD_UI_ENTITY_FILTERS_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_ENTITY_FILTERS_FAILED: {error}", file=sys.stderr)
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
