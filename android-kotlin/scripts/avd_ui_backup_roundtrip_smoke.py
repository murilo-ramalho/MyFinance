#!/usr/bin/env python3
"""Export and restore a complete synthetic backup through Android UI on an isolated AVD."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import secrets
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from avd_ui_backup_smoke import REPOSITORY, open_backup_picker, random_secret
from avd_ui_smoke import ACTIVITY, DEFAULT_APK, MONTH_NAMES_PT_BR, PACKAGE, SmokeFailure, UiSmoke, locate_adb
from avd_ui_upgrade_smoke import apk_package_version, installed_version_code


SYNTHETIC_COMPLETE_ENCRYPTOR = r"""
import { createCipheriv, createDecipheriv, randomBytes, scrypt } from 'node:crypto';
import { encryptBook, SCRYPT_PROFILE } from './mobile/src/security/envelope.ts';
import { createCompleteMigrationBook } from './mobile/tests/fixtures/completeMigrationBook.ts';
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
process.stdout.write(await encryptBook(createCompleteMigrationBook(month, today), password, crypto));
"""

VERIFY_EXPORTED_ENVELOPE = r"""
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createCipheriv, createDecipheriv, randomBytes, scrypt } from 'node:crypto';
import { decryptBook, SCRYPT_PROFILE } from './mobile/src/security/envelope.ts';
import { createCompleteMigrationBook } from './mobile/tests/fixtures/completeMigrationBook.ts';
let input = '';
for await (const chunk of process.stdin) input += chunk;
const { password, month, today, path } = JSON.parse(input);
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
const actual = await decryptBook(readFileSync(path, 'utf8'), password, crypto);
assert.deepEqual(actual, createCompleteMigrationBook(month, today));
process.stdout.write('TYPESCRIPT_BACKUP_INTEROP_PASSED');
"""


def make_complete_synthetic_backup(password: str, month: str, today: str) -> bytes:
    try:
        result = subprocess.run(
            ["node", "--experimental-strip-types", "--input-type=module", "--eval", SYNTHETIC_COMPLETE_ENCRYPTOR],
            cwd=REPOSITORY,
            input=json.dumps({"password": password, "month": month, "today": today}),
            text=True,
            capture_output=True,
            timeout=120,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        raise SmokeFailure("Could not generate the complete synthetic TypeScript backup.") from error
    if result.returncode != 0 or not result.stdout:
        raise SmokeFailure("Could not generate the complete synthetic TypeScript backup.")
    return result.stdout.encode("utf-8")


def verify_typescript_backup(path: Path, password: str, month: str, today: str) -> None:
    try:
        result = subprocess.run(
            ["node", "--experimental-strip-types", "--input-type=module", "--eval", VERIFY_EXPORTED_ENVELOPE],
            cwd=REPOSITORY,
            input=json.dumps({"password": password, "month": month, "today": today, "path": str(path)}),
            text=True,
            capture_output=True,
            timeout=120,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        raise SmokeFailure("Could not verify the exported backup with the TypeScript implementation.") from error
    if result.returncode != 0 or result.stdout != "TYPESCRIPT_BACKUP_INTEROP_PASSED":
        raise SmokeFailure("The Kotlin-exported backup did not match the TypeScript source book.")


def save_export_with_documents_ui(smoke: UiSmoke) -> None:
    smoke.step = "saving the encrypted backup through Android DocumentsUI"
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        nodes, _ = smoke.nodes()
        labels = [smoke.value(node) for node in nodes if smoke.value(node)]
        save_label = next((label for label in labels if label.casefold() in {"salvar", "save"}), None)
        if save_label is not None:
            smoke.tap_text(save_label)
            return
        time.sleep(0.5)
    nodes, _ = smoke.nodes()
    visible = " | ".join(smoke.value(node) for node in nodes if smoke.value(node))
    raise SmokeFailure(f"The save action was not visible in DocumentsUI; visible labels: {visible[:700]}.")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for a disposable Android emulator")
    parser.add_argument("--destination-serial", help="Optional second disposable emulator for cross-device restore")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK)
    parser.add_argument("--upgrade-apk", type=Path, help="Optional newer Kotlin APK to install after restoring the full synthetic book")
    parser.add_argument("--adb", type=Path, help="Path to adb; defaults to the configured Android SDK")
    parser.add_argument("--timeout", type=int, default=120)
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This test accepts emulator serials only.")
    if args.destination_serial and not args.destination_serial.startswith("emulator-"):
        parser.error("The destination must be an Android emulator serial.")
    if args.destination_serial == args.serial:
        parser.error("Source and destination must be separate emulator instances.")
    if not args.apk.is_file():
        parser.error("Build the debug APK first or pass --apk.")
    if args.upgrade_apk is not None and not args.upgrade_apk.is_file():
        parser.error("The upgrade APK must exist.")

    safe_to_clear = False
    destination_safe_to_clear = False
    adb = ""
    destination_smoke: UiSmoke | None = None
    source_downloads_before: set[str] = set()
    destination_downloads_before: set[str] = set()
    source_downloads_baseline_ready = False
    destination_downloads_baseline_ready = False
    input_file = ""
    output_file = ""
    output_prefix = ""
    output_created = False
    destination_output_created = False
    local_input: Path | None = None
    local_export: Path | None = None
    post_restart_output_file = ""
    post_restart_output_serial = ""
    post_restart_output_created = False
    try:
        adb = str(args.adb) if args.adb is not None else locate_adb()
        if args.adb is not None and not args.adb.is_file():
            raise SmokeFailure("The supplied adb executable does not exist.")
        original_version_code: int | None = None
        upgrade_version_code: int | None = None
        if args.upgrade_apk is not None:
            original_package, original_version_code = apk_package_version(args.apk, adb)
            updated_package, upgrade_version_code = apk_package_version(args.upgrade_apk, adb)
            if original_package != PACKAGE or updated_package != PACKAGE:
                raise SmokeFailure(f"Both APKs must use the isolated package {PACKAGE}.")
            if upgrade_version_code <= original_version_code:
                raise SmokeFailure("The upgrade APK must have a higher versionCode than the restored-book APK.")
        smoke = UiSmoke(adb, args.serial, args.timeout)
        smoke.step = "emulator verification"
        if smoke.shell("getprop", "ro.kernel.qemu") != "1":
            raise SmokeFailure("The selected device is not an Android emulator.")
        if args.destination_serial:
            destination_smoke = UiSmoke(adb, args.destination_serial, args.timeout)
            destination_smoke.step = "destination emulator verification"
            if destination_smoke.shell("getprop", "ro.kernel.qemu") != "1":
                raise SmokeFailure("The destination is not an Android emulator.")

        device_today = smoke.shell("date", "+%F")
        month = device_today[:7]
        input_file = f"myfinance-roundtrip-input-{random_secret(10)}.cofrebackup.json"
        expected_export_prefix = f"myfinance-backup-{device_today}"
        source_downloads_before = set(smoke.shell("ls", "-1", "/sdcard/Download").splitlines())
        source_downloads_baseline_ready = True
        if any(name.startswith(expected_export_prefix) for name in source_downloads_before):
            raise SmokeFailure("A same-day backup already exists in AVD Downloads; refusing to overwrite it.")
        if destination_smoke is not None:
            destination_downloads_before = set(destination_smoke.shell("ls", "-1", "/sdcard/Download").splitlines())
            destination_downloads_baseline_ready = True
            if any(name.startswith(expected_export_prefix) for name in destination_downloads_before):
                raise SmokeFailure("A same-day backup already exists on the destination; refusing to overwrite it.")
        output_prefix = expected_export_prefix

        source_recovery_password = random_secret()
        local_password = random_secret()
        kotlin_recovery_password = random_secret()
        restored_local_password = random_secret()
        passwords = {source_recovery_password, local_password, kotlin_recovery_password, restored_local_password}
        if len(passwords) != 4:
            raise SmokeFailure("Synthetic credentials were not independent.")

        smoke.step = "isolated package setup"
        if upgrade_version_code is not None:
            installed_packages = smoke.shell("pm", "list", "packages", PACKAGE).splitlines()
            if f"package:{PACKAGE}" in installed_packages:
                smoke.command("shell", "am", "force-stop", PACKAGE)
                smoke.command("uninstall", PACKAGE)
        smoke.command("install", "-r", str(args.apk))
        safe_to_clear = True
        if original_version_code is not None and installed_version_code(smoke) != original_version_code:
            raise SmokeFailure("The installed original APK does not match its manifest versionCode.")
        smoke.shell("pm", "clear", PACKAGE)
        with tempfile.NamedTemporaryFile(prefix="myfinance-roundtrip-input-", suffix=".cofrebackup.json", delete=False) as temporary:
            temporary.write(make_complete_synthetic_backup(source_recovery_password, month, device_today))
            local_input = Path(temporary.name)
        smoke.command("push", str(local_input), f"/sdcard/Download/{input_file}", timeout=60)
        local_input.unlink(missing_ok=True)
        local_input = None

        smoke.step = "restoring a synthetic TypeScript backup"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        open_backup_picker(smoke, input_file)
        smoke.wait_for("Arquivo selecionado. Informe a senha de recuperação para conferir o conteúdo.", contains=True)
        smoke.type_field("Senha de recuperação do backup", source_recovery_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Validar backup e mostrar prévia")
        smoke.wait_for("Backup autenticado e validado. Confira a prévia antes de criar o perfil local.", contains=True, timeout=180)
        smoke.wait_for(f"início {month} · 18 registros simples e obrigações · 3 contas", contains=True)
        smoke.type_field("Nome do perfil", "BackupRoundTripSource")
        smoke.hide_keyboard()
        smoke.type_field("Nova senha local (mínimo 12 caracteres)", local_password, password=True)
        smoke.hide_keyboard()
        smoke.type_field("Confirmar nova senha local", local_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil com este backup")
        smoke.wait_for("Início", timeout=180)

        if upgrade_version_code is not None:
            smoke.step = "installing the newer APK over the full synthetic book"
            smoke.command("shell", "am", "force-stop", PACKAGE)
            smoke.command("install", "-r", str(args.upgrade_apk))
            if installed_version_code(smoke) != upgrade_version_code:
                raise SmokeFailure("Android package manager did not install the expected upgrade version.")

            smoke.step = "reopening the full synthetic book after APK update"
            smoke.command("shell", "am", "start", "-S", "-n", ACTIVITY)
            smoke.wait_for("Desbloquear cofre", timeout=120)
            smoke.type_field("Senha local", local_password, password=True)
            smoke.hide_keyboard()
            smoke.tap_text("Desbloquear com senha")
            smoke.wait_for("Início", timeout=180)

        smoke.step = "opening backup export settings"
        smoke.tap_text("Perfil")
        smoke.tap_text("Exportar backup cifrado")
        smoke.wait_for("Exportar backup cifrado")
        smoke.type_field("Senha local atual", local_password, password=True)
        smoke.hide_keyboard()
        smoke.type_field("Senha de recuperação (mínimo 12 caracteres)", kotlin_recovery_password, password=True)
        smoke.hide_keyboard()
        smoke.type_field("Confirmar senha de recuperação", kotlin_recovery_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Gerar arquivo cifrado")

        output_stem = f"myfinance-backup-{device_today}"
        smoke.step = "saving the encrypted backup through Android DocumentsUI"
        save_export_with_documents_ui(smoke)
        smoke.wait_for("Backup cifrado salvo.", contains=True, timeout=120)
        downloads = smoke.shell("ls", "-1", "/sdcard/Download").splitlines()
        exported_names = [name for name in downloads if name.startswith(output_stem)]
        if len(exported_names) != 1:
            raise SmokeFailure(f"Expected one exported backup in Downloads; found {len(exported_names)} matching files.")
        output_file = exported_names[0]
        output_created = True

        smoke.step = "checking that TypeScript opens the Kotlin-exported book exactly"
        with tempfile.NamedTemporaryFile(prefix="myfinance-roundtrip-export-", suffix=".cofrebackup.json", delete=False) as temporary:
            local_export = Path(temporary.name)
        smoke.command("pull", f"/sdcard/Download/{output_file}", str(local_export), timeout=60)
        verify_typescript_backup(local_export, kotlin_recovery_password, month, device_today)

        restore_smoke = smoke
        restore_file = output_file
        if destination_smoke is not None:
            destination_smoke.step = "installing the isolated app on the destination emulator"
            destination_apk = args.upgrade_apk or args.apk
            if args.upgrade_apk is not None:
                installed_packages = destination_smoke.shell("pm", "list", "packages", PACKAGE).splitlines()
                if f"package:{PACKAGE}" in installed_packages:
                    destination_smoke.command("shell", "am", "force-stop", PACKAGE)
                    destination_smoke.command("uninstall", PACKAGE)
            destination_smoke.command("install", "-r", str(destination_apk))
            destination_safe_to_clear = True
            destination_smoke.shell("pm", "clear", PACKAGE)
            destination_file = f"/sdcard/Download/{output_file}"
            destination_output_created = True
            destination_smoke.command("push", str(local_export), destination_file, timeout=60)
            restore_smoke = destination_smoke
            restore_file = output_file
        smoke.step = "clearing the synthetic source profile after export"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        local_export.unlink(missing_ok=True)
        local_export = None

        restore_smoke.step = "restoring the Kotlin-exported backup into a fresh profile"
        restore_smoke.command("shell", "am", "start", "-n", ACTIVITY)
        restore_smoke.wait_for("Criar perfil local")
        open_backup_picker(restore_smoke, restore_file)
        restore_smoke.wait_for("Arquivo selecionado. Informe a senha de recuperação para conferir o conteúdo.", contains=True)
        restore_smoke.type_field("Senha de recuperação do backup", kotlin_recovery_password, password=True)
        restore_smoke.hide_keyboard()
        restore_smoke.tap_text("Validar backup e mostrar prévia")
        restore_smoke.wait_for("Backup autenticado e validado. Confira a prévia antes de criar o perfil local.", contains=True, timeout=180)
        restore_smoke.wait_for(f"início {month} · 18 registros simples e obrigações · 3 contas", contains=True)
        restore_smoke.type_field("Nome do perfil", "BackupRoundTripRestore")
        restore_smoke.hide_keyboard()
        restore_smoke.type_field("Nova senha local (mínimo 12 caracteres)", restored_local_password, password=True)
        restore_smoke.hide_keyboard()
        restore_smoke.type_field("Confirmar nova senha local", restored_local_password, password=True)
        restore_smoke.hide_keyboard()
        restore_smoke.tap_text("Criar perfil com este backup")
        restore_smoke.wait_for("Início", timeout=180)
        # The imported file is no longer needed after profile creation. Remove it so a
        # post-restart export can use the same deterministic DocumentsUI filename.
        restore_smoke.shell("rm", "-f", f"/sdcard/Download/{restore_file}")

        restore_smoke.step = "verifying the restored Kotlin backup after restart"
        restore_smoke.command("shell", "am", "force-stop", PACKAGE)
        restore_smoke.command("shell", "am", "start", "-n", ACTIVITY)
        restore_smoke.wait_for("Desbloquear cofre", timeout=90)
        restore_smoke.type_field("Senha local", restored_local_password, password=True)
        restore_smoke.hide_keyboard()
        restore_smoke.tap_text("Desbloquear com senha")
        restore_smoke.wait_for("Início", timeout=180)
        restore_smoke.wait_for("movimentações · 3 contas", contains=True)
        restore_smoke.tap_text("Mov.")
        restore_smoke.wait_for(f"{MONTH_NAMES_PT_BR[dt.date.fromisoformat(device_today).month - 1]} {dt.date.fromisoformat(device_today).year}", contains=True)
        restore_smoke.wait_for_scrolled("Salário de demonstração", contains=True, timeout=120)

        restore_smoke.step = "exporting the restored SQLCipher book after restart"
        restore_smoke.tap_text("Perfil")
        restore_smoke.tap_text("Exportar backup cifrado")
        restore_smoke.wait_for("Exportar backup cifrado")
        restore_smoke.type_field("Senha local atual", restored_local_password, password=True)
        restore_smoke.hide_keyboard()
        restore_smoke.type_field("Senha de recuperação (mínimo 12 caracteres)", kotlin_recovery_password, password=True)
        restore_smoke.hide_keyboard()
        restore_smoke.type_field("Confirmar senha de recuperação", kotlin_recovery_password, password=True)
        restore_smoke.hide_keyboard()
        restore_smoke.tap_text("Gerar arquivo cifrado")
        restore_smoke.step = "saving the post-restart SQLCipher export through Android DocumentsUI"
        save_export_with_documents_ui(restore_smoke)
        restore_smoke.wait_for("Backup cifrado salvo.", contains=True, timeout=120)
        post_restart_names = [
            name for name in restore_smoke.shell("ls", "-1", "/sdcard/Download").splitlines()
            if name.startswith(output_stem)
        ]
        if len(post_restart_names) != 1:
            raise SmokeFailure(f"Expected one post-restart backup in Downloads; found {len(post_restart_names)} matching files.")
        post_restart_output_file = post_restart_names[0]
        post_restart_output_serial = args.destination_serial or args.serial
        post_restart_output_created = True

        restore_smoke.step = "comparing the complete SQLCipher book after restart with TypeScript"
        with tempfile.NamedTemporaryFile(prefix="myfinance-roundtrip-after-restart-", suffix=".cofrebackup.json", delete=False) as temporary:
            local_export = Path(temporary.name)
        restore_smoke.command("pull", f"/sdcard/Download/{post_restart_output_file}", str(local_export), timeout=60)
        verify_typescript_backup(local_export, kotlin_recovery_password, month, device_today)
        local_export.unlink(missing_ok=True)
        local_export = None
        restore_smoke.shell("rm", "-f", f"/sdcard/Download/{post_restart_output_file}")
        post_restart_output_created = False

        smoke.step = "cleanup of synthetic profiles and backup files"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        smoke.shell("rm", "-f", f"/sdcard/Download/{input_file}", f"/sdcard/Download/{output_file}")
        if destination_smoke is not None:
            destination_smoke.command("shell", "am", "force-stop", PACKAGE)
            destination_smoke.shell("pm", "clear", PACKAGE)
            destination_smoke.shell("rm", "-f", f"/sdcard/Download/{output_file}")
            destination_output_created = False
        output_created = False
        print("AVD_UI_BACKUP_ROUNDTRIP_SMOKE_PASSED")
        if args.destination_serial:
            print("AVD_UI_BACKUP_CROSS_DEVICE_RESTORE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_BACKUP_ROUNDTRIP_SMOKE_FAILED: {error}", file=sys.stderr)
        return 1
    finally:
        if local_input is not None:
            local_input.unlink(missing_ok=True)
        if local_export is not None:
            local_export.unlink(missing_ok=True)
        if safe_to_clear and adb:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
                if input_file:
                    subprocess.run([adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{input_file}"], capture_output=True, timeout=10)
                if output_created and output_file:
                    subprocess.run([adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{output_file}"], capture_output=True, timeout=10)
                elif output_prefix and source_downloads_baseline_ready:
                    listing = subprocess.run(
                        [adb, "-s", args.serial, "shell", "ls", "-1", "/sdcard/Download"],
                        capture_output=True,
                        text=True,
                        timeout=10,
                    )
                    for name in listing.stdout.splitlines():
                        if name.startswith(output_prefix) and name not in source_downloads_before:
                            subprocess.run(
                                [adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{name}"],
                                capture_output=True,
                                timeout=10,
                            )
                if destination_safe_to_clear and args.destination_serial:
                    subprocess.run([adb, "-s", args.destination_serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                    subprocess.run([adb, "-s", args.destination_serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
                    if destination_output_created and output_file:
                        subprocess.run([adb, "-s", args.destination_serial, "shell", "rm", "-f", f"/sdcard/Download/{output_file}"], capture_output=True, timeout=10)
                    elif output_prefix and destination_downloads_baseline_ready:
                        listing = subprocess.run(
                            [adb, "-s", args.destination_serial, "shell", "ls", "-1", "/sdcard/Download"],
                            capture_output=True,
                            text=True,
                            timeout=10,
                        )
                        for name in listing.stdout.splitlines():
                            if name.startswith(output_prefix) and name not in destination_downloads_before:
                                subprocess.run(
                                    [adb, "-s", args.destination_serial, "shell", "rm", "-f", f"/sdcard/Download/{name}"],
                                    capture_output=True,
                                    timeout=10,
                                )
                if post_restart_output_created and post_restart_output_file and post_restart_output_serial:
                    subprocess.run(
                        [adb, "-s", post_restart_output_serial, "shell", "rm", "-f", f"/sdcard/Download/{post_restart_output_file}"],
                        capture_output=True,
                        timeout=10,
                    )
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
