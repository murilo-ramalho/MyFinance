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
            detail = (result.stderr or result.stdout).strip().replace("\n", " ")
            suffix = f" ({detail})" if detail else ""
            raise SmokeFailure(f"ADB failed during {self.step} running {' '.join(args)}{suffix}.")
        return result.stdout.strip()

    def shell(self, *args: str, timeout: int = 30) -> str:
        return self.command("shell", *args, timeout=timeout)

    def hierarchy(self) -> ET.Element:
        # Never accept a stale hierarchy if UIAutomator has not produced a fresh file yet.
        last_error: Exception | None = None
        for _ in range(12):
            self.shell("rm", "-f", HIERARCHY)
            try:
                self.command("shell", "uiautomator", "dump", HIERARCHY, timeout=45)
                source = self.shell("cat", HIERARCHY)
                return ET.fromstring(source)
            except (SmokeFailure, ET.ParseError) as exc:
                last_error = exc
                time.sleep(0.5)
        raise SmokeFailure(f"Could not read a fresh UI hierarchy during {self.step}.") from last_error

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
        fallback: ET.Element | None = None
        for node in nodes:
            value = self.value(node)
            if (needle in value) if contains else (value == needle):
                if fallback is None:
                    fallback = node
                control = node
                while control.attrib.get("clickable") != "true" and control in parents:
                    control = parents[control]
                if control.attrib.get("clickable") == "true":
                    return node, parents
        if fallback is not None:
            return fallback, parents
        visible = " | ".join(self.value(node) for node in nodes if self.value(node))
        raise SmokeFailure(
            f"Expected UI control '{needle}' was not found during {self.step}; "
            f"visible labels: {visible[:600]}."
        )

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

    def assert_accessible_target(
        self,
        label: str,
        role_class: str,
        *,
        selected: bool | None = None,
        min_size_dp: int = 48,
    ) -> None:
        nodes, _ = self.nodes()
        matches = [
            node for node in nodes
            if self.value(node) == label and node.attrib.get("class") == role_class
        ]
        if not matches:
            exposed = [
                f"{node.attrib.get('class', '?')}:{self.value(node)}:"
                f"clickable={node.attrib.get('clickable', 'false')}:"
                f"checkable={node.attrib.get('checkable', 'false')}:"
                f"checked={node.attrib.get('checked', 'false')}:"
                f"selected={node.attrib.get('selected', 'false')}"
                for node in nodes if self.value(node) == label
            ]
            raise SmokeFailure(
                f"'{label}' is not exposed with role {role_class} during {self.step}; "
                f"matching nodes: {' | '.join(exposed) or 'none'}."
            )
        density_match = re.search(r"Physical density:\s*(\d+)", self.shell("wm", "density"))
        if not density_match:
            raise SmokeFailure("Could not determine screen density for the accessibility target check.")
        min_px = round(int(density_match.group(1)) * min_size_dp / 160)
        for node in matches:
            left, top, right, bottom = self.bounds(node)
            if right - left < min_px or bottom - top < min_px:
                raise SmokeFailure(
                    f"'{label}' has an accessibility target smaller than {min_size_dp} dp during {self.step}."
                )
        state_attribute = "checked" if role_class == "android.widget.RadioButton" else "selected"
        if selected is not None and not any(
            node.attrib.get(state_attribute) == str(selected).lower() for node in matches
        ):
            expected = str(selected).lower()
            raise SmokeFailure(
                f"'{label}' does not expose {state_attribute}={expected} to accessibility during {self.step}."
            )

    def control_viewport(
        self,
        control: ET.Element,
        parents: dict[ET.Element, ET.Element],
    ) -> tuple[int, int, int, int]:
        # `tap_text` just resolved this node and its ancestors from one fresh
        # hierarchy. Reuse that snapshot instead of issuing a second, costly
        # `uiautomator dump` before every tap.
        _, top, _, bottom = self.bounds(control)
        viewport_top, viewport_bottom = 0, self.height - max(64, self.height // 20)
        ancestor = parents.get(control)
        while ancestor is not None and ancestor.attrib.get("class") != "android.widget.ScrollView":
            ancestor = parents.get(ancestor)
        if ancestor is not None:
            _, viewport_top, _, viewport_bottom = self.bounds(ancestor)
        return top, bottom, viewport_top, viewport_bottom

    def tap(self, node: ET.Element) -> None:
        x, y = self.center(node)
        self.shell("input", "tap", str(x), str(y))

    def tap_list_item(self, needle: str) -> None:
        deadline = time.monotonic() + min(self.timeout, 30)
        last_labels: list[str] = []
        last_scroll = 0.0
        scroll_direction = 1
        while time.monotonic() < deadline:
            nodes, parents = self.nodes()
            last_labels = [self.value(node) for node in nodes if self.value(node)]
            node = next((item for item in nodes if self.value(item) == needle), None)
            if node is not None:
                ancestor = parents.get(node)
                row = node
                while ancestor is not None and ancestor.attrib.get("class") != "android.widget.ListView":
                    row = ancestor
                    ancestor = parents.get(ancestor)
                if ancestor is not None:
                    left, top, right, bottom = self.bounds(row)
                    if right <= 0 or bottom <= 0 or left >= self.width or top >= self.height:
                        raise SmokeFailure(f"Android list item '{needle}' is outside the screen during {self.step}.")
                    self.tap(row)
                    return
            now = time.monotonic()
            list_view = next(
                (item for item in nodes if item.attrib.get("class") == "android.widget.ListView"),
                None,
            )
            if list_view is not None and now - last_scroll >= 1.0:
                left, top, right, bottom = self.bounds(list_view)
                if bottom - top >= 100 and right > left:
                    x = (left + right) // 2
                    start_y = top + int((bottom - top) * (0.35 if scroll_direction > 0 else 0.70))
                    end_y = top + int((bottom - top) * (0.70 if scroll_direction > 0 else 0.35))
                    self.shell("input", "swipe", str(x), str(start_y), str(x), str(end_y), "300")
                    scroll_direction *= -1
                    last_scroll = now
            time.sleep(0.25)
        visible = " | ".join(last_labels[:32])
        raise SmokeFailure(
            f"Expected Android list item '{needle}' was not visible during {self.step}; visible labels: {visible}."
        )

    def tap_repeated(self, needle: str, count: int, interval: float = 0.25) -> None:
        if count <= 0:
            return
        try:
            node, _ = self.find(needle)
        except SmokeFailure as exc:
            nodes, _ = self.nodes()
            controls = [
                f"{item.attrib.get('class', '?')}:{self.value(item)}@{item.attrib.get('bounds', '?')}"
                for item in nodes
                if item.attrib.get("class") != "android.widget.EditText" and self.value(item)
            ]
            raise SmokeFailure(
                f"Expected repeated UI control '{needle}' was not found during {self.step}; "
                f"visible controls: {' | '.join(controls[:32])}."
            ) from exc
        x, y = self.center(node)
        for _ in range(count):
            self.shell("input", "tap", str(x), str(y))
            time.sleep(interval)

    def advance_month_picker(self, count: int) -> bool:
        """Advance the native date picker in calendar or compact spinner layout."""
        month_arrows = {"Next month", "Próximo mês", "Mês seguinte"}
        nodes, _ = self.nodes()
        spinner_mode = False
        for _ in range(max(0, count)):
            arrow = next((node for node in nodes if self.value(node) in month_arrows), None)
            if arrow is not None:
                self.tap(arrow)
            else:
                spinner_mode = True
                # At narrow AVD widths Android renders three NumberPickers.
                # The month wheel is the left column; tapping its lower visible
                # value advances one month without relying on locale strings.
                month_values = []
                for node in nodes:
                    if node.attrib.get("class") != "android.widget.Button" or not self.value(node):
                        continue
                    left, top, right, _ = self.bounds(node)
                    if right <= int(self.width * 0.4) and top >= int(self.height * 0.25):
                        month_values.append(node)
                if not month_values:
                    controls = [
                        f"{node.attrib.get('class', '?')}:{self.value(node)}@{node.attrib.get('bounds', '?')}"
                        for node in nodes
                        if node.attrib.get("class") != "android.widget.EditText" and self.value(node)
                    ]
                    raise SmokeFailure(
                        f"Could not locate a month control during {self.step}; "
                        f"visible controls: {' | '.join(controls[:24])}."
                    )
                self.tap(max(month_values, key=lambda item: self.bounds(item)[1]))
            time.sleep(0.15)
            nodes, _ = self.nodes()
            if not any(self.value(node) == "OK" for node in nodes):
                raise SmokeFailure("The native end-month picker closed before its selection was confirmed.")
        return spinner_mode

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
                top, bottom, viewport_top, viewport_bottom = self.control_viewport(node, parents)
                if top >= viewport_top and bottom <= viewport_bottom:
                    if needle == "Criar perfil protegido":
                        print(f"[{self.step}] tapping profile button at {self.bounds(node)}", flush=True)
                    self.tap(node)
                    return
                if top < viewport_top:
                    self.scroll_control_into_view(
                        viewport_top, viewport_bottom, toward_bottom=True, overflow=viewport_top - top,
                    )
                else:
                    self.scroll_control_into_view(
                        viewport_top, viewport_bottom, toward_bottom=False, overflow=bottom - viewport_bottom,
                    )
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
        if label == "Valor reservado":
            # Compose may expose the reserve amount under the same accessibility
            # parent as the name field; follow the stable order of this two-field form.
            editable = sorted(
                (node for node in nodes if node.attrib.get("class") == "android.widget.EditText"),
                key=lambda node: self.bounds(node)[1],
            )
            if len(editable) >= 2:
                return editable[1]
        hinted_field = next(
            (
                node for node in nodes
                if node.attrib.get("class") == "android.widget.EditText"
                and (node.attrib.get("content-desc") == label or node.attrib.get("text") == label)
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
                "Intervalo em meses": 2,
                "Intervalo em dias": 2,
                "Meses após a execução": 2,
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
                control, parents = self.date_control_after_label(label)
            except SmokeFailure:
                self.scroll_form()
                time.sleep(0.25)
                continue
            top, bottom, viewport_top, viewport_bottom = self.control_viewport(control, parents)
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
        top, bottom = self.scroll_viewport_vertical_bounds()
        viewport_height = bottom - top
        x = self.width // 2
        start_y = top + int(viewport_height * 0.78)
        end_y = top + int(viewport_height * 0.35)
        self.shell(
            "input", "swipe", str(x), str(start_y),
            str(x), str(end_y), "350",
        )

    def scroll_form_down(self) -> None:
        top, bottom = self.scroll_viewport_vertical_bounds()
        viewport_height = bottom - top
        x = self.width // 2
        start_y = top + int(viewport_height * 0.35)
        end_y = top + int(viewport_height * 0.78)
        self.shell(
            "input", "swipe", str(x), str(start_y),
            str(x), str(end_y), "350",
        )

    def scroll_viewport_vertical_bounds(self) -> tuple[int, int]:
        nodes, _ = self.nodes()
        viewport = next(
            (node for node in nodes if node.attrib.get("class") == "android.widget.ScrollView" and node.attrib.get("scrollable") == "true"),
            None,
        )
        if viewport is None:
            raise SmokeFailure(f"Scrollable form viewport was not found during {self.step}.")
        _, top, _, bottom = self.bounds(viewport)
        if bottom - top < 120:
            raise SmokeFailure(f"Scrollable form viewport is too small during {self.step}.")
        return top, bottom

    def scroll_control_into_view(
        self,
        viewport_top: int,
        viewport_bottom: int,
        *,
        toward_bottom: bool,
        overflow: int,
    ) -> None:
        margin = min(80, max(24, (viewport_bottom - viewport_top) // 8))
        safe_top = max(viewport_top + margin, self.fixed_navigation_bottom() + 24)
        safe_bottom = viewport_bottom - margin
        available = safe_bottom - safe_top
        if available < 80:
            if toward_bottom:
                self.scroll_form_down()
            else:
                self.scroll_form()
            return
        gesture = min(200, max(80, overflow + margin))
        gesture = min(gesture, available)
        if toward_bottom:
            start_y = safe_top
            end_y = min(safe_bottom, start_y + gesture)
        else:
            start_y = safe_bottom
            end_y = max(safe_top, start_y - gesture)
        if abs(end_y - start_y) < 60:
            if toward_bottom:
                self.scroll_form_down()
            else:
                self.scroll_form()
            return
        x = self.width // 2
        self.shell("input", "swipe", str(x), str(start_y), str(x), str(end_y), "350")

    def fixed_navigation_bottom(self) -> int:
        nodes, _ = self.nodes()
        nav_bottom = max(
            (
                self.bounds(node)[3]
                for node in nodes
                if node.attrib.get("class") == "android.view.View"
                and node.attrib.get("content-desc") == "Início"
            ),
            default=0,
        )
        return nav_bottom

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

    def date_control_after_label(
        self, label: str,
    ) -> tuple[ET.Element, dict[ET.Element, ET.Element]]:
        nodes, parents, label_node = self.ensure_visible(label)
        label_bottom = self.bounds(label_node)[3]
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
        return min(controls.values(), key=lambda node: self.bounds(node)[1]), parents

    def button_text_after_label(self, label: str) -> str:
        for attempt in range(12):
            try:
                button, parents = self.date_control_after_label(label)
            except SmokeFailure:
                if attempt == 11:
                    raise
                self.scroll_form()
                time.sleep(0.25)
                continue
            top, bottom, viewport_top, viewport_bottom = self.control_viewport(button, parents)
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
            visible_nodes: list[ET.Element] = []
            while time.monotonic() < deadline:
                focused_field = self.field(label)
                if focused_field.attrib.get("focused") != "true":
                    raise SmokeFailure(f"Password field did not receive focus during {self.step}.")
                nodes, parents = self.nodes()
                visible_nodes = nodes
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
            if re.search(r"mInputShown=true", self.shell("dumpsys", "input_method")) is None:
                raise SmokeFailure(f"The keyboard is not open while editing a password field during {self.step}.")
            if not any(
                self.value(node) == f"Editando: {label}"
                and node.attrib.get("class") != "android.widget.EditText"
                for node in visible_nodes
            ):
                raise SmokeFailure(f"The floating editor is missing while the password field is focused during {self.step}.")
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
        state = self.shell("dumpsys", "input_method")
        if re.search(r"mInputShown=true", state) is None:
            return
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
        spinner_day_selected = False
        if day_label not in labels:
            # Compact Android DatePicker uses a NumberPicker; its selected
            # number is the center EditText, while adjacent buttons can wrap
            # or fail to advance reliably across larger day differences.
            day_inputs = []
            for node in nodes:
                if node.attrib.get("class") != "android.widget.EditText" or node.attrib.get("resource-id") != "android:id/numberpicker_input":
                    continue
                left, _, right, _ = self.bounds(node)
                if int(self.width * 0.35) <= (left + right) // 2 <= int(self.width * 0.65):
                    day_inputs.append(node)
            if day_inputs:
                day_input = day_inputs[0]
                current_day = self.value(day_input)
                if current_day.isdigit() and int(current_day) != value.day:
                    self.tap(day_input)
                    self.shell("input", "keyevent", "KEYCODE_MOVE_END")
                    for _ in current_day:
                        self.shell("input", "keyevent", "KEYCODE_DEL")
                    self.shell("input", "text", f"{value.day:02d}")
                    if re.search(r"mInputShown=true", self.shell("dumpsys", "input_method")):
                        self.hide_keyboard()
                    time.sleep(0.15)
                    nodes, _ = self.nodes()
                    selected_day = next((
                        self.value(node) for node in nodes
                        if node.attrib.get("class") == "android.widget.EditText"
                        and node.attrib.get("resource-id") == "android:id/numberpicker_input"
                        and int((self.bounds(node)[0] + self.bounds(node)[2]) / 2)
                            in range(int(self.width * 0.35), int(self.width * 0.65) + 1)
                    ), "")
                    if not selected_day.isdigit() or int(selected_day) != value.day:
                        raise SmokeFailure(
                            f"Date spinner kept day {selected_day!r}; expected {value.day:02d} during {self.step}."
                        )
                    spinner_day_selected = True

        if day_label not in labels and not spinner_day_selected:
            # At compact widths Android exposes the NumberPicker's adjacent
            # values (for example 09 and 11) as buttons while hiding the
            # selected value (10) in the center of the wheel. Walk one day at
            # a time toward the requested date, then leave the centered value
            # selected when the target sits between two adjacent buttons.
            for _ in range(32):
                nodes, _ = self.nodes()
                day_options: list[tuple[int, str]] = []
                for node in nodes:
                    if node.attrib.get("class") != "android.widget.Button":
                        continue
                    label = self.value(node)
                    if not re.fullmatch(r"\d{1,2}", label):
                        continue
                    left, _, right, _ = self.bounds(node)
                    if int(self.width * 0.35) <= (left + right) // 2 <= int(self.width * 0.65):
                        number = int(label)
                        if 1 <= number <= 31:
                            day_options.append((number, label))
                values = sorted({number for number, _ in day_options})
                if value.day in values:
                    self.tap_text(next(label for number, label in day_options if number == value.day))
                    nodes, _ = self.nodes()
                    spinner_day_selected = True
                    break
                if len(values) >= 2 and values[-1] - values[0] == len(values) - 1 and values[0] < value.day < values[-1]:
                    # The two accessible buttons flank the hidden selected day.
                    spinner_day_selected = True
                    break
                if not values:
                    break
                target = min(values, key=lambda number: abs(number - value.day))
                if target == value.day:
                    break
                label = next(label for number, label in day_options if number == target)
                self.tap_text(label)
                time.sleep(0.15)
                nodes, _ = self.nodes()
                labels = [self.value(node) for node in nodes]
                if day_label in labels or f"{value.day:02d}" in labels:
                    break
            if not spinner_day_selected:
                day_label = str(value.day)
                labels = [self.value(node) for node in nodes]
                if day_label not in labels and f"{value.day:02d}" in labels:
                    day_label = f"{value.day:02d}"
        if not spinner_day_selected:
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


def create_simple_movement(smoke: UiSmoke, title: str, direction: str, amount: str) -> None:
    smoke.tap_text("Nova movimentação", contains=True)
    smoke.wait_for("Nova movimentação")
    if direction != "Saída":
        smoke.tap_text(direction)
    for _ in range(8):
        smoke.scroll_form()
    smoke.wait_for("Salvar movimentação")
    smoke.scroll_to_top()
    smoke.type_field("Descrição", title)
    smoke.type_field("Valor em reais", amount)
    smoke.hide_keyboard()
    smoke.tap_text("Salvar movimentação")
    smoke.wait_for(title)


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
    parser.add_argument("--adb", type=Path, help="Path to adb; defaults to the configured Android SDK")
    parser.add_argument("--timeout", type=int, default=60)
    parser.add_argument("--screen-size", help="Temporary logical AVD size, for example 720x1600; reset on exit")
    parser.add_argument("--keyboard-only", action="store_true", help="Stop after testing safe areas, accessibility, and the floating editor")
    parser.add_argument("--retroactive-only", action="store_true", help="Stop after editing a simple movement and checking persistence")
    parser.add_argument("--annual-only", action="store_true", help="Check the annual income projection in the native home screen")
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
    smoke: UiSmoke | None = None
    try:
        adb = str(args.adb) if args.adb is not None else locate_adb()
        if args.adb is not None and not args.adb.is_file():
            raise SmokeFailure("The supplied adb executable does not exist.")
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
        smoke.hide_keyboard()

        smoke.step = "isolated package installation"
        smoke.command("install", "-r", str(args.apk))
        smoke.shell("pm", "clear", PACKAGE)

        alphabet = string.ascii_lowercase + string.digits
        password = "".join(secrets.choice(alphabet) for _ in range(24))
        today = dt.date.fromisoformat(smoke.shell("date", "+%F"))
        fact_date = today - dt.timedelta(days=1)
        payment_date = today - dt.timedelta(days=2)
        retro_initial_date = today - dt.timedelta(days=1)
        retro_fact_date = today - dt.timedelta(days=5)
        retro_payment_date = today - dt.timedelta(days=6)
        fact_label = fact_date.strftime("%d/%m/%Y")
        payment_label = payment_date.strftime("%d/%m/%Y")
        retro_initial_label = retro_initial_date.strftime("%d/%m/%Y")
        retro_fact_label = retro_fact_date.strftime("%d/%m/%Y")
        retro_payment_label = retro_payment_date.strftime("%d/%m/%Y")

        smoke.step = "local profile UI"
        smoke.command("shell", "am", "start", "-n", ACTIVITY)
        smoke.step = "opening profile creation screen"
        smoke.wait_for("Criar perfil local")
        smoke.step = "safe area and input accessibility"
        smoke.hide_keyboard()
        smoke.scroll_to_top()
        smoke.wait_for("myFinance")
        header, _ = smoke.find("myFinance")
        density_match = re.search(r"Physical density:\s*(\d+)", smoke.shell("wm", "density"))
        if not density_match:
            raise SmokeFailure("Could not determine screen density for the safe-area check.")
        status_safe_top = round(int(density_match.group(1)) * 24 / 160)
        if smoke.bounds(header)[1] < status_safe_top:
            raise SmokeFailure("The app header overlaps the Android status bar safe area.")
        smoke.type_field("Seu nome", "UiSmoke")
        smoke.wait_for("Editando: Seu nome")
        nodes, _ = smoke.nodes()
        field = smoke.field("Seu nome")
        if field.attrib.get("focused") != "true":
            raise SmokeFailure("The name field lost focus while its floating editor was visible.")
        accessible_label = next(
            (node for node in nodes if node.attrib.get("content-desc") == "Seu nome"),
            None,
        )
        if accessible_label is None:
            raise SmokeFailure(
                "The focused name field has no matching accessible label in the Android UI tree."
            )
        if not any(
            left <= node_right and node_left <= right and top <= node_bottom and node_top <= bottom
            for node_left, node_top, node_right, node_bottom in [smoke.bounds(accessible_label)]
            for left, top, right, bottom in [smoke.bounds(field)]
        ):
            raise SmokeFailure("The accessible name label is not associated with the focused name field.")
        preview_label = next(
            (node for node in nodes if smoke.value(node) == "Editando: Seu nome" and node.attrib.get("class") != "android.widget.EditText"),
            None,
        )
        preview_value_visible = any(
            smoke.value(node) == "UiSmoke" and node.attrib.get("class") != "android.widget.EditText"
            for node in nodes
        )
        if preview_label is None or not preview_value_visible:
            raise SmokeFailure("The floating editor did not expose the active field and typed value.")
        if smoke.bounds(preview_label)[1] < status_safe_top:
            raise SmokeFailure("The floating editor overlaps the Android status bar safe area.")
        smoke.type_field("Senha local (mínimo 12 caracteres)", password, password=True)
        smoke.type_field("Confirmar senha", password, password=True)
        if args.keyboard_only:
            print("AVD_UI_KEYBOARD_PREVIEW_PASSED", flush=True)
            return 0
        smoke.hide_keyboard()
        smoke.tap_text("Criar perfil protegido")
        smoke.step = "opening home after profile creation"
        smoke.wait_for("Início", timeout=120)

        if args.annual_only:
            smoke.step = "creating external cash entries for annual projection"
            smoke.tap_text("Mov.")
            create_simple_movement(smoke, "ui-smoke-annual-income", "Entrada", "50,00")
            create_simple_movement(smoke, "ui-smoke-annual-offset", "Saída", "50,00")
            smoke.step = "checking annual income projection in home"
            smoke.tap_text("Início")
            smoke.wait_for_scrolled("Receita projetada no ano")
            smoke.wait_for_scrolled(
                "Receita projetada no ano. Recebida + compromissos + previsões. R$ 50,00",
                contains=True,
            )
            print("AVD_UI_ANNUAL_INCOME_PASSED", flush=True)
            return 0

        smoke.step = "movement date and recurrence UI"
        smoke.tap_text("Mov.")

        smoke.step = "creating a simple movement for retroactive edit"
        smoke.tap_text("Nova movimentação", contains=True)
        smoke.wait_for("Nova movimentação")
        smoke.assert_accessible_target("Saída", "android.widget.RadioButton", selected=True)
        smoke.tap_text("Entrada")
        smoke.assert_accessible_target("Entrada", "android.widget.RadioButton", selected=True)
        smoke.tap_text("Saída")
        smoke.assert_accessible_target("Saída", "android.widget.RadioButton", selected=True)
        for _ in range(8):
            smoke.scroll_form()
            time.sleep(0.2)
        smoke.wait_for("Salvar movimentação")
        smoke.assert_accessible_target("Salvar movimentação", "android.widget.Button")
        smoke.scroll_to_top()
        smoke.type_field("Descrição", "ui-smoke-retroactive")
        smoke.type_field("Valor em reais", "12,34")
        smoke.hide_keyboard()
        smoke.choose_previous_day("Data do fato, se aconteceu", retro_initial_date, today)
        if smoke.button_text_after_label("Data do pagamento/recebimento") != retro_initial_label:
            raise SmokeFailure("The payment date did not follow the initial fact date.")
        smoke.tap_text("Salvar movimentação")
        smoke.wait_for("ui-smoke-retroactive")
        if retro_initial_date.strftime("%Y-%m") != today.strftime("%Y-%m"):
            smoke.tap_text("‹")
            smoke.wait_for("ui-smoke-retroactive")
        if not args.retroactive_only:
            smoke.step = "checking movement filter draft, apply, and clear behavior"
            smoke.tap_text("Filtrar")
            smoke.wait_for("Filtrar movimentações")
            smoke.assert_accessible_target("Aplicar filtros", "android.widget.Button")
            smoke.type_field("Buscar por descrição", "ui-filter-no-match")
            smoke.hide_keyboard()
            smoke.tap_text("Fechar sem aplicar")
            smoke.wait_for("ui-smoke-retroactive")
            smoke.tap_text("Filtrar")
            smoke.type_field("Buscar por descrição", "ui-filter-no-match")
            smoke.hide_keyboard()
            smoke.tap_text("Aplicar filtros")
            smoke.wait_for("Nenhuma movimentação corresponde aos filtros ativos.")
            smoke.tap_text("Filtrar · 1 filtro")
            smoke.tap_text("Limpar")
            smoke.tap_text("Fechar sem aplicar")
            smoke.wait_for("Nenhuma movimentação corresponde aos filtros ativos.")
            smoke.tap_text("Filtrar · 1 filtro")
            smoke.tap_text("Limpar")
            smoke.tap_text("Aplicar filtros")
            smoke.wait_for("ui-smoke-retroactive")
            smoke.wait_for("Filtrar")
            smoke.tap_text("Filtrar")
            smoke.tap_text("Situação · Todas")
            smoke.tap_list_item("Previsões")
            smoke.tap_text("Aplicar filtros")
            smoke.wait_for("Nenhuma movimentação corresponde aos filtros ativos.")
            smoke.tap_text("Filtrar · 1 filtro")
            smoke.tap_text("Situação · Previsões")
            smoke.tap_list_item("Todas")
            smoke.tap_text("Aplicar filtros")
            smoke.wait_for("ui-smoke-retroactive")
            smoke.wait_for("Filtrar")
            smoke.tap_text("Filtrar")
            smoke.tap_text("Tipo de movimento · Todos")
            smoke.tap_list_item("Entradas")
            smoke.tap_text("Aplicar filtros")
            smoke.wait_for("Nenhuma movimentação corresponde aos filtros ativos.")
            smoke.tap_text("Filtrar · 1 filtro")
            smoke.tap_text("Tipo de movimento · Entradas")
            smoke.tap_list_item("Todos")
            smoke.tap_text("Ordem cronológica · Mais recentes primeiro")
            smoke.tap_list_item("Mais antigos primeiro")
            smoke.tap_text("Aplicar filtros")
            smoke.wait_for("ui-smoke-retroactive")
            smoke.wait_for("Filtrar · 1 filtro")
            smoke.tap_text("Filtrar · 1 filtro")
            smoke.tap_text("Ordem cronológica · Mais antigos primeiro")
            smoke.tap_list_item("Mais recentes primeiro")
            smoke.tap_text("Aplicar filtros")
            smoke.wait_for("ui-smoke-retroactive")
            smoke.wait_for("Filtrar")
            smoke.step = "checking inclusive date-range movement filtering"
            selected_month = retro_initial_date.strftime("%Y-%m")
            month_start = retro_initial_date.replace(day=1)
            month_end = (month_start + dt.timedelta(days=32)).replace(day=1) - dt.timedelta(days=1)
            month_start_label = month_start.strftime("%d/%m/%Y")
            month_end_label = month_end.strftime("%d/%m/%Y")
            smoke.tap_text("Filtrar")
            smoke.tap_text(f"Mês da lista · {selected_month}")
            smoke.tap_list_item("Intervalo de datas")
            smoke.tap_text(f"De · {month_start_label}")
            smoke.select_day(retro_initial_date, month_start)
            smoke.tap_text("Aplicar filtros")
            smoke.wait_for("ui-smoke-retroactive")
            if retro_initial_date < month_end:
                no_match_date = retro_initial_date + dt.timedelta(days=1)
                no_match_label = no_match_date.strftime("%d/%m/%Y")
                smoke.tap_text("Filtrar · 1 filtro")
                smoke.tap_text(f"De · {retro_initial_label}")
                smoke.select_day(no_match_date, retro_initial_date)
                smoke.tap_text("Aplicar filtros")
                smoke.wait_for("Nenhuma movimentação neste intervalo.")
                smoke.tap_text("Filtrar · 1 filtro")
                smoke.tap_text(f"Intervalo da lista · {no_match_label} a {month_end_label}")
                smoke.tap_list_item("Mês selecionado")
                smoke.tap_text("Aplicar filtros")
                smoke.wait_for("ui-smoke-retroactive")
                smoke.wait_for("Filtrar")
            else:
                smoke.tap_text("Filtrar · 1 filtro")
                smoke.tap_text(f"Intervalo da lista · {retro_initial_label} a {month_end_label}")
                smoke.tap_list_item("Mês selecionado")
                smoke.tap_text("Aplicar filtros")
                smoke.wait_for("ui-smoke-retroactive")
                smoke.wait_for("Filtrar")

            smoke.step = "checking advanced movement metadata filters"
            for selector, chosen, selected_button, all_choice, all_button in [
                ("Conta · Todas", "Sem conta", "Conta · Sem conta", "Todas", "Conta · Todas"),
                ("Cartão · Todos", "Sem cartão", "Cartão · Sem cartão", "Todos", "Cartão · Todos"),
                ("Categoria · Todas", "Sem categoria", "Categoria · Sem categoria", "Todas", "Categoria · Todas"),
                ("Projeto · Todos", "Sem projeto", "Projeto · Sem projeto", "Todos", "Projeto · Todos"),
                ("Origem · Todas", "Movimento simples", "Origem · Movimento simples", "Todas", "Origem · Todas"),
                ("Classe de evento · Todas", "Externo", "Classe de evento · Externo", "Todas", "Classe de evento · Todas"),
            ]:
                smoke.tap_text("Filtrar")
                smoke.tap_text(selector)
                smoke.tap_list_item(chosen)
                smoke.tap_text("Aplicar filtros")
                smoke.wait_for("ui-smoke-retroactive")
                smoke.wait_for("Filtrar · 1 filtro")
                smoke.tap_text("Filtrar · 1 filtro")
                smoke.tap_text(selected_button)
                smoke.tap_list_item(all_choice)
                smoke.tap_text("Aplicar filtros")
                smoke.wait_for("ui-smoke-retroactive")
                smoke.wait_for("Filtrar")

        smoke.step = "checking initial negative cash and daily minimum"
        smoke.tap_text("Início")
        smoke.wait_for_scrolled("Fechamento · -R$ 12,34", contains=True)
        smoke.wait_for_scrolled(
            f"Menor saldo diário · -R$ 12,34 em {retro_initial_label}",
            contains=True,
        )
        smoke.tap_text("Mov.")

        smoke.step = "editing a saved simple movement retroactively"
        smoke.tap_text("Editar")
        smoke.wait_for("Editar movimentação")
        smoke.replace_field("Descrição", "ui-smoke-retroactive-edited")
        if smoke.value(smoke.field("Descrição")) != "ui-smoke-retroactive-edited":
            raise SmokeFailure("The retroactive description edit was not entered in its field.")
        smoke.hide_keyboard()
        smoke.replace_field("Valor em reais", "19,99")
        if smoke.value(smoke.field("Valor em reais")) != "19,99":
            raise SmokeFailure("The retroactive amount edit was not entered in its field.")
        smoke.hide_keyboard()
        smoke.choose_previous_day("Data do fato, se aconteceu", retro_fact_date, retro_initial_date)
        if smoke.button_text_after_label("Data do pagamento/recebimento") != retro_fact_label:
            raise SmokeFailure("Editing the fact date did not move the linked payment date.")
        smoke.step = "setting a distinct retroactive payment date"
        smoke.choose_previous_day("Data do pagamento/recebimento", retro_payment_date, retro_fact_date)
        if smoke.button_text_after_label("Data do pagamento/recebimento") != retro_payment_label:
            raise SmokeFailure("The manually selected retroactive payment date was not retained.")
        smoke.tap_text("Salvar movimentação")
        smoke.wait_for("ui-smoke-retroactive-edited")
        smoke.wait_for("R$ 19,99", contains=True)
        rows, _ = smoke.nodes()
        retro_line = next(
            (smoke.value(node) for node in rows if "Fato:" in smoke.value(node) and "Caixa:" in smoke.value(node)),
            "",
        )
        if retro_fact_label not in retro_line or retro_payment_label not in retro_line:
            raise SmokeFailure("The saved retroactive movement did not preserve its separate fact and payment dates.")
        smoke.step = "checking retroactive negative cash recalculation"
        smoke.tap_text("Início")
        smoke.wait_for_scrolled("Fechamento · -R$ 19,99", contains=True)
        smoke.wait_for_scrolled(
            f"Menor saldo diário · -R$ 19,99 em {retro_payment_label}",
            contains=True,
        )
        smoke.tap_text("Mov.")

        if args.retroactive_only:
            smoke.step = "checking retroactive edit persistence after process restart"
            smoke.command("shell", "am", "force-stop", PACKAGE)
            smoke.command("shell", "am", "start", "-n", ACTIVITY)
            smoke.wait_for("Desbloquear cofre", timeout=90)
            smoke.type_field("Senha local", password, password=True)
            smoke.hide_keyboard()
            smoke.tap_text("Desbloquear com senha")
            smoke.wait_for("Início", timeout=120)
            smoke.wait_for_scrolled("Fechamento · -R$ 19,99", contains=True)
            smoke.wait_for_scrolled(
                f"Menor saldo diário · -R$ 19,99 em {retro_payment_label}",
                contains=True,
            )
            smoke.tap_text("Mov.")
            if (retro_payment_date.year, retro_payment_date.month) != (today.year, today.month):
                smoke.tap_text("‹")
            smoke.wait_for_scrolled("ui-smoke-retroactive-edited")
            smoke.wait_for("R$ 19,99", contains=True)
            rows, _ = smoke.nodes()
            if not any(
                retro_fact_label in smoke.value(node) and retro_payment_label in smoke.value(node)
                for node in rows
            ):
                raise SmokeFailure("The edited retroactive dates did not persist after process restart.")

            smoke.step = "checking book opening month after a retroactive event"
            smoke.tap_text("Nova movimentação", contains=True)
            smoke.wait_for("Nova movimentação")
            smoke.type_field("Descrição", "ui-smoke-opening-month")
            smoke.type_field("Valor em reais", "0,01")
            smoke.hide_keyboard()
            prior_month_date = month_at_offset(today, -1).replace(day=1)
            prior_month_label = prior_month_date.strftime("%d/%m/%Y")
            smoke.choose_previous_day("Data do fato, se aconteceu", prior_month_date, today)
            if smoke.button_text_after_label("Data do pagamento/recebimento") != prior_month_label:
                raise SmokeFailure("The payment date did not follow the retroactive fact date in the prior month.")
            smoke.tap_text("Salvar movimentação")
            smoke.tap_text("Início")
            expected_opening_label = f"Livro iniciado em {prior_month_date.strftime('%Y-%m')}"
            smoke.wait_for(expected_opening_label)

            smoke.step = "checking book opening month after reopening the vault"
            smoke.command("shell", "am", "force-stop", PACKAGE)
            smoke.command("shell", "am", "start", "-n", ACTIVITY)
            smoke.wait_for("Desbloquear cofre", timeout=90)
            smoke.type_field("Senha local", password, password=True)
            smoke.hide_keyboard()
            smoke.tap_text("Desbloquear com senha")
            smoke.wait_for("Início", timeout=120)
            smoke.wait_for(expected_opening_label)
            smoke.step = "cleanup of synthetic test profile"
            smoke.command("shell", "am", "force-stop", PACKAGE)
            smoke.shell("pm", "clear", PACKAGE)
            print("AVD_UI_RETROACTIVE_EDIT_PASSED")
            return 0

        smoke.tap_text("Nova movimentação", contains=True)
        smoke.step = "opening movement form"
        smoke.wait_for("Nova movimentação")
        smoke.type_field("Descrição", "ui-smoke-recurring")
        smoke.type_field("Valor em reais", "12,34")
        smoke.hide_keyboard()
        smoke.step = "selecting fact date with the native calendar"
        smoke.choose_previous_day("Data do fato, se aconteceu", fact_date, today)
        if smoke.button_text_after_label("Data do fato, se aconteceu") != fact_label:
            raise SmokeFailure("The selected fact date did not appear in the form.")
        if smoke.button_text_after_label("Data do pagamento/recebimento") != fact_label:
            raise SmokeFailure("The payment date did not follow the edited fact date.")
        smoke.step = "overriding payment date with the native calendar"
        smoke.choose_previous_day("Data do pagamento/recebimento", payment_date, fact_date)
        if smoke.button_text_after_label("Data do pagamento/recebimento") != payment_label:
            raise SmokeFailure("The manual payment date was not retained.")
        smoke.step = "selecting monthly recurrence"
        smoke.tap_text("Mensal")
        first_series_month = month_at_offset(fact_date, 1)
        initial_end_month = max(month_at_offset(today, 1), first_series_month)
        final_series_month = month_at_offset(fact_date, 35)
        smoke.step = "opening recurrence end-date picker"
        smoke.tap_text("Repetir mensalmente até", contains=True)
        smoke.wait_for("OK")
        month_steps = month_distance(initial_end_month, final_series_month)
        smoke.step = "selecting recurrence end month"
        compact_picker = smoke.advance_month_picker(month_steps)
        # The compact DatePicker keeps the day spinner at its initial value (1);
        # calendar mode needs a day tap because its month heading is not exposed.
        smoke.step = "committing recurrence end month"
        if not compact_picker:
            smoke.tap_text("1")
        smoke.tap_text("OK")
        final_month_label = f"Repetir mensalmente até {MONTH_NAMES_PT_BR[final_series_month.month - 1]} {final_series_month.year}"
        smoke.wait_for(final_month_label)
        smoke.tap_text("Salvar movimentação")
        smoke.step = "finding saved movement"
        smoke.wait_for_scrolled("ui-smoke-recurring")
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
        # The series' initial realized expense adds R$ 12,34 to the prior
        # retroactive R$ 19,99 outflow, so the combined current-month balance
        # after restart must be -R$ 32,33 on the series' cash date.
        smoke.wait_for_scrolled("Fechamento · -R$ 32,33", contains=True)
        smoke.wait_for_scrolled(
            f"Menor saldo diário · -R$ 32,33 em {payment_label}",
            contains=True,
        )
        smoke.step = "opening movements after unlock"
        smoke.tap_text("Mov.")
        smoke.step = "finding original movement after unlock"
        if fact_date.month != today.month or fact_date.year != today.year:
            smoke.tap_text("‹")
        smoke.wait_for_scrolled("ui-smoke-recurring")
        rows, _ = smoke.nodes()
        date_line = next((smoke.value(node) for node in rows if "Fato:" in smoke.value(node) and "Caixa:" in smoke.value(node)), "")
        if fact_label not in date_line or payment_label not in date_line:
            raise SmokeFailure("Restarted movement did not preserve the distinct fact and payment dates.")
        smoke.wait_for_scrolled("ui-smoke-retroactive-edited")
        smoke.wait_for_scrolled("R$ 19,99", contains=True)
        retro_date_fragment = (
            f"Fato: {retro_fact_label} · Previsto: — · Caixa: {retro_payment_label}"
        )
        smoke.wait_for_scrolled(retro_date_fragment, contains=True)
        rows, _ = smoke.nodes()
        if not any(retro_date_fragment in smoke.value(node) for node in rows):
            raise SmokeFailure("The edited retroactive fact and payment dates did not persist after process restart.")
        smoke.step = "opening next month forecast"
        smoke.tap_text("›")
        smoke.wait_for_scrolled("ui-smoke-recurring")
        smoke.step = "opening recurring occurrence actions"
        smoke.tap_text("Ações da série")
        smoke.wait_for_scrolled("Cancelar todas as pendentes conhecidas")
        smoke.tap_list_item("Pular somente esta ocorrência")
        smoke.wait_for("Pular esta ocorrência?")
        smoke.tap_text("Pular somente esta ocorrência")
        smoke.wait_for("Somente esta previsão foi pulada.")
        smoke.wait_for_scrolled("Nenhuma movimentação neste mês.")
        smoke.tap_text("‹")
        smoke.wait_for_scrolled("ui-smoke-recurring")
        smoke.tap_text("›")
        smoke.wait_for_scrolled("Nenhuma movimentação neste mês.")
        smoke.step = "verifying a later monthly occurrence survived the skip"
        smoke.tap_text("›")
        smoke.wait_for_scrolled("ui-smoke-recurring")
        smoke.tap_repeated("›", 33, interval=0.2)
        smoke.step = "verifying the 36th inclusive occurrence"
        smoke.wait_for_scrolled("ui-smoke-recurring")
        smoke.tap_text("›")
        smoke.step = "verifying recurrence ends after 36 months"
        smoke.wait_for_scrolled("Nenhuma movimentação neste mês.")

        smoke.step = "returning to the second future occurrence for the future-scope action"
        smoke.tap_repeated("‹", 34, interval=0.15)
        smoke.wait_for_scrolled("ui-smoke-recurring")
        smoke.tap_text("Ações da série")
        smoke.wait_for_scrolled("Cancelar esta e as próximas (34)")
        smoke.tap_list_item("Cancelar esta e as próximas (34)")
        smoke.wait_for("Cancelar esta e as próximas?")
        smoke.wait_for("Ocorrências selecionadas: 34 previsão(ões) e 0 compromisso(s).", contains=True)
        smoke.tap_text("Confirmar cancelamento")
        smoke.wait_for("A série foi encerrada a partir da ocorrência escolhida; o histórico foi preservado.")
        smoke.wait_for_scrolled("Nenhuma movimentação neste mês.")

        smoke.step = "checking that the original fact survived the future-scope cancellation"
        smoke.tap_repeated("‹", 2, interval=0.15)
        smoke.wait_for_scrolled("ui-smoke-recurring")
        rows, _ = smoke.nodes()
        date_line = next((smoke.value(node) for node in rows if "Fato:" in smoke.value(node) and "Caixa:" in smoke.value(node)), "")
        if fact_label not in date_line or payment_label not in date_line:
            raise SmokeFailure("Cancelling this and following occurrences changed the original fact or payment date.")
        smoke.tap_text("›")
        smoke.wait_for_scrolled("Nenhuma movimentação neste mês.")
        smoke.tap_text("›")
        smoke.wait_for_scrolled("Nenhuma movimentação neste mês.")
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
            if smoke is not None:
                try:
                    smoke.hide_keyboard()
                except Exception:
                    pass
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
