#!/usr/bin/env python3
"""Verify biometric unlock, enrollment invalidation and password recovery on an empty AVD."""

from __future__ import annotations

import argparse
import re
import secrets
import string
import sys
import time
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))

from avd_ui_smoke import (  # noqa: E402
    ACTIVITY,
    DEFAULT_APK,
    PACKAGE,
    SmokeFailure,
    UiSmoke,
    locate_adb,
)


SETTINGS_PACKAGE = "com.android.settings"
BIOMETRIC_FAILURES = {
    "Não foi possível ativar o desbloqueio biométrico.",
    "A biometria não foi ativada. O perfil continua protegido pela senha local.",
}


def random_secret(length: int) -> str:
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def fingerprint_count(smoke: UiSmoke) -> int:
    state = smoke.shell("dumpsys", "fingerprint")
    count = re.search(r'"count"\s*:\s*(\d+)', state)
    if count is None:
        count = re.search(r"count=(\d+)", state)
    if count is None:
        raise SmokeFailure("Could not read the AVD fingerprint enrollment count.")
    return int(count.group(1))


def tap_enrollment_control(smoke: UiSmoke) -> None:
    # Android 37 puts MORE and I agree at this point on the 1080x2400 AVD.
    x = round(smoke.width * 910 / 1080)
    y = round(smoke.height * 2258 / 2400)
    smoke.shell("input", "tap", str(x), str(y))


def visible_labels(smoke: UiSmoke) -> set[str]:
    nodes, _ = smoke.nodes()
    return {smoke.value(node).replace("\u00a0", " ") for node in nodes if smoke.value(node)}


def confirm_android_pin(smoke: UiSmoke, pin: str) -> None:
    smoke.wait_for("Enter your device PIN", timeout=30)
    smoke.shell("input", "text", pin)
    smoke.shell("input", "keyevent", "KEYCODE_ENTER")
    time.sleep(2)


def tap_settings_label(smoke: UiSmoke, label: str) -> None:
    try:
        smoke.tap_text(label)
    except SmokeFailure:
        node, _ = smoke.find(label)
        smoke.tap(node)


def enroll_second_virtual_fingerprint(smoke: UiSmoke, pin: str) -> None:
    smoke.step = "opening Android security settings after biometric activation"
    smoke.command("shell", "am", "start", "-a", "android.settings.SECURITY_SETTINGS")
    smoke.wait_for("Device unlock", timeout=45)
    smoke.tap_text("Device unlock")
    actions = ("Add more", "ADD ANOTHER", "Add another fingerprint", "Add more fingerprints", "Add")
    labels = visible_labels(smoke)
    if not any(action in labels for action in actions):
        if "Fingerprint" not in labels:
            raise SmokeFailure("Android Settings did not expose fingerprint management.")
        smoke.tap_text("Fingerprint")
        confirm_android_pin(smoke, pin)
        labels = visible_labels(smoke)
    action = next((candidate for candidate in actions if candidate in labels), None)
    if action is None:
        smoke.wait_for("Add more", timeout=30)
        action = "Add more"
    tap_settings_label(smoke, action)
    labels = visible_labels(smoke)
    if "Enter your device PIN" in labels:
        confirm_android_pin(smoke, pin)

    # Android displays its disclosure pages before opening the virtual sensor.
    tap_enrollment_control(smoke)  # MORE
    time.sleep(1)
    tap_enrollment_control(smoke)  # I agree
    time.sleep(2)
    scan_deadline = time.monotonic() + 30
    while time.monotonic() < scan_deadline:
        labels = visible_labels(smoke)
        if any("sensor" in label.lower() or "put your finger" in label.lower() for label in labels):
            break
        time.sleep(0.5)
    else:
        raise SmokeFailure("Android Settings did not open the fingerprint sensor screen.")

    smoke.step = "enrolling the second virtual fingerprint"
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline and fingerprint_count(smoke) != 2:
        smoke.command("emu", "finger", "touch", "2")
        time.sleep(0.8)
    if fingerprint_count(smoke) != 2:
        raise SmokeFailure("The AVD did not retain the second virtual fingerprint enrollment.")


def run_journey(smoke: UiSmoke, apk: Path, pin: str, cancellation_only: bool = False) -> str:
    if smoke.shell("getprop", "ro.kernel.qemu") != "1":
        raise SmokeFailure("The selected target is not an Android emulator.")
    if smoke.shell("locksettings", "get-disabled") != "true":
        raise SmokeFailure("Use an AVD with no screen lock; the runner will not replace an existing credential.")
    if fingerprint_count(smoke) != 0:
        raise SmokeFailure("Use an AVD with no enrolled fingerprints; the runner will not remove existing enrollment.")

    smoke.step = "installing isolated Kotlin package"
    smoke.command("install", "-r", str(apk))
    smoke.shell("pm", "clear", PACKAGE)

    password = random_secret(28)

    smoke.step = "setting a temporary AVD PIN"
    smoke.shell("locksettings", "set-pin", pin)
    smoke.step = "opening Android fingerprint enrollment"
    smoke.command("shell", "am", "force-stop", SETTINGS_PACKAGE)
    smoke.command("shell", "am", "start", "-a", "android.settings.BIOMETRIC_ENROLL")
    time.sleep(2)
    smoke.shell("input", "text", pin)
    smoke.shell("input", "keyevent", "KEYCODE_ENTER")
    time.sleep(2)
    tap_enrollment_control(smoke)  # MORE
    time.sleep(1)
    tap_enrollment_control(smoke)  # I agree
    time.sleep(2)

    smoke.step = "enrolling one virtual fingerprint"
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        smoke.command("emu", "finger", "touch", "1")
        time.sleep(0.8)
        if fingerprint_count(smoke) == 1:
            break
    else:
        raise SmokeFailure("The AVD did not report the virtual fingerprint enrollment.")

    if fingerprint_count(smoke) != 1:
        raise SmokeFailure("The AVD did not retain the virtual fingerprint enrollment.")

    smoke.step = "creating a synthetic protected profile"
    smoke.command("shell", "am", "start", "-n", ACTIVITY)
    smoke.wait_for("Criar perfil local")
    smoke.type_field("Seu nome", "BiometricRecoveryProof")
    smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
    smoke.type_field("Confirmar senha", password, password=True)
    smoke.hide_keyboard()
    smoke.tap_text("Criar perfil protegido")
    smoke.wait_for("Início", timeout=120)

    smoke.step = "creating a synthetic record to identify the same vault"
    smoke.tap_text("Mov.")
    smoke.tap_text("Nova movimentação", contains=True)
    smoke.wait_for("Nova movimentação")
    smoke.tap_text("Entrada")
    smoke.type_field("Descrição", "biometric-recovery-proof-record")
    smoke.type_field("Valor em reais", "12,34")
    smoke.hide_keyboard()
    smoke.tap_text("Salvar movimentação")
    smoke.wait_for("biometric-recovery-proof-record")

    smoke.step = "requesting biometric enrollment in the app"
    smoke.tap_text("Perfil")
    smoke.wait_for("Ativar desbloqueio biométrico")
    smoke.tap_text("Ativar desbloqueio biométrico")
    outcome = ""
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        current = visible_labels(smoke)
        if current & BIOMETRIC_FAILURES:
            outcome = "activation-refused"
            break
        if "Reconfigurar desbloqueio biométrico" in current:
            outcome = "activation-succeeded"
            break
        smoke.command("emu", "finger", "touch", "1")
        time.sleep(0.8)
    if not outcome:
        raise SmokeFailure("Biometric activation did not reach a success or fail-closed state.")

    smoke.step = "restarting the synthetic protected profile"
    smoke.command("shell", "am", "force-stop", PACKAGE)
    smoke.command("shell", "am", "start", "-n", ACTIVITY)
    smoke.wait_for("Desbloquear cofre", timeout=90)

    if outcome == "activation-refused":
        if "Desbloquear com biometria" in visible_labels(smoke):
            raise SmokeFailure("A refused enrollment left biometric unlock enabled.")
    else:
        smoke.step = "reopening the same vault with the virtual fingerprint"
        smoke.wait_for("Desbloquear com biometria")
        smoke.tap_text("Desbloquear com biometria")
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline and "Início" not in visible_labels(smoke):
            smoke.command("emu", "finger", "touch", "1")
            time.sleep(0.8)
        smoke.wait_for("Início", timeout=30)

        if cancellation_only:
            smoke.command("shell", "am", "force-stop", PACKAGE)
            smoke.command("shell", "am", "start", "-n", ACTIVITY)
            smoke.wait_for("Desbloquear cofre", timeout=90)
            smoke.step = "cancelling the biometric unlock prompt"
            smoke.tap_text("Desbloquear com biometria")
            time.sleep(2)
            smoke.shell("input", "keyevent", "KEYCODE_BACK")
            smoke.wait_for("A biometria não foi concluída. Use a senha local para continuar.", timeout=30)
            outcome = "activation-succeeded-cancellation-recovered"
        else:
            enroll_second_virtual_fingerprint(smoke, pin)
            smoke.command("shell", "am", "force-stop", PACKAGE)
            smoke.command("shell", "am", "start", "-n", ACTIVITY)
            smoke.wait_for("Desbloquear cofre", timeout=90)
            smoke.step = "checking biometric invalidation after adding a fingerprint"
            smoke.tap_text("Desbloquear com biometria")
            smoke.wait_for(
                "A biometria está bloqueada, indisponível ou foi alterada. Use a senha local.",
                timeout=30,
            )
            outcome = "activation-succeeded-invalidation-enforced"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.wait_for("Desbloquear cofre", timeout=90)

    smoke.step = "reopening the same vault with its local password"
    smoke.type_field("Senha local", password, password=True)
    smoke.hide_keyboard()
    smoke.tap_text("Desbloquear com senha")
    smoke.wait_for("Início", timeout=120)
    smoke.tap_text("Mov.")
    smoke.wait_for("biometric-recovery-proof-record")
    return outcome


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for an empty Android emulator")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK)
    parser.add_argument("--adb", type=Path, help="Path to adb; defaults to the configured Android SDK")
    parser.add_argument("--cancellation-only", action="store_true", help="Test biometric prompt cancellation and local-password recovery")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This test accepts emulator serials only.")
    if not args.apk.is_file():
        parser.error("Build the debug APK first or pass --apk.")
    if args.adb is not None and not args.adb.is_file():
        parser.error("The supplied adb executable does not exist.")

    smoke = UiSmoke(str(args.adb) if args.adb else locate_adb(), args.serial, 60)
    outcome = ""
    safe_to_clean = False
    exit_code = 1
    pin = "".join(secrets.choice(string.digits) for _ in range(8))
    try:
        # Preflight before changing the AVD. The journey checks these conditions
        # again and refuses to replace an existing lock or fingerprint.
        if smoke.shell("getprop", "ro.kernel.qemu") != "1":
            raise SmokeFailure("The selected target is not an Android emulator.")
        if smoke.shell("locksettings", "get-disabled") != "true":
            raise SmokeFailure("Use an AVD with no screen lock; existing credentials are left untouched.")
        if fingerprint_count(smoke) != 0:
            raise SmokeFailure("Use an AVD with no enrolled fingerprints; existing enrollment is left untouched.")

        safe_to_clean = True
        outcome = run_journey(smoke, args.apk, pin, args.cancellation_only)
        print(f"AVD_BIOMETRIC_LOCAL_RECOVERY_PASSED {outcome}", flush=True)
        exit_code = 0
    except SmokeFailure as error:
        print(f"AVD_BIOMETRIC_LOCAL_RECOVERY_FAILED: {error}", file=sys.stderr, flush=True)
    finally:
        if safe_to_clean:
            try:
                smoke.command("shell", "am", "force-stop", PACKAGE)
                smoke.shell("pm", "clear", PACKAGE)
            except SmokeFailure:
                pass
            for finger in ("1", "2", "3"):
                try:
                    smoke.command("emu", "finger", "remove", finger)
                except SmokeFailure:
                    pass
            try:
                smoke.shell("locksettings", "clear", "--old", pin)
            except SmokeFailure:
                pass
            # Check that all temporary AVD security state has been removed.
            try:
                lock_is_disabled = smoke.shell("locksettings", "get-disabled") == "true"
                no_fingerprints = fingerprint_count(smoke) == 0
            except SmokeFailure:
                lock_is_disabled = no_fingerprints = False
            if not lock_is_disabled:
                print("AVD_BIOMETRIC_LOCAL_RECOVERY_CLEANUP_FAILED: screen lock remains enabled", file=sys.stderr)
                exit_code = 2
            if not no_fingerprints:
                print("AVD_BIOMETRIC_LOCAL_RECOVERY_CLEANUP_FAILED: fingerprint remains enrolled", file=sys.stderr)
                exit_code = 2

    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
