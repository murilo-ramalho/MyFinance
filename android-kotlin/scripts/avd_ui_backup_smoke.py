#!/usr/bin/env python3
"""Restore a TypeScript-generated synthetic backup through the Android UI on an isolated AVD."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import secrets
import string
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from avd_ui_smoke import ACTIVITY, ANDROID_KOTLIN, DEFAULT_APK, MONTH_NAMES_PT_BR, PACKAGE, SmokeFailure, UiSmoke, locate_adb


REPOSITORY = ANDROID_KOTLIN.parent
SYNTHETIC_ENCRYPTOR = r"""
import { createCipheriv, createDecipheriv, randomBytes, scrypt } from 'node:crypto';
import { encryptBook, SCRYPT_PROFILE } from './mobile/src/security/envelope.ts';
import { createDemoBook } from './mobile/src/demo/demoData.ts';
let input = '';
for await (const chunk of process.stdin) input += chunk;
const { password, month, today } = JSON.parse(input);
const crypto = {
  randomBytes,
  deriveKey: (secret, salt) => new Promise((resolve, reject) =>
    scrypt(secret, salt, 32, SCRYPT_PROFILE, (error, key) => error ? reject(error) : resolve(key))),
  encode: text => Buffer.from(text, 'utf8'),
  decode: bytes => Buffer.from(bytes).toString('utf8'),
  seal: (key, iv, data, aad) => {
    const cipher = createCipheriv('aes-256-gcm', key, iv);
    cipher.setAAD(aad);
    return { data: Buffer.concat([cipher.update(data), cipher.final()]), tag: cipher.getAuthTag() };
  },
  open: (key, iv, data, aad, tag) => {
    const decipher = createDecipheriv('aes-256-gcm', key, iv);
    decipher.setAAD(aad);
    decipher.setAuthTag(tag);
    return Buffer.concat([decipher.update(data), decipher.final()]);
  },
};
const book = createDemoBook(month, today);
process.stdout.write(await encryptBook(book, password, crypto));
"""


def random_secret(length: int = 36) -> str:
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def tap_picker_item(smoke: UiSmoke, label: str) -> None:
    try:
        smoke.tap_list_item(label)
    except SmokeFailure:
        smoke.tap_text(label)


def make_synthetic_backup(password: str, month: str, today: str) -> bytes:
    try:
        result = subprocess.run(
            ["node", "--experimental-strip-types", "--input-type=module", "--eval", SYNTHETIC_ENCRYPTOR],
            cwd=REPOSITORY,
            input=json.dumps({"password": password, "month": month, "today": today}),
            text=True,
            capture_output=True,
            timeout=90,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        raise SmokeFailure("Could not generate the synthetic TypeScript backup.") from error
    if result.returncode != 0 or not result.stdout:
        raise SmokeFailure("Could not generate the synthetic TypeScript backup.")
    return result.stdout.encode("utf-8")


def open_backup_picker(smoke: UiSmoke, filename: str) -> None:
    smoke.tap_text("Restaurar backup cifrado existente")
    smoke.step = "selecting the synthetic backup through Android DocumentsUI"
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
            if any(label in current_labels for label in ("Abrir", "Open", "Selecionar", "Select")):
                for button in ("Abrir", "Open", "Selecionar", "Select"):
                    if button in current_labels:
                        smoke.tap_text(button)
                        break
            return

        download_label = next((label for label in ("Downloads", "Download", "Downloads folder") if label in labels), None)
        if download_label is not None and not opened_downloads:
            tap_picker_item(smoke, download_label)
            opened_downloads = True
            time.sleep(0.7)
            continue

        if not opened_roots:
            root_label = next(
                (label for label in ("Show roots", "Mostrar raízes", "Browse", "Procurar") if label in labels),
                None,
            )
            if root_label is not None:
                smoke.tap_text(root_label)
                opened_roots = True
                time.sleep(0.5)
                continue
        time.sleep(0.5)

    nodes, _ = smoke.nodes()
    visible = " | ".join(smoke.value(node) for node in nodes if smoke.value(node))
    raise SmokeFailure(f"Synthetic backup was not visible in Android DocumentsUI; visible labels: {visible[:600]}.")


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
    device_file = ""
    temporary_backup: Path | None = None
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
        now = dt.date.today()
        month = now.strftime("%Y-%m")
        today = now.strftime("%Y-%m-%d")
        recovery_password = random_secret()
        wrong_password = random_secret()
        local_password = random_secret()
        while local_password == recovery_password:
            local_password = random_secret()
        suffix = random_secret(10)
        device_file = f"myfinance-restore-smoke-{suffix}.cofrebackup.json"
        encrypted = make_synthetic_backup(recovery_password, month, today)
        with tempfile.NamedTemporaryFile(prefix="myfinance-restore-smoke-", suffix=".cofrebackup.json", delete=False) as temporary:
            temporary.write(encrypted)
            temporary_backup = Path(temporary.name)
        del encrypted
        smoke.command("push", str(temporary_backup), f"/sdcard/Download/{device_file}", timeout=60)
        temporary_backup.unlink(missing_ok=True)
        temporary_backup = None

        smoke.step = "opening empty local profile screen"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")

        smoke.step = "checking wrong recovery password rejection"
        open_backup_picker(smoke, device_file)
        smoke.step = "loading the selected synthetic backup"
        smoke.wait_for("Arquivo selecionado. Informe a senha de recuperação para conferir o conteúdo.", contains=True)
        smoke.type_field("Senha de recuperação do backup", wrong_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Validar backup e mostrar prévia")
        smoke.step = "checking wrong recovery password rejection"
        smoke.wait_for("Senha incorreta ou arquivo adulterado.", timeout=120)
        nodes, _ = smoke.nodes()
        labels = [smoke.value(node) for node in nodes]
        if any(label.startswith("Prévia validada") or label == "Criar perfil com este backup" for label in labels):
            raise SmokeFailure("A wrong recovery password exposed the restore preview.")

        smoke.step = "reselecting backup after failed authentication"
        smoke.tap_text("Cancelar restauração")
        smoke.wait_for("Criar perfil local")
        open_backup_picker(smoke, device_file)
        smoke.step = "loading the selected synthetic backup after failed authentication"
        smoke.wait_for("Arquivo selecionado. Informe a senha de recuperação para conferir o conteúdo.", contains=True)

        smoke.step = "authenticating the TypeScript backup"
        smoke.type_field("Senha de recuperação do backup", recovery_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Validar backup e mostrar prévia")
        smoke.wait_for("Backup autenticado e validado. Confira a prévia antes de criar o perfil local.", contains=True, timeout=120)
        smoke.wait_for(f"início {month} · 12 registros simples e obrigações · 3 contas", contains=True)

        smoke.step = "restoring the synthetic book into a new local profile"
        smoke.type_field("Nome do perfil", "BackupRestoreSmoke")
        smoke.hide_keyboard()
        smoke.type_field("Nova senha local (mínimo 12 caracteres)", local_password, password=True)
        smoke.hide_keyboard()
        smoke.type_field("Confirmar nova senha local", local_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil com este backup")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "SQLCipher persistence after process restart"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.type_field("Senha local", local_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.wait_for("Início", timeout=120)

        smoke.step = "verifying restored profile counts after unlock"
        smoke.wait_for("12 movimentações · 3 contas", contains=True)

        smoke.step = "verifying a restored movement in its source month"
        smoke.tap_text("Mov.")
        smoke.wait_for(f"{MONTH_NAMES_PT_BR[now.month - 1]} {now.year}", contains=True)
        smoke.wait_for_scrolled("Salário de demonstração", contains=True, timeout=120)

        smoke.step = "cleanup of synthetic profile and backup file"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        smoke.shell("rm", "-f", f"/sdcard/Download/{device_file}")
        print("AVD_UI_BACKUP_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_BACKUP_SMOKE_FAILED: {error}", file=sys.stderr)
        return 1
    finally:
        if temporary_backup is not None:
            temporary_backup.unlink(missing_ok=True)
        if safe_to_clear and adb:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
                if device_file:
                    subprocess.run([adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{device_file}"], capture_output=True, timeout=10)
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
