#!/usr/bin/env python3
"""Exercise CSV import preview, duplicate skipping, and persistence on an isolated AVD."""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import io
import secrets
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from avd_ui_backup_smoke import make_synthetic_backup, random_secret
from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


CSV_COLUMNS = (
    "id", "descricao", "tipo", "estado", "valor_brl", "data_fato", "data_prevista_evento", "data_caixa",
    "hora_fato", "hora_caixa", "conta_id", "categoria_id", "projeto_id", "cartao_id", "forma_pagamento",
    "moeda", "natureza_fluxo", "operacao_origem",
)


def make_synthetic_csv(today: str, new_id: str) -> bytes:
    rows = [
        list(CSV_COLUMNS),
        ["demo-salary", "CSV duplicate override", "income", "realized", "999,00", today, "", today, "", "", "digital", "", "", "", "", "BRL", "external", ""],
        [new_id, "CSV import smoke", "expense", "realized", "123,45", today, "", today, "", "", "digital", "", "", "", "", "BRL", "external", ""],
        [f"{new_id}-formula", "=1+1", "expense", "realized", "1,00", today, "", today, "", "", "digital", "", "", "", "", "BRL", "external", ""],
    ]
    output = io.StringIO(newline="")
    csv.writer(output, delimiter=";", quotechar='"', quoting=csv.QUOTE_ALL, lineterminator="\r\n").writerows(rows)
    return output.getvalue().encode("utf-8")


def tap_picker_item(smoke: UiSmoke, label: str) -> None:
    try:
        smoke.tap_list_item(label)
    except SmokeFailure:
        smoke.tap_text(label)


def open_csv_picker(smoke: UiSmoke, filename: str) -> None:
    smoke.tap_text("Importar movimentações CSV")
    smoke.step = "selecting the synthetic CSV through Android DocumentsUI"
    deadline = time.monotonic() + 45
    opened_downloads = False
    opened_roots = False
    while time.monotonic() < deadline:
        nodes, _ = smoke.nodes()
        labels = [smoke.value(node) for node in nodes if smoke.value(node)]
        if filename in labels:
            tap_picker_item(smoke, filename)
            time.sleep(0.7)
            current, _ = smoke.nodes()
            current_labels = [smoke.value(node) for node in current if smoke.value(node)]
            for button in ("Abrir", "Open", "Selecionar", "Select"):
                if button in current_labels:
                    smoke.tap_text(button)
                    break
            return

        download_label = next((label for label in ("Downloads", "Download", "Downloads folder") if label in labels), None)
        if download_label is not None and not opened_downloads:
            tap_picker_item(smoke, download_label)
            opened_downloads = True
            continue

        if not opened_roots:
            root_label = next((label for label in ("Show roots", "Mostrar raízes", "Browse", "Procurar") if label in labels), None)
            if root_label is not None:
                smoke.tap_text(root_label)
                opened_roots = True
                continue
        time.sleep(0.5)

    nodes, _ = smoke.nodes()
    visible = " | ".join(smoke.value(node) for node in nodes if smoke.value(node))
    raise SmokeFailure(f"Synthetic CSV was not visible in Android DocumentsUI; visible labels: {visible[:600]}.")


def collect_movement_labels(smoke: UiSmoke) -> set[str]:
    visible_values: set[str] = set()
    required = {"CSV import smoke", "=1+1", "Salário de demonstração", "Saída · R$ 123,45 · Realizado"}
    for _ in range(24):
        nodes, _ = smoke.nodes()
        visible_values.update(smoke.value(node) for node in nodes if smoke.value(node))
        if required.issubset(visible_values):
            return visible_values
        smoke.scroll_form()
        time.sleep(0.3)
    missing = sorted(required - visible_values)
    raise SmokeFailure(f"Persisted CSV movements were not visible: {', '.join(missing)}.")


def save_csv_export_with_documents_ui(smoke: UiSmoke) -> None:
    smoke.step = "saving exported movements through Android DocumentsUI"
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        nodes, _ = smoke.nodes()
        labels = [smoke.value(node) for node in nodes if smoke.value(node)]
        save_label = next((label for label in labels if label.casefold() in {"salvar", "save"}), None)
        if save_label is not None:
            smoke.tap_text(save_label)
            return
        time.sleep(0.5)
    raise SmokeFailure("The save action was not visible in DocumentsUI for CSV export.")


def verify_csv_export(path: Path, movement_id: str) -> None:
    try:
        with path.open("r", encoding="utf-8-sig", newline="") as stream:
            rows = list(csv.reader(stream, delimiter=";", quotechar='"', strict=True))
    except (OSError, UnicodeDecodeError, csv.Error) as error:
        raise SmokeFailure("Could not parse the CSV exported by the Kotlin UI.") from error
    if not rows or rows[0] != list(CSV_COLUMNS):
        raise SmokeFailure("The exported CSV header did not match the supported movement format.")
    title_index = rows[0].index("descricao")
    id_index = rows[0].index("id")
    matches = [row for row in rows[1:] if len(row) == len(rows[0]) and row[id_index] == movement_id]
    if len(matches) != 1 or matches[0][title_index] != "'=1+1":
        raise SmokeFailure("The UI export did not neutralize the formula-like title exactly once.")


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
    backup_file = ""
    csv_file = ""
    csv_export_prefix = ""
    csv_export_file = ""
    csv_export_prefix_was_absent = False
    csv_export_launched = False
    local_export: Path | None = None
    local_backup: Path | None = None
    local_csv: Path | None = None
    csv_movement_id = ""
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
        device_today = smoke.shell("date", "+%F")
        csv_export_prefix = f"myfinance-movimentacoes-{device_today}"
        initial_downloads = set(smoke.shell("ls", "-1", "/sdcard/Download").splitlines())
        if any(name.startswith(csv_export_prefix) for name in initial_downloads):
            raise SmokeFailure("A same-day CSV export already exists in AVD Downloads; refusing to overwrite it.")
        csv_export_prefix_was_absent = True
        recovery_password = random_secret()
        local_password = random_secret()
        wrong_local_password = random_secret()
        while local_password == recovery_password:
            local_password = random_secret()
        while wrong_local_password in {local_password, recovery_password}:
            wrong_local_password = random_secret()
        suffix = random_secret(10)
        backup_file = f"myfinance-csv-smoke-{suffix}.cofrebackup.json"
        csv_file = f"myfinance-csv-smoke-{suffix}.csv"
        csv_movement_id = f"csv-ui-smoke-{secrets.token_hex(12)}"
        encrypted = make_synthetic_backup(recovery_password, device_today[:7], device_today)
        with tempfile.NamedTemporaryFile(prefix="myfinance-csv-smoke-", suffix=".cofrebackup.json", delete=False) as temporary:
            temporary.write(encrypted)
            local_backup = Path(temporary.name)
        del encrypted
        with tempfile.NamedTemporaryFile(prefix="myfinance-csv-smoke-", suffix=".csv", delete=False) as temporary:
            temporary.write(make_synthetic_csv(device_today, csv_movement_id))
            local_csv = Path(temporary.name)
        smoke.command("push", str(local_backup), f"/sdcard/Download/{backup_file}", timeout=60)
        smoke.command("push", str(local_csv), f"/sdcard/Download/{csv_file}", timeout=60)
        local_backup.unlink(missing_ok=True)
        local_backup = None
        local_csv.unlink(missing_ok=True)
        local_csv = None

        smoke.step = "opening empty local profile screen"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        smoke.step = "selecting the TypeScript fixture backup"
        from avd_ui_backup_smoke import open_backup_picker
        open_backup_picker(smoke, backup_file)
        smoke.wait_for("Arquivo selecionado. Informe a senha de recuperação para conferir o conteúdo.", contains=True)
        smoke.type_field("Senha de recuperação do backup", recovery_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Validar backup e mostrar prévia")
        smoke.wait_for("Backup autenticado e validado. Confira a prévia antes de criar o perfil local.", contains=True, timeout=120)
        smoke.type_field("Nome do perfil", "CsvImportSmoke")
        smoke.hide_keyboard()
        smoke.type_field("Nova senha local (mínimo 12 caracteres)", local_password, password=True)
        smoke.hide_keyboard()
        smoke.type_field("Confirmar nova senha local", local_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil com este backup")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "opening the CSV import screen"
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        open_csv_picker(smoke, csv_file)
        smoke.step = "reauthenticating before CSV preview"
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.wait_for("Arquivo CSV selecionado. Desbloqueie o cofre para validar a prévia.")
        smoke.type_field("Senha local", wrong_local_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Senha incorreta ou arquivo adulterado.", timeout=180)
        smoke.wait_for("Desbloquear cofre")
        nodes, _ = smoke.nodes()
        labels = [smoke.value(node) for node in nodes]
        if any("Prévia do CSV" in label for label in labels):
            raise SmokeFailure("A wrong local password exposed the CSV preview.")

        smoke.step = "retrying CSV preview with the correct local password"
        smoke.type_field("Senha local", local_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.wait_for("Prévia do CSV", timeout=90)
        smoke.wait_for("3 registro(s) · 1 ID(s) já existentes · 2 novo(s)", contains=True)
        smoke.wait_for("IDs existentes serão pulados; nenhum registro atual será substituído.")

        smoke.step = "importing only the new CSV movement"
        smoke.tap_text("Importar 2 registro(s) novo(s)")
        smoke.wait_for("2 movimentação(ões) importada(s); IDs existentes foram pulados.", contains=True, timeout=120)
        smoke.tap_text("Mov.")
        movement_labels = collect_movement_labels(smoke)
        if "CSV duplicate override" in movement_labels:
            raise SmokeFailure("Importing a duplicate ID replaced the existing movement.")

        smoke.step = "SQLCipher persistence after process restart"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", local_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)
        smoke.wait_for("14 movimentações · 3 contas", contains=True)
        smoke.tap_text("Mov.")
        movement_labels = collect_movement_labels(smoke)
        if "CSV duplicate override" in movement_labels:
            raise SmokeFailure("Importing a duplicate ID replaced the existing movement.")

        smoke.step = "exporting the persisted formula-like movement through the UI"
        smoke.tap_text("Organizar")
        smoke.scroll_to_top()
        smoke.tap_text("Exportar movimentações CSV")
        csv_export_launched = True
        save_csv_export_with_documents_ui(smoke)
        smoke.wait_for("CSV salvo.", contains=True, timeout=90)
        exported = [name for name in smoke.shell("ls", "-1", "/sdcard/Download").splitlines() if name.startswith(csv_export_prefix)]
        if len(exported) != 1:
            raise SmokeFailure(f"Expected one UI CSV export; found {len(exported)} matching files.")
        csv_export_file = exported[0]
        with tempfile.NamedTemporaryFile(prefix="myfinance-csv-export-", suffix=".csv", delete=False) as temporary:
            local_export = Path(temporary.name)
        smoke.command("pull", f"/sdcard/Download/{csv_export_file}", str(local_export), timeout=60)
        verify_csv_export(local_export, f"{csv_movement_id}-formula")
        local_export.unlink(missing_ok=True)
        local_export = None

        smoke.step = "cleanup of the synthetic profile and files"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        smoke.shell("rm", "-f", f"/sdcard/Download/{backup_file}", f"/sdcard/Download/{csv_file}", f"/sdcard/Download/{csv_export_file}")
        csv_export_file = ""
        print("AVD_UI_CSV_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_CSV_SMOKE_FAILED: {error}", file=sys.stderr)
        return 1
    finally:
        if local_backup is not None:
            local_backup.unlink(missing_ok=True)
        if local_csv is not None:
            local_csv.unlink(missing_ok=True)
        if local_export is not None:
            local_export.unlink(missing_ok=True)
        if safe_to_clear and adb:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
                if backup_file:
                    subprocess.run([adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{backup_file}"], capture_output=True, timeout=10)
                if csv_file:
                    subprocess.run([adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{csv_file}"], capture_output=True, timeout=10)
                if csv_export_file:
                    subprocess.run([adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{csv_export_file}"], capture_output=True, timeout=10)
                elif csv_export_launched and csv_export_prefix_was_absent and csv_export_prefix:
                    listing = subprocess.run(
                        [adb, "-s", args.serial, "shell", "ls", "-1", "/sdcard/Download"],
                        capture_output=True,
                        text=True,
                        timeout=10,
                    )
                    for name in listing.stdout.splitlines():
                        if name.startswith(csv_export_prefix):
                            subprocess.run(
                                [adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{name}"],
                                capture_output=True,
                                timeout=10,
                            )
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
