#!/usr/bin/env python3
"""Reject an authenticated-backup mutation through the Android UI on an isolated AVD."""

from __future__ import annotations

import argparse
import json
import secrets
import subprocess
import sys
import tempfile
from pathlib import Path

from avd_ui_backup_smoke import make_synthetic_backup, open_backup_picker, random_secret
from avd_ui_smoke import ACTIVITY, DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


def tamper_ciphertext(serialized: bytes) -> bytes:
    try:
        envelope = json.loads(serialized)
        ciphertext = envelope["ciphertext"]
        if not isinstance(ciphertext, str) or not ciphertext:
            raise ValueError
        replacement = "0" if ciphertext[0] != "0" else "1"
        envelope["ciphertext"] = replacement + ciphertext[1:]
        return json.dumps(envelope, separators=(",", ":")).encode("utf-8")
    except (UnicodeDecodeError, json.JSONDecodeError, KeyError, TypeError, ValueError) as error:
        raise SmokeFailure("Could not create the authenticated tamper fixture.") from error


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for a disposable Android emulator")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK)
    parser.add_argument("--adb", type=Path, help="Path to adb; defaults to the configured Android SDK")
    parser.add_argument("--timeout", type=int, default=120)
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
        today = smoke.shell("date", "+%F")
        recovery_password = random_secret()
        device_file = f"myfinance-tamper-smoke-{random_secret(12)}.cofrebackup.json"
        existing_downloads = set(smoke.shell("ls", "-1", "/sdcard/Download").splitlines())
        if device_file in existing_downloads:
            raise SmokeFailure("The generated synthetic filename already exists; refusing to overwrite it.")

        envelope = make_synthetic_backup(recovery_password, today[:7], today)
        tampered = tamper_ciphertext(envelope)
        del envelope
        with tempfile.NamedTemporaryFile(
            prefix="myfinance-tamper-smoke-", suffix=".cofrebackup.json", delete=False
        ) as temporary:
            temporary.write(tampered)
            temporary_backup = Path(temporary.name)
        del tampered
        smoke.command("push", str(temporary_backup), f"/sdcard/Download/{device_file}", timeout=60)
        temporary_backup.unlink(missing_ok=True)
        temporary_backup = None

        smoke.step = "opening the empty local-profile screen"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Criar perfil local")
        open_backup_picker(smoke, device_file)
        smoke.wait_for("Arquivo selecionado. Informe a senha de recuperação para conferir o conteúdo.", contains=True)

        smoke.step = "rejecting a modified ciphertext with the correct recovery password"
        smoke.type_field("Senha de recuperação do backup", recovery_password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Validar backup e mostrar prévia")
        smoke.wait_for("Senha incorreta ou arquivo adulterado.", timeout=180)
        nodes, _ = smoke.nodes()
        labels = [smoke.value(node) for node in nodes]
        forbidden = ("Prévia validada", "Criar perfil com este backup", "Desbloquear cofre", "Início")
        if any(any(marker in label for marker in forbidden) for label in labels):
            raise SmokeFailure("A tampered envelope exposed a preview or created a local profile.")
        if not any(label == "Restaurar backup cifrado" for label in labels):
            raise SmokeFailure("The restore form was not available after rejecting the envelope.")

        smoke.step = "cleaning only the synthetic profile and tamper fixture"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        smoke.shell("rm", "-f", f"/sdcard/Download/{device_file}")
        device_file = ""
        print("AVD_UI_BACKUP_TAMPER_SMOKE_PASSED")
        return 0
    except SmokeFailure as error:
        print(f"AVD_UI_BACKUP_TAMPER_SMOKE_FAILED: {error}", file=sys.stderr)
        return 1
    finally:
        if temporary_backup is not None:
            temporary_backup.unlink(missing_ok=True)
        if safe_to_clear and adb:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
                if device_file:
                    subprocess.run(
                        [adb, "-s", args.serial, "shell", "rm", "-f", f"/sdcard/Download/{device_file}"],
                        capture_output=True,
                        timeout=10,
                    )
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
