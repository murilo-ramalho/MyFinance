#!/usr/bin/env python3
"""Run a synthetic Kotlin app UI/persistence journey on an isolated Android emulator."""

from __future__ import annotations

import argparse
import datetime as dt
import os
import re
import secrets
import shutil
import string
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path


PACKAGE = "br.com.myfinance.kotlin.isolated"
ACTIVITY = f"{PACKAGE}/br.com.myfinance.kotlin.MainActivity"
ANDROID_KOTLIN = Path(__file__).resolve().parents[1]
DEFAULT_APK = ANDROID_KOTLIN / "app/build/outputs/apk/debug/app-debug.apk"
HIERARCHY = "/sdcard/myfinance-ui-smoke.xml"


class SmokeFailure(RuntimeError):
    pass


MONTH_NAMES_PT_BR = (
    "janeiro", "fevereiro", "março", "abril", "maio", "junho",
    "julho", "agosto", "setembro", "outubro", "novembro", "dezembro",
)


def month_at_offset(value: dt.date, offset: int) -> dt.date:
    absolute_month = value.year * 12 + value.month - 1 + offset
    year, zero_based_month = divmod(absolute_month, 12)
    return dt.date(year, zero_based_month + 1, 1)


def month_distance(start: dt.date, end: dt.date) -> int:
    return (end.year - start.year) * 12 + end.month - start.month


class UiSmoke:
    def __init__(self, adb: str, serial: str, timeout: int) -> None:
        self.adb = adb
        self.serial = serial
        self.timeout = timeout
        self.step = "initializing"
        dimensions = re.findall(r"(\d+)x(\d+)", self.shell("wm", "size"))
        if not dimensions:
            raise SmokeFailure("Could not determine the emulator screen size.")
        self.width, self.height = (int(value) for value in dimensions[-1])

    def command(self, *args: str, timeout: int = 30) -> str:
        try:
            result = subprocess.run(
                [self.adb, "-s", self.serial, *args],
                check=False,
                capture_output=True,
                text=True,
                timeout=timeout,
            )
        except subprocess.TimeoutExpired as exc:
            raise SmokeFailure(f"ADB timed out during {self.step}.") from exc
        if result.returncode != 0:
            raise SmokeFailure(f"ADB failed during {self.step}.")
        return result.stdout.strip()

    def shell(self, *args: str, timeout: int = 30) -> str:
        return self.command("shell", *args, timeout=timeout)

    def hierarchy(self) -> ET.Element:
        self.command("shell", "uiautomator", "dump", HIERARCHY, timeout=45)
        source = self.shell("cat", HIERARCHY)
        try:
            return ET.fromstring(source)
        except ET.ParseError as exc:
            raise SmokeFailure(f"Could not read the UI hierarchy during {self.step}.") from exc

    @staticmethod
    def value(node: ET.Element) -> str:
        return (node.attrib.get("text", "") or node.attrib.get("content-desc", "")).replace("\u00a0", " ")

    def nodes(self) -> tuple[list[ET.Element], dict[ET.Element, ET.Element]]:
        root = self.hierarchy()
        parents: dict[ET.Element, ET.Element] = {}
        all_nodes = list(root.iter())
        for parent in all_nodes:
            for child in parent:
                parents[child] = parent
        return all_nodes, parents

    def wait_for(self, needle: str, contains: bool = False, timeout: int | None = None) -> None:
        print(f"[{self.step}] waiting for expected UI text", flush=True)
        deadline = time.monotonic() + (timeout or self.timeout)
        last_labels: list[str] = []
        while time.monotonic() < deadline:
            nodes, _ = self.nodes()
            last_labels = [
                self.value(node)
                for node in nodes
                if self.value(node) and node.attrib.get("class") != "android.widget.EditText"
            ]
            if any(
                (needle in self.value(node)) if contains else (self.value(node) == needle)
                for node in nodes
            ):
                print(f"[{self.step}] UI text found", flush=True)
                return
            time.sleep(0.8)
        visible = " | ".join(last_labels[:40])
        nodes, _ = self.nodes()
        editable = [
            f"{node.attrib.get('bounds', '?')},focused={node.attrib.get('focused', 'false')}"
            for node in nodes
            if node.attrib.get("class") == "android.widget.EditText"
        ]
        raise SmokeFailure(
            f"Expected UI text was not found during {self.step}; visible labels: {visible}; "
            f"editable controls: {' | '.join(editable[:8])}."
        )

    def wait_for_scrolled(self, needle: str, contains: bool = False, timeout: int | None = None) -> None:
        print(f"[{self.step}] scrolling to expected UI text", flush=True)
        deadline = time.monotonic() + (timeout or self.timeout)
        last_labels: list[str] = []
        while time.monotonic() < deadline:
            nodes, _ = self.nodes()
            last_labels = [self.value(node) for node in nodes if self.value(node)]
            if any((needle in self.value(node)) if contains else (self.value(node) == needle) for node in nodes):
                print(f"[{self.step}] UI text found", flush=True)
                return
            self.scroll_form()
            time.sleep(0.5)
        visible = " | ".join(last_labels[:20])
        raise SmokeFailure(
            f"Expected UI text was not found while scrolling during {self.step}; visible labels: {visible}."
        )

    def find(self, needle: str, contains: bool = False) -> tuple[ET.Element, dict[ET.Element, ET.Element]]:
        nodes, parents = self.nodes()
        for node in nodes:
            value = self.value(node)
            if (needle in value) if contains else (value == needle):
                return node, parents
        raise SmokeFailure(f"Expected UI control was not found during {self.step}.")

    @staticmethod
    def center(node: ET.Element) -> tuple[int, int]:
        bounds = node.attrib.get("bounds", "")
        try:
            top_left, bottom_right = bounds.strip("[]").split("][")
            x1, y1 = (int(value) for value in top_left.split(","))
            x2, y2 = (int(value) for value in bottom_right.split(","))
            return (x1 + x2) // 2, (y1 + y2) // 2
        except (ValueError, IndexError) as exc:
            raise SmokeFailure(f"UI control has no usable bounds during {self.step}.") from exc

    @staticmethod
    def bounds(node: ET.Element) -> tuple[int, int, int, int]:
        bounds = node.attrib.get("bounds", "")
        try:
            top_left, bottom_right = bounds.strip("[]").split("][")
            x1, y1 = (int(value) for value in top_left.split(","))
            x2, y2 = (int(value) for value in bottom_right.split(","))
            return x1, y1, x2, y2
        except (ValueError, IndexError) as exc:
            raise SmokeFailure(f"UI control has no usable bounds during {self.step}.") from exc

    def control_viewport(self, control: ET.Element) -> tuple[int, int, int, int]:
        target_bounds = control.attrib.get("bounds")
        nodes, parents = self.nodes()
        current = next(
            (
                node for node in nodes
                if node.attrib.get("bounds") == target_bounds
                and node.attrib.get("clickable") == "true"
            ),
            control,
        )
        _, top, _, bottom = self.bounds(current)
        viewport_top, viewport_bottom = 0, self.height - max(64, self.height // 20)
        ancestor = parents.get(current)
        while ancestor is not None and ancestor.attrib.get("class") != "android.widget.ScrollView":
            ancestor = parents.get(ancestor)
        if ancestor is not None:
            _, viewport_top, _, viewport_bottom = self.bounds(ancestor)
        return top, bottom, viewport_top, viewport_bottom

    def tap(self, node: ET.Element) -> None:
        x, y = self.center(node)
        self.shell("input", "tap", str(x), str(y))

    def tap_list_item(self, needle: str) -> None:
        node, parents = self.find(needle)
        ancestor = parents.get(node)
        is_list_item = False
        while ancestor is not None:
            if ancestor.attrib.get("class") == "android.widget.ListView":
                is_list_item = True
                break
            ancestor = parents.get(ancestor)
        if not is_list_item:
            raise SmokeFailure(f"UI text '{needle}' is not an Android list item during {self.step}.")
        left, top, right, bottom = self.bounds(node)
        if right <= 0 or bottom <= 0 or left >= self.width or top >= self.height:
            raise SmokeFailure(f"Android list item '{needle}' is outside the screen during {self.step}.")
        self.tap(node)

    def tap_repeated(self, needle: str, count: int, interval: float = 0.25) -> None:
        if count <= 0:
            return
        node, _ = self.find(needle)
        x, y = self.center(node)
        for _ in range(count):
            self.shell("input", "tap", str(x), str(y))
            time.sleep(interval)

    def input_point(self, x: int, y: int) -> tuple[int, int]:
        return x, y

    def tap_text(self, needle: str, contains: bool = False) -> None:
        last_bounds = "not found"
        for attempt in range(20):
            try:
                node, parents = self.find(needle, contains)
            except SmokeFailure:
                node = None
                parents = {}
            if node is not None:
                target = node
                chain: list[str] = []
                while node.attrib.get("clickable") != "true" and node in parents:
                    chain.append(
                        f"{node.attrib.get('class', '?')}:{self.value(node)!r}"
                        f"@{node.attrib.get('bounds', '?')}"
                    )
                    node = parents[node]
                if node.attrib.get("clickable") != "true":
                    chain.append(
                        f"{node.attrib.get('class', '?')}:{self.value(node)!r}"
                        f"@{node.attrib.get('bounds', '?')}"
                    )
                    raise SmokeFailure(
                        f"UI text '{self.value(target)}' is not inside a clickable control during {self.step}; "
                        f"accessibility chain: {' > '.join(chain)}."
                    )
                last_bounds = str(self.bounds(node))
                top, bottom, viewport_top, viewport_bottom = self.control_viewport(node)
                if top >= viewport_top and bottom <= viewport_bottom:
                    if needle == "Criar perfil protegido":
                        print(f"[{self.step}] tapping profile button at {self.bounds(node)}", flush=True)
                    self.tap(node)
                    return
                if top < viewport_top:
                    self.scroll_form_down()
                else:
                    self.scroll_form()
            elif attempt < 10:
                self.scroll_form()
            else:
                self.scroll_form_down()
        nodes, _ = self.nodes()
        visible = " | ".join(self.value(node) for node in nodes if self.value(node))
        raise SmokeFailure(
            f"Expected UI control '{needle}' was not visible during {self.step}; "
            f"last bounds: {last_bounds}; visible labels: {visible[:600]}."
        )

    def next_sibling_after(self, label: str, predicate) -> ET.Element:
        nodes, parents = self.nodes()
        label_node = next(
            (node for node in nodes if node.attrib.get("class") != "android.widget.EditText" and self.value(node) == label),
            None,
        )
        if label_node is None:
            labels = [
                f"{node.attrib.get('class', '?')}:{self.value(node)}"
                for node in nodes
                if self.value(node) and node.attrib.get("class") != "android.widget.EditText"
            ]
            controls = [
                f"{node.attrib.get('class', '?')}@{node.attrib.get('bounds', '?')}"
                for node in nodes
                if node.attrib.get("class") == "android.widget.EditText"
            ]
            raise SmokeFailure(
                f"Field label was not found during {self.step}; visible labels: {' | '.join(labels[:24])}; "
                f"editable controls: {' | '.join(controls[:8])}."
            )
        parent = parents.get(label_node)
        if parent is None:
            raise SmokeFailure(f"Field parent was not found during {self.step}.")
        siblings = list(parent)
        start = siblings.index(label_node) + 1
        for sibling in siblings[start:]:
            if predicate(sibling):
                return sibling
        raise SmokeFailure(f"Control following its label was not found during {self.step}.")

    def field(self, label: str) -> ET.Element:
        nodes, _ = self.nodes()
        hinted_field = next(
            (
                node for node in nodes
                if node.attrib.get("class") == "android.widget.EditText" and self.value(node) == label
            ),
            None,
        )
        if hinted_field is not None:
            return hinted_field
        try:
            return self.next_sibling_after(label, lambda node: node.attrib.get("class") == "android.widget.EditText")
        except SmokeFailure:
            # Compose exposes some labels and text inputs as separate accessibility
            # nodes rather than siblings. Use the visible form order in those cases.
            fallback_indexes = {
                "Seu nome": 0,
                "Senha local (mínimo 12 caracteres)": 1,
                "Confirmar senha": 2,
                "Senha local": 0,
                "Descrição": 0,
                "Valor em reais": 1,
            }
            index = fallback_indexes.get(label)
            editable = sorted(
                (node for node in nodes if node.attrib.get("class") == "android.widget.EditText"),
                key=lambda node: self.bounds(node)[1],
            )
            if index is not None and index < len(editable):
                return editable[index]
            raise SmokeFailure(
                f"Could not map field '{label}' to an editable control during {self.step}; "
                f"visible edit fields: {len(editable)}."
            )

    def field_is_visible(self, field: ET.Element) -> bool:
        target_bounds = field.attrib.get("bounds")
        nodes, parents = self.nodes()
        current = next(
            (
                node for node in nodes
                if node.attrib.get("class") == "android.widget.EditText"
                and node.attrib.get("bounds") == target_bounds
            ),
            None,
        )
        if current is None:
            return False
        top = self.bounds(current)[1]
        bottom = self.bounds(current)[3]
        ancestor = parents.get(current)
        while ancestor is not None and ancestor.attrib.get("class") != "android.widget.ScrollView":
            ancestor = parents.get(ancestor)
        if ancestor is None:
            return 0 <= top and bottom <= self.height
        _, viewport_top, _, viewport_bottom = self.bounds(ancestor)
        return top >= viewport_top and bottom <= viewport_bottom

    def tap_after_label(self, label: str) -> None:
        last_bounds = "not found"
        for _ in range(12):
            try:
                control = self.date_control_after_label(label)
            except SmokeFailure:
                self.scroll_form()
                time.sleep(0.25)
                continue
            top, bottom, viewport_top, viewport_bottom = self.control_viewport(control)
            last_bounds = str(self.bounds(control))
            if top >= viewport_top and bottom <= viewport_bottom:
                print(
                    f"[{self.step}] tapping date control {label} at {last_bounds} "
                    f"inside viewport {viewport_top}..{viewport_bottom}",
                    flush=True,
                )
                self.tap(control)
                return
            if top < viewport_top:
                self.scroll_form_down()
            else:
                self.scroll_form()
            time.sleep(0.25)
        raise SmokeFailure(f"Date field '{label}' stayed outside the visible area during {self.step}; last bounds: {last_bounds}.")

    @staticmethod
    def date_field_index(label: str) -> int:
        indexes = {
            "Data do fato, se aconteceu": 0,
            "Data do pagamento/recebimento": 1,
        }
        if label not in indexes:
            raise SmokeFailure(f"Unknown date field during movement form: {label}.")
        return indexes[label]

    def scroll_form(self) -> None:
        x, start_y = self.input_point(self.width // 2, int(self.height * 0.78))
        _, end_y = self.input_point(self.width // 2, int(self.height * 0.28))
        self.shell(
            "input", "swipe", str(x), str(start_y),
            str(x), str(end_y), "350",
        )

    def scroll_form_down(self) -> None:
        x, start_y = self.input_point(self.width // 2, int(self.height * 0.28))
        _, end_y = self.input_point(self.width // 2, int(self.height * 0.78))
        self.shell(
            "input", "swipe", str(x), str(start_y),
            str(x), str(end_y), "350",
        )

    def scroll_to_top(self) -> None:
        for _ in range(10):
            self.scroll_form_down()

    def ensure_visible(self, label: str) -> tuple[list[ET.Element], dict[ET.Element, ET.Element], ET.Element]:
        for attempt in range(7):
            nodes, parents = self.nodes()
            label_node = next((node for node in nodes if self.value(node) == label), None)
            if label_node is not None:
                return nodes, parents, label_node
            if attempt < 6:
                self.scroll_form()
        raise SmokeFailure(f"Field label '{label}' is not visible during {self.step}.")

    def date_control_after_label(self, label: str) -> ET.Element:
        nodes, parents, label_node = self.ensure_visible(label)
        label_bottom = self.bounds(label_node)[3]
        nodes, parents = self.nodes()
        controls: dict[str, ET.Element] = {}
        for node in nodes:
            value = self.value(node)
            try:
                dt.datetime.strptime(value, "%d/%m/%Y")
            except ValueError:
                continue
            control = node
            while control.attrib.get("clickable") != "true" and control in parents:
                control = parents[control]
            if control.attrib.get("clickable") == "true" and self.bounds(control)[1] >= label_bottom:
                controls[control.attrib.get("bounds", str(id(control)))] = control
        if not controls:
            raise SmokeFailure(f"Date button following '{label}' is not visible during {self.step}.")
        return min(controls.values(), key=lambda node: self.bounds(node)[1])

    def button_text_after_label(self, label: str) -> str:
        for attempt in range(12):
            try:
                button = self.date_control_after_label(label)
            except SmokeFailure:
                if attempt == 11:
                    raise
                self.scroll_form()
                time.sleep(0.25)
                continue
            top, bottom, viewport_top, viewport_bottom = self.control_viewport(button)
            if top < viewport_top:
                self.scroll_form_down()
                time.sleep(0.25)
                continue
            if bottom > viewport_bottom:
                self.scroll_form()
                time.sleep(0.25)
                continue
            text = next((self.value(node) for node in button.iter() if self.value(node)), "")
            if text:
                return text
        raise SmokeFailure(f"Date button following '{label}' stayed outside the visible area during {self.step}.")

    def type_field(self, label: str, value: str, password: bool = False) -> None:
        print(f"[{self.step}] entering field {label}", flush=True)
        try:
            field = self.field(label)
        except SmokeFailure:
            nodes, _ = self.nodes()
            has_focused_edit = any(
                node.attrib.get("class") == "android.widget.EditText" and node.attrib.get("focused") == "true"
                for node in nodes
            )
            if has_focused_edit:
                # Follow the form's IME_ACTION_NEXT when the next field is below
                # the keyboard on a short viewport.
                self.shell("input", "keyevent", "KEYCODE_ENTER")
                time.sleep(0.35)
            try:
                field = self.field(label)
            except SmokeFailure:
                self.hide_keyboard()
                self.ensure_visible(label)
                field = self.field(label)
        if not self.field_is_visible(field):
            nodes, _ = self.nodes()
            has_focused_edit = any(
                node.attrib.get("class") == "android.widget.EditText" and node.attrib.get("focused") == "true"
                for node in nodes
            )
            if has_focused_edit:
                # The field exists in the accessibility tree but is below the IME.
                self.shell("input", "keyevent", "KEYCODE_ENTER")
                time.sleep(0.35)
                field = self.field(label)
            if not self.field_is_visible(field):
                self.hide_keyboard()
                for _ in range(8):
                    field = self.field(label)
                    if self.field_is_visible(field):
                        break
                    self.scroll_form()
                    time.sleep(0.25)
                if not self.field_is_visible(field):
                    raise SmokeFailure(f"Field '{label}' stayed outside the visible area during {self.step}.")
        self.tap(field)
        time.sleep(0.25)
        focused_field = self.field(label)
        if focused_field.attrib.get("focused") != "true":
            raise SmokeFailure(f"Field '{label}' did not receive focus during {self.step}.")
        if password:
            deadline = time.monotonic() + 2
            field_visible = False
            while time.monotonic() < deadline:
                focused_field = self.field(label)
                if focused_field.attrib.get("focused") != "true":
                    raise SmokeFailure(f"Password field did not receive focus during {self.step}.")
                nodes, parents = self.nodes()
                focused = next((node for node in nodes if node.attrib.get("focused") == "true" and node.attrib.get("class") == "android.widget.EditText"), None)
                if focused is None:
                    raise SmokeFailure(f"Password field did not remain focused during {self.step}.")
                scroll = parents.get(focused)
                while scroll is not None and scroll.attrib.get("class") != "android.widget.ScrollView":
                    scroll = parents.get(scroll)
                if scroll is None or self.bounds(focused)[3] <= self.bounds(scroll)[3]:
                    field_visible = True
                    break
                time.sleep(0.25)
            if not field_visible:
                raise SmokeFailure(f"Focused password field is covered by the keyboard during {self.step}.")
        self.shell("input", "text", value)

    def replace_field(self, label: str, value: str) -> None:
        self.ensure_visible(label)
        field = self.field(label)
        existing = self.value(field)
        self.tap(field)
        self.shell("input", "keyevent", "KEYCODE_MOVE_END")
        for _ in existing:
            self.shell("input", "keyevent", "KEYCODE_DEL")
        self.shell("input", "text", value)

    def hide_keyboard(self) -> None:
        self.shell("input", "keyevent", "4")
        deadline = time.monotonic() + 8
        while time.monotonic() < deadline:
            state = self.shell("dumpsys", "input_method")
            if re.search(r"mInputShown=true", state) is None:
                return
            time.sleep(0.2)
        raise SmokeFailure(f"The Android keyboard remained open during {self.step}.")

    def select_day(self, value: dt.date, picker_month: dt.date) -> None:
        self.wait_for("OK")
        if value.year != picker_month.year or value.month != picker_month.month:
            nodes, _ = self.nodes()
            if any(self.value(node) == "Previous month" for node in nodes):
                self.tap_text("Previous month")
            else:
                self.tap_text(value.strftime("%b"))
        nodes, _ = self.nodes()
        day_label = str(value.day)
        labels = [self.value(node) for node in nodes]
        if day_label not in labels and f"{value.day:02d}" in labels:
            day_label = f"{value.day:02d}"
        if day_label not in labels:
            calendar_controls = [
                f"{node.attrib.get('class', '?')}:{self.value(node)}:{node.attrib.get('bounds', '?')}"
                for node in nodes
                if self.value(node) and node.attrib.get("class") != "android.widget.EditText"
            ]
            print(f"[{self.step}] date picker controls: {' | '.join(calendar_controls[:32])}", flush=True)
        self.tap_text(day_label)
        self.tap_text("OK")

    def choose_previous_day(self, label: str, value: dt.date, picker_month: dt.date) -> None:
        self.tap_after_label(label)
        self.select_day(value, picker_month)


def locate_adb() -> str:
    configured = os.environ.get("ADB")
    if configured:
        return configured
    found = shutil.which("adb")
    if found:
        return found
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if sdk and (Path(sdk) / "platform-tools/adb").exists():
        return str(Path(sdk) / "platform-tools/adb")
    raise SmokeFailure("Set ADB or ANDROID_HOME so the test can find adb.")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial for a disposable Android emulator")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK)
    parser.add_argument("--timeout", type=int, default=60)
    parser.add_argument("--screen-size", help="Temporary logical AVD size, for example 720x1600; reset on exit")
    args = parser.parse_args()

    if not args.serial.startswith("emulator-"):
        parser.error("This test accepts emulator serials only.")
    if not args.apk.is_file():
        parser.error("Build the debug APK first or pass --apk.")
    if args.screen_size:
        match = re.fullmatch(r"(\d{3,4})x(\d{3,4})", args.screen_size)
        if not match or any(not 320 <= int(dimension) <= 4000 for dimension in match.groups()):
            parser.error("--screen-size must be WIDTHxHEIGHT with each dimension from 320 to 4000.")

    safe_to_clear = False
    screen_size_changed = False
    adb = ""
    try:
        adb = locate_adb()
        emulator = subprocess.run(
            [adb, "-s", args.serial, "shell", "getprop", "ro.kernel.qemu"],
            check=False,
            capture_output=True,
            text=True,
            timeout=30,
        )
        if emulator.returncode != 0 or emulator.stdout.strip() != "1":
            raise SmokeFailure("The selected device is not an Android emulator.")
        safe_to_clear = True
        if args.screen_size:
            screen_size_changed = True
            resized = subprocess.run(
                [adb, "-s", args.serial, "shell", "wm", "size", args.screen_size],
                check=False,
                capture_output=True,
                text=True,
                timeout=30,
            )
            if resized.returncode != 0:
                raise SmokeFailure("Could not set the temporary emulator screen size.")
        smoke = UiSmoke(adb, args.serial, args.timeout)
        smoke.step = "emulator verification"

        smoke.step = "isolated package installation"
        smoke.command("install", "-r", str(args.apk))
        smoke.shell("pm", "clear", PACKAGE)

        alphabet = string.ascii_lowercase + string.digits
        password = "".join(secrets.choice(alphabet) for _ in range(24))
        today = dt.date.fromisoformat(smoke.shell("date", "+%F"))
        fact_date = today - dt.timedelta(days=1)
        payment_date = today - dt.timedelta(days=2)
        fact_label = fact_date.strftime("%d/%m/%Y")
        payment_label = payment_date.strftime("%d/%m/%Y")

        smoke.step = "local profile UI"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.step = "opening profile creation screen"
        smoke.wait_for("Criar perfil local")
        smoke.type_field("Seu nome", "UiSmoke")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.step = "opening home after profile creation"
        smoke.wait_for("Início", timeout=120)

        smoke.step = "movement date and recurrence UI"
        smoke.tap_text("Mov.")
        smoke.tap_text("Nova movimentação", contains=True)
        smoke.step = "opening movement form"
        smoke.wait_for("Nova movimentação")
        smoke.type_field("Descrição", "ui-smoke-recurring")
        smoke.type_field("Valor em reais", "12,34")
        smoke.hide_keyboard()
        smoke.choose_previous_day("Data do fato, se aconteceu", fact_date, today)
        if smoke.button_text_after_label("Data do fato, se aconteceu") != fact_label:
            raise SmokeFailure("The selected fact date did not appear in the form.")
        if smoke.button_text_after_label("Data do pagamento/recebimento") != fact_label:
            raise SmokeFailure("The payment date did not follow the edited fact date.")
        smoke.choose_previous_day("Data do pagamento/recebimento", payment_date, fact_date)
        if smoke.button_text_after_label("Data do pagamento/recebimento") != payment_label:
            raise SmokeFailure("The manual payment date was not retained.")
        smoke.tap_text("Mensal")
        first_series_month = month_at_offset(fact_date, 1)
        initial_end_month = max(month_at_offset(today, 1), first_series_month)
        final_series_month = month_at_offset(fact_date, 35)
        smoke.tap_text("Repetir mensalmente até", contains=True)
        smoke.wait_for("OK")
        month_steps = month_distance(initial_end_month, final_series_month)
        smoke.tap_repeated("Next month", month_steps)
        # The platform DatePicker renders the month heading visually but omits
        # it from the accessibility tree; selecting day 1 commits that month.
        smoke.tap_text("1")
        smoke.tap_text("OK")
        final_month_label = f"Repetir mensalmente até {MONTH_NAMES_PT_BR[final_series_month.month - 1]} {final_series_month.year}"
        smoke.wait_for(final_month_label)
        smoke.tap_text("Salvar movimentação")
        smoke.step = "finding saved movement"
        smoke.wait_for("ui-smoke-recurring")
        rows, _ = smoke.nodes()
        date_line = next((smoke.value(node) for node in rows if "Fato:" in smoke.value(node) and "Caixa:" in smoke.value(node)), "")
        if fact_label not in date_line or payment_label not in date_line:
            raise SmokeFailure("Saved movement did not preserve the distinct fact and payment dates.")

        smoke.step = "SQLCipher persistence after process restart"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.step = "showing unlock screen after restart"
        smoke.wait_for("Desbloquear cofre", timeout=90)
        smoke.step = "unlocking local profile"
        smoke.type_field("Senha local", password, password=True)
        smoke.hide_keyboard()
        smoke.tap_text("Desbloquear com senha")
        smoke.step = "opening home after unlock"
        smoke.wait_for("Início", timeout=120)
        smoke.step = "opening movements after unlock"
        smoke.tap_text("Mov.")
        smoke.step = "finding original movement after unlock"
        if fact_date.month != today.month or fact_date.year != today.year:
            smoke.tap_text("‹")
        smoke.wait_for("ui-smoke-recurring")
        rows, _ = smoke.nodes()
        date_line = next((smoke.value(node) for node in rows if "Fato:" in smoke.value(node) and "Caixa:" in smoke.value(node)), "")
        if fact_label not in date_line or payment_label not in date_line:
            raise SmokeFailure("Restarted movement did not preserve the distinct fact and payment dates.")
        smoke.step = "opening next month forecast"
        smoke.tap_text("›")
        smoke.wait_for("ui-smoke-recurring")
        smoke.step = "opening recurring occurrence actions"
        smoke.tap_text("Ações da série")
        smoke.wait_for("Cancelar todas as pendentes conhecidas")
        smoke.tap_list_item("Pular somente esta ocorrência")
        smoke.wait_for("Pular esta ocorrência?")
        smoke.tap_text("Pular somente esta ocorrência")
        smoke.wait_for("Somente esta previsão foi pulada.")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.tap_text("‹")
        smoke.wait_for("ui-smoke-recurring")
        smoke.tap_text("›")
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.step = "verifying a later monthly occurrence survived the skip"
        smoke.tap_text("›")
        smoke.wait_for("ui-smoke-recurring")
        smoke.tap_repeated("›", 33, interval=0.2)
        smoke.step = "verifying the 36th inclusive occurrence"
        smoke.wait_for("ui-smoke-recurring")
        smoke.tap_text("›")
        smoke.step = "verifying recurrence ends after 36 months"
        smoke.wait_for("Nenhuma movimentação neste mês.")
        smoke.step = "cleanup of synthetic test profile"
        smoke.command("shell", "am", "force-stop", PACKAGE)
        smoke.shell("pm", "clear", PACKAGE)
        print("AVD_UI_SMOKE_PASSED")
        return 0
    except SmokeFailure as exc:
        print(f"AVD_UI_SMOKE_FAILED: {exc}", file=sys.stderr)
        return 1
    finally:
        if safe_to_clear:
            # The package name is fixed to the development-only isolated ID above.
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=10)
                subprocess.run([adb, "-s", args.serial, "shell", "pm", "clear", PACKAGE], capture_output=True, timeout=20)
            except Exception:
                pass
        if screen_size_changed:
            try:
                subprocess.run([adb, "-s", args.serial, "shell", "wm", "size", "reset"], capture_output=True, timeout=20)
            except Exception:
                pass


if __name__ == "__main__":
    raise SystemExit(main())
