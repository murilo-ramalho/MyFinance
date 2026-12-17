#!/usr/bin/env python3
"""Inspect profile and app-navigation semantics with Android TalkBack enabled."""

from __future__ import annotations

import argparse
import re
import secrets
import string
import time

from avd_ui_smoke import DEFAULT_APK, PACKAGE, SmokeFailure, UiSmoke, locate_adb


TALKBACK_PACKAGE = "com.google.android.marvin.talkback"
TALKBACK_SERVICE = f"{TALKBACK_PACKAGE}/com.google.android.marvin.talkback.TalkBackService"
FIELD_LABELS = (
    "Seu nome",
    "Senha local (mínimo 12 caracteres)",
    "Confirmar senha",
)
BUTTON_LABELS = (
    "Criar perfil protegido",
    "Restaurar backup cifrado existente",
)
NAVIGATION_TABS = (
    "Início",
    "Movimentações",
    "Visões",
    "Organizar",
    "Perfil",
)
NOTIFICATION_PROMPT_TEXT = (
    "Allow Android Accessibility Suite to send you notifications?",
    "Don't allow",
    "Don’t allow",
)


def settings_snapshot(smoke: UiSmoke) -> dict[str, str]:
    values: dict[str, str] = {}
    for line in smoke.shell("settings", "list", "secure").splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            values[key] = value
    return values


def set_talkback_enabled(
    smoke: UiSmoke,
    original_settings: dict[str, str],
    enabled: bool,
    timeout: int,
) -> None:
    original_services = [
        service for service in original_settings.get("enabled_accessibility_services", "").split(":")
        if service
    ]
    services = [
        service for service in original_services
        if not service.startswith(TALKBACK_PACKAGE + "/")
    ]
    if enabled:
        services.append(TALKBACK_SERVICE)
    if services:
        smoke.shell("settings", "put", "secure", "enabled_accessibility_services", ":".join(services))
    else:
        smoke.shell("settings", "delete", "secure", "enabled_accessibility_services")

    for key in ("touch_exploration_enabled", "accessibility_enabled"):
        value = "1" if enabled else original_settings.get(key)
        if value is None:
            smoke.shell("settings", "delete", "secure", key)
        else:
            smoke.shell("settings", "put", "secure", key, value)

    if not enabled:
        smoke.shell("am", "force-stop", TALKBACK_PACKAGE)

    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        is_active = TALKBACK_SERVICE in smoke.shell("dumpsys", "accessibility")
        if is_active == enabled:
            return
        time.sleep(0.5)
    raise SmokeFailure("TalkBack did not reach the requested temporary service state.")


def notification_permission_snapshot(smoke: UiSmoke) -> dict[str, object] | None:
    package_dump = smoke.shell("dumpsys", "package", TALKBACK_PACKAGE)
    match = re.search(
        r"android\.permission\.POST_NOTIFICATIONS: granted=(true|false), flags=\[(.*?)\]",
        package_dump,
    )
    if match is None:
        return None
    flags = {
        flag.strip().lower().replace("_", "-")
        for flag in re.split(r"[|,\s]+", match.group(2))
        if flag.strip()
    }
    return {
        "granted": match.group(1) == "true",
        "flags": flags,
    }


def restore_notification_permission(smoke: UiSmoke, snapshot: dict[str, object] | None) -> None:
    if snapshot is None:
        return
    package = TALKBACK_PACKAGE
    permission = "android.permission.POST_NOTIFICATIONS"
    if snapshot["granted"]:
        smoke.shell("pm", "grant", "--user", "0", package, permission)
    else:
        smoke.shell("pm", "revoke", "--user", "0", package, permission)

    restored = notification_permission_snapshot(smoke)
    if restored is None:
        raise SmokeFailure("Could not read TalkBack's notification permission after restoring it.")
    original_flags = snapshot["flags"]
    assert isinstance(original_flags, set)
    current_flags = restored["flags"]
    assert isinstance(current_flags, set)
    supported_flags = {"review-required", "revoked-compat", "revoke-when-requested", "user-fixed", "user-set"}
    clear_flags = sorted((current_flags - original_flags) & supported_flags)
    set_flags = sorted((original_flags - current_flags) & supported_flags)
    if clear_flags:
        smoke.shell("cmd", "package", "clear-permission-flags", "--user", "0", package, permission, *clear_flags)
    if set_flags:
        smoke.shell("cmd", "package", "set-permission-flags", "--user", "0", package, permission, *set_flags)

    restored = notification_permission_snapshot(smoke)
    if restored != snapshot:
        raise SmokeFailure("TalkBack's notification permission state did not return to its original value.")


def prepare_talkback_notifications(smoke: UiSmoke, snapshot: dict[str, object] | None) -> None:
    if snapshot is None or snapshot["granted"]:
        return
    smoke.shell(
        "pm", "grant", "--user", "0", TALKBACK_PACKAGE,
        "android.permission.POST_NOTIFICATIONS",
    )
    granted = notification_permission_snapshot(smoke)
    if granted is None or not granted["granted"]:
        raise SmokeFailure("Could not temporarily enable TalkBack notifications to avoid the system prompt.")


def dismiss_optional_notification_prompt(smoke: UiSmoke) -> bool:
    nodes, _ = smoke.nodes()
    labels = [smoke.value(node) for node in nodes if smoke.value(node)]
    if not any(text in labels for text in NOTIFICATION_PROMPT_TEXT):
        return False
    for label in ("Don’t allow", "Don't allow"):
        if label in labels:
            button = next(
                (
                    node for node in nodes
                    if smoke.value(node) == label and node.attrib.get("clickable") == "true"
                ),
                None,
            )
            if button is None:
                raise SmokeFailure("TalkBack notification prompt has no accessible 'Don't allow' button.")
            smoke.tap(button)
            time.sleep(0.5)
            return True
    smoke.shell("input", "keyevent", "KEYCODE_BACK")
    time.sleep(0.5)
    return True


def wait_for_profile_gate(smoke: UiSmoke, timeout: int) -> list:
    deadline = time.monotonic() + timeout
    last_labels: list[str] = []
    while time.monotonic() < deadline:
        nodes, _ = smoke.nodes()
        last_labels = [smoke.value(node) for node in nodes if smoke.value(node)]
        if "Criar perfil local" in last_labels:
            return nodes
        if dismiss_optional_notification_prompt(smoke):
            continue
        time.sleep(0.5)
    visible = " | ".join(last_labels[:30])
    raise SmokeFailure("Profile gate did not appear with TalkBack active; visible labels: " + visible)


def selected_navigation_tab(smoke: UiSmoke) -> str | None:
    nodes, parents = smoke.nodes()
    selected = []
    for label in NAVIGATION_TABS:
        candidates = [
            node for node in nodes
            if node.attrib.get("content-desc") == label or node.attrib.get("text") == label
        ]
        is_selected = False
        for candidate in candidates:
            control = candidate
            chain = [candidate]
            while control.attrib.get("clickable") != "true" and control in parents:
                control = parents[control]
                chain.append(control)
            if any(node.attrib.get("selected") == "true" for node in chain):
                is_selected = True
                break
        if is_selected:
            selected.append(label)
    if len(selected) > 1:
        raise SmokeFailure("More than one navigation tab is exposed as selected: " + ", ".join(selected))
    return selected[0] if selected else None


def navigation_state_diagnostics(smoke: UiSmoke) -> str:
    nodes, parents = smoke.nodes()
    details = []
    for label in NAVIGATION_TABS:
        for candidate in nodes:
            if not (
                candidate.attrib.get("text") == label
                or candidate.attrib.get("content-desc") == label
                or smoke.value(candidate) == label
            ):
                continue
            chain = [candidate]
            current = candidate
            while current.attrib.get("clickable") != "true" and current in parents:
                current = parents[current]
                chain.append(current)
            details.append(
                f"{label}: " + " > ".join(
                    f"{node.attrib.get('class', '?')}[text={node.attrib.get('text', '')!r},"
                    f"desc={node.attrib.get('content-desc', '')!r},click={node.attrib.get('clickable', 'false')},"
                    f"selected={node.attrib.get('selected', 'false')},checked={node.attrib.get('checked', 'false')},"
                    f"checkable={node.attrib.get('checkable', 'false')}]"
                    for node in chain
                )
            )
    return " || ".join(details) or "no tab nodes"


def assert_navigation_tabs(smoke: UiSmoke, expected_selected: str) -> None:
    nodes, parents = smoke.nodes()
    missing = []
    diagnostics: dict[str, list[str]] = {}
    for label in NAVIGATION_TABS:
        candidates = [
            node for node in nodes
            if smoke.value(node) == label
            or node.attrib.get("text") == label
            or node.attrib.get("content-desc") == label
        ]
        actionable = False
        descriptions: list[str] = []
        for candidate in candidates:
            control = candidate
            chain = [candidate]
            while control.attrib.get("clickable") != "true" and control in parents:
                control = parents[control]
                chain.append(control)
            descriptions.append(
                " > ".join(
                    f"{node.attrib.get('class', '?')}[text={node.attrib.get('text', '')!r},"
                    f"desc={node.attrib.get('content-desc', '')!r},click={node.attrib.get('clickable', 'false')},"
                    f"selected={node.attrib.get('selected', 'false')}]"
                    for node in chain
                )
            )
            if control.attrib.get("clickable") == "true":
                actionable = True
                break
        if not candidates or (label != expected_selected and not actionable):
            missing.append(label)
            diagnostics[label] = descriptions
    if missing:
        detail = " | ".join(
            f"{label}: {' || '.join(diagnostics[label][:3]) or 'no matching accessibility node'}"
            for label in missing
        )
        raise SmokeFailure(
            "TalkBack tree is missing actionable navigation tabs: " + ", ".join(missing) + "; " + detail
        )

    selected = selected_navigation_tab(smoke)
    if selected != expected_selected:
        raise SmokeFailure(
            f"Expected navigation tab '{expected_selected}' to be selected; found {selected or 'none'}; "
            f"nodes: {navigation_state_diagnostics(smoke)}"
        )


def wait_for_navigation_tabs(smoke: UiSmoke, expected_selected: str, timeout: int) -> None:
    deadline = time.monotonic() + timeout
    last_error = ""
    last_labels: list[str] = []
    while time.monotonic() < deadline:
        if dismiss_optional_notification_prompt(smoke):
            continue
        nodes, _ = smoke.nodes()
        last_labels = [smoke.value(node) for node in nodes if smoke.value(node)]
        try:
            assert_navigation_tabs(smoke, expected_selected)
            return
        except SmokeFailure as error:
            last_error = str(error)
            time.sleep(0.5)
    visible = " | ".join(last_labels[:40])
    raise SmokeFailure(
        f"Navigation to '{expected_selected}' did not expose stable TalkBack tabs: {last_error}; "
        f"visible labels: {visible}"
    )


def tap_navigation_tab(smoke: UiSmoke, label: str, timeout: int) -> None:
    """Tap the TalkBack tab action directly, without scrolling the page underneath it."""
    deadline = time.monotonic() + timeout
    last_nodes: list[ET.Element] = []
    while time.monotonic() < deadline:
        nodes, parents = smoke.nodes()
        last_nodes = nodes
        for candidate in nodes:
            if not (
                candidate.attrib.get("text") == label
                or candidate.attrib.get("content-desc") == label
                or smoke.value(candidate) == label
            ):
                continue
            control = candidate
            while control.attrib.get("clickable") != "true" and control in parents:
                control = parents[control]
            if control.attrib.get("clickable") == "true":
                smoke.tap(control)
                return
        if dismiss_optional_notification_prompt(smoke):
            continue
        time.sleep(0.5)

    diagnostics = []
    for candidate in last_nodes:
        if candidate.attrib.get("text") == label or candidate.attrib.get("content-desc") == label:
            control = candidate
            chain = [candidate]
            while control.attrib.get("clickable") != "true" and control in parents:
                control = parents[control]
                chain.append(control)
            diagnostics.append(
                " > ".join(
                    f"{node.attrib.get('class', '?')}[text={node.attrib.get('text', '')!r},"
                    f"desc={node.attrib.get('content-desc', '')!r},click={node.attrib.get('clickable', 'false')},"
                    f"selected={node.attrib.get('selected', 'false')},bounds={node.attrib.get('bounds', '?')}]"
                    for node in chain
                )
            )
    raise SmokeFailure(
        f"Could not find a clickable TalkBack action for tab '{label}'; "
        f"matching nodes: {' || '.join(diagnostics[:3]) or 'none'}"
    )


def wait_for_accessible_field(smoke: UiSmoke, label: str, timeout: int) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if dismiss_optional_notification_prompt(smoke):
            continue
        try:
            smoke.field(label)
            return
        except SmokeFailure:
            time.sleep(0.5)
    raise SmokeFailure(f"Accessible field '{label}' did not appear after dismissing optional TalkBack prompts.")


def wait_for_annual_summary(smoke: UiSmoke, timeout: int) -> None:
    deadline = time.monotonic() + timeout
    last_labels: list[str] = []
    while time.monotonic() < deadline:
        nodes, _ = smoke.nodes()
        if dismiss_optional_notification_prompt(smoke):
            continue
        descriptions = [smoke.value(node) for node in nodes]
        if any(
            description.startswith("Receita projetada no ano.")
            and "Recebida + compromissos + previsões" in description
            and "R$ 0,00" in description
            for description in descriptions
        ):
            return
        last_labels = [smoke.value(node) for node in nodes if smoke.value(node)]
        smoke.shell(
            "input", "swipe", str(smoke.width // 2), str(int(smoke.height * 0.76)),
            str(smoke.width // 2), str(int(smoke.height * 0.34)), "350",
        )
        time.sleep(0.5)
    visible = " | ".join(last_labels[:30])
    raise SmokeFailure("The annual summary was not exposed to TalkBack; visible labels: " + visible)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for an Android emulator")
    parser.add_argument("--timeout", type=int, default=60)
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This test accepts emulator serials only.")
    if not DEFAULT_APK.is_file():
        parser.error("Build the Kotlin debug APK before running this smoke.")

    smoke = UiSmoke(locate_adb(), args.serial, args.timeout)
    smoke.step = "emulator verification"
    if smoke.shell("getprop", "ro.kernel.qemu") != "1":
        raise SmokeFailure("The selected device is not an Android emulator.")
    if TALKBACK_PACKAGE not in smoke.shell("pm", "list", "packages"):
        raise SmokeFailure("Google TalkBack is not installed on the selected emulator.")

    original_settings = settings_snapshot(smoke)
    original_notification_permission = notification_permission_snapshot(smoke)
    original_services = original_settings.get("enabled_accessibility_services", "")
    services = [service for service in original_services.split(":") if service]
    previous_talkback = any(
        service.startswith(TALKBACK_PACKAGE + "/") and service.endswith("TalkBackService")
        for service in services
    )
    try:
        smoke.step = "isolated package setup"
        smoke.command("install", "-r", str(DEFAULT_APK))
        smoke.shell("am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)

        smoke.step = "avoid Android notification prompt memory failure"
        prepare_talkback_notifications(smoke, original_notification_permission)

        smoke.step = "enable TalkBack temporarily"
        if not previous_talkback:
            services.append(TALKBACK_SERVICE)
            smoke.shell("settings", "put", "secure", "enabled_accessibility_services", ":".join(services))
            smoke.shell("settings", "put", "secure", "touch_exploration_enabled", "1")
            smoke.shell("settings", "put", "secure", "accessibility_enabled", "1")
        deadline = time.monotonic() + args.timeout
        while time.monotonic() < deadline:
            if TALKBACK_SERVICE in smoke.shell("dumpsys", "accessibility"):
                break
            time.sleep(0.5)
        else:
            raise SmokeFailure("TalkBack did not become active.")

        smoke.step = "profile gate semantics"
        smoke.command(
            "shell", "am", "start", "-S", "-n",
            f"{PACKAGE}/br.com.myfinance.kotlin.MainActivity",
        )
        nodes = wait_for_profile_gate(smoke, args.timeout)
        descriptions = {node.attrib.get("content-desc", "") for node in nodes}
        missing_fields = [label for label in FIELD_LABELS if label not in descriptions]
        if missing_fields:
            raise SmokeFailure("TalkBack tree is missing labeled fields: " + ", ".join(missing_fields))

        edit_fields = [node for node in nodes if node.attrib.get("class") == "android.widget.EditText"]
        if len(edit_fields) != len(FIELD_LABELS):
            raise SmokeFailure(f"Expected {len(FIELD_LABELS)} accessible edit fields, found {len(edit_fields)}.")
        if not all(node.attrib.get("focusable") == "true" for node in edit_fields):
            raise SmokeFailure("A profile field is not focusable by accessibility navigation.")

        missing_buttons = []
        for label in BUTTON_LABELS:
            matches = [
                node for node in nodes
                if node.attrib.get("class") == "android.widget.Button"
                and node.attrib.get("clickable") == "true"
                and (node.attrib.get("content-desc") == label or node.attrib.get("text") == label)
            ]
            if not matches:
                missing_buttons.append(label)
        if missing_buttons:
            raise SmokeFailure("TalkBack tree is missing named actionable buttons: " + ", ".join(missing_buttons))

        smoke.step = "create synthetic profile for navigation semantics"
        password_alphabet = string.ascii_lowercase + string.digits
        local_password = "".join(secrets.choice(password_alphabet) for _ in range(28))
        set_talkback_enabled(smoke, original_settings, False, args.timeout)
        wait_for_accessible_field(smoke, "Seu nome", args.timeout)
        smoke.type_field("Seu nome", "TalkBackAccessibilitySmoke")
        smoke.hide_keyboard()
        wait_for_accessible_field(smoke, "Senha local (mínimo 12 caracteres)", args.timeout)
        # This smoke checks navigation semantics; password keyboard behavior has separate coverage.
        smoke.type_field("Senha local (mínimo 12 caracteres)", local_password)
        smoke.hide_keyboard()
        wait_for_accessible_field(smoke, "Confirmar senha", args.timeout)
        smoke.type_field("Confirmar senha", local_password)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")

        smoke.step = "home summary and navigation semantics"
        smoke.wait_for("Resumo do caixa", timeout=args.timeout)
        set_talkback_enabled(smoke, original_settings, True, args.timeout)
        wait_for_annual_summary(smoke, args.timeout)
        wait_for_navigation_tabs(smoke, "Início", args.timeout)

        for label in NAVIGATION_TABS[1:] + ("Início",):
            smoke.step = f"navigate accessibly to {label}"
            tap_navigation_tab(smoke, label, args.timeout)
            wait_for_navigation_tabs(smoke, label, args.timeout)

        print("AVD_UI_TALKBACK_SEMANTICS_PASSED")
        print(
            f"TalkBack exposes {len(edit_fields)} labeled, focusable edit fields, "
            f"{len(BUTTON_LABELS)} named actions, the annual summary, and {len(NAVIGATION_TABS)} "
            "named, actionable tabs with selected state across all destinations."
        )
        return 0
    finally:
        smoke.shell("am", "force-stop", PACKAGE)
        current_settings = settings_snapshot(smoke)
        changed = [
            key for key in set(original_settings) | set(current_settings)
            if original_settings.get(key) != current_settings.get(key)
        ]
        for key in changed:
            if key in original_settings:
                smoke.shell("settings", "put", "secure", key, original_settings[key])
            else:
                smoke.shell("settings", "delete", "secure", key)
        if not previous_talkback:
            smoke.shell("am", "force-stop", TALKBACK_PACKAGE)
        # Remove the synthetic vault before any cleanup check can raise.
        smoke.shell("pm", "clear", PACKAGE)
        restore_notification_permission(smoke, original_notification_permission)
        restored = settings_snapshot(smoke)
        unresolved = [key for key in changed if original_settings.get(key) != restored.get(key)]
        if unresolved:
            raise SmokeFailure("Could not restore accessibility settings: " + ", ".join(unresolved))
        # The Expo package is never touched.


if __name__ == "__main__":
    raise SystemExit(main())
