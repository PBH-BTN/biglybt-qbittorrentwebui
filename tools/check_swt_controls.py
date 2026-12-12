"""Interact with tools/SwtFixture.java only. Run from the repository root (Pillow)."""

import argparse
import json
import os
import time
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from io import BytesIO
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request

from PIL import Image

from check_swt_views import Client, ORIGIN, PORT, ROOT


def wait_for(read, reason):
    until = time.monotonic() + 5
    while time.monotonic() < until:
        result = read()
        if result:
            return result
        time.sleep(.12)
    raise AssertionError(reason)


class Controls:
    def __init__(self, legacy):
        if ROOT.name != "swt":
            raise RuntimeError("Expected .verification/swt")
        self.client = Client(ROOT, PORT)
        self.legacy = legacy
        self.run = os.urandom(6).hex()
        self.output = ROOT / "control-checks" / self.run
        self.output.mkdir(parents=True)
        self.report = {"run": self.run, "legacy": legacy, "frames": [], "calls": []}
        self.seq = self.frame = 0

    def call(self, action, /, expected=200, **params):
        route = action if "/" in action else "desktop/" + action
        url = ORIGIN + "/api/biglybt/v1/" + route
        data = urlencode(params)
        if action in ("status", "windows", "frame", "changes", "navigation/list"):
            body = None
            url += "?" + data
        else:
            body = data.encode()
        try:
            response = self.client.opener.open(Request(url, data=body,
                headers={"Origin": ORIGIN, "Referer": ORIGIN + "/"}), timeout=15)
        except HTTPError as e:
            response = e
        with response:
            raw = response.read()
            self.report["calls"].append([action, params.get("type", params.get("action", "")), response.status])
            assert response.status == expected, (action, params, response.status, raw[:220])
            if expected != 200:
                return None
            if action == "frame":
                assert response.headers.get_content_type() == "image/webp"
                return response.headers, raw
            return json.loads(raw)

    def capture(self, window, name):
        headers, raw = self.call("frame", id=window)
        path = self.output / (name + ".webp")
        path.write_bytes(raw)
        with Image.open(BytesIO(raw)) as im:
            assert im.format == "WEBP"
            assert im.size == (int(headers["X-Width"]), int(headers["X-Height"]))
            rgba = im.convert("RGBA")
            alpha = rgba.getchannel("A").histogram()
            snapshot = {"file": path.name, "frame": int(headers["X-Frame"]),
                        "w": im.width, "h": im.height, "transparent": alpha[0], "opaque": alpha[255]}
            snapshot["pixelHash"] = sha256(rgba.tobytes()).hexdigest()
            if not self.legacy:
                snapshot["paint"] = int(headers["X-Paint"])
            self.report["frames"].append(snapshot)
            assert alpha[255] > 100
            if window == self.main:
                # Client trim (especially the native menu bar) depends on DPI.
                assert 300 <= im.width <= 660 and 130 <= im.height <= 440, im.size
                assert rgba.getpixel((40, 90)) == (0, 0, 255, 255)
                if not self.legacy:
                    snapshot["indicator"] = rgba.getpixel((322, 76))
                self.frame = snapshot["frame"]
        return snapshot

    def send(self, kind, expected=200, **params):
        self.seq += 1
        return self.call("input", expected=expected, type=kind, id=self.main, frame=self.frame,
                         seq=self.seq, **params)

    def click(self, x, y, button=0):
        self.send("down", x=x, y=y, button=button)
        self.send("up", x=x, y=y, button=button)

    def evidence(self, name, expected, action):
        path = ROOT / name
        before = path.stat().st_mtime_ns if path.exists() else -1
        action()
        assert path.exists() and path.stat().st_mtime_ns != before, f"No new {name} notification"
        actual = path.read_text(encoding="utf-8")
        assert actual == expected, (name, actual, expected)
        (self.output / (name + ".txt")).write_text(actual, encoding="utf-8")
        self.report[name] = actual

    def inputs(self):
        initial = self.capture(self.main, "main")
        self.send("move", expected=409, x=32, y=30)
        self.send("focus")
        self.call("input", expected=409, id=self.main, seq=self.seq, frame=self.frame, type="focus")
        self.send("move", expected=400, x=initial["w"], y=initial["h"])
        self.evidence("button", "clicked", lambda: self.click(58, 36))
        self.click(200, 40)
        self.send("keydown", key="a", ctrl="true")
        self.send("keyup", key="a", ctrl="true")
        sample = "中文输入 " + self.run[:4]
        self.evidence("text", sample, lambda: self.send("text", text=sample))
        self.capture(self.main, "typed")
        self.evidence("down", "25,28", lambda: self.click(43, 93, 2))
        entries = self.send("context", x=43, y=93, button=2)["menu"]
        self.report["context"] = entries
        check = next(item for item in entries if item["label"] == "Mark")
        self.evidence("menu", str(not check["checked"]).lower(), lambda: self.send("menu", item=check["id"]))
        self.send("menu", expected=409, item=check["id"])
        self.send("blur")
        self.send("text", expected=409, text="rejected")
        assert (ROOT / "text").read_text(encoding="utf-8") == sample
        print("Verified focus, click, Chinese input, context menu and stale-event rejection", flush=True)

    def configure(self, background):
        old = self.call("status")
        if background != old["background"]:
            args = {"background": str(background).lower(), "revision": old["revision"]}
            result = self.call("configure", **args)
            assert result["background"] == background and result["level"] == old["level"]
            self.call("configure", expected=409, **args)

    def alpha(self):
        for enabled in (False, True):
            self.configure(enabled)
            row = self.capture(self.main, "opaque" if enabled else "transparent")
            if enabled:
                assert row["opaque"] == row["w"] * row["h"]
            else:
                assert row["transparent"] > 100
        print("Verified WebP alpha, opaque background, stale revision rejection", flush=True)

    def command(self, command):
        path = ROOT / "swt-cmd"
        with path.open("x", encoding="utf-8") as f:
            f.write(command)
        wait_for(lambda: not path.exists(), f"Fixture did not consume {command}")

    def repaint(self, child):
        polls = self.report["changes"] = []
        main_frame = self.capture(self.main, "repaint-before")
        child_frame = self.capture(child, "repaint-child-before")
        version = int((ROOT / "painted").read_text())
        self.call("changes", expected=400, since=f"{self.main}:invalid")
        self.call("changes", expected=409, since=f"{self.main}:0")
        self.call("changes", expected=410, since="unknown:1")

        def poll(expected):
            since = f"{self.main}:{main_frame['paint']},{child}:{child_frame['paint']}"
            start = time.monotonic()
            changed = self.call("changes", since=since)
            elapsed = time.monotonic() - start
            polls.append({"since": since, "ids": changed["ids"], "elapsedMs": round(1000 * elapsed)})
            assert changed["ids"] == expected, polls[-1]
            if expected:
                assert .12 <= elapsed < 1.1, ("Paint did not wake the waiting request", polls[-1])
            else:
                assert .95 <= elapsed <= 2.1, ("Expected an idle long poll", polls[-1])

        def redraw():
            # Leave time for the long poll to enter its wait. This command
            # uses the fixture's SWT thread and does not request a WebP.
            time.sleep(.18)
            self.command("repaint")

        poll([])
        with ThreadPoolExecutor(max_workers=1) as pool:
            for step in (1, 2):
                task = pool.submit(redraw)
                poll([self.main])
                task.result(timeout=5)
                version += 1
                # SWT's display filter may wake us before the widget's own
                # listener finishes recording that it drew this version.
                wait_for(lambda: (ROOT / "painted").read_text().strip() == str(version),
                         f"No SWT.Paint callback for redraw {version}")
                next_main = self.capture(self.main, f"repaint-{step}")
                next_child = self.capture(child, f"repaint-child-{step}")
                assert next_main["paint"] > main_frame["paint"]
                assert next_main["pixelHash"] != main_frame["pixelHash"]
                color = (255, 0, 0, 255) if version & 1 else (0, 0, 255, 255)
                assert next_main["indicator"] == color
                assert next_child["paint"] == child_frame["paint"]
                assert next_child["pixelHash"] == child_frame["pixelHash"]
                main_frame, child_frame = next_main, next_child
        # Printing the same content must not manufacture another paint.
        repeat = self.capture(self.main, "repaint-repeat")
        assert repeat["paint"] == main_frame["paint"] and repeat["pixelHash"] == main_frame["pixelHash"]
        poll([])
        print("Verified real SWT repaint wakeups, child isolation and no print feedback loop", flush=True)

    def navigation(self):
        before = self.call("navigation/list")
        assert before["native"]
        assert all(item["label"] not in ("New view", "Live status") for item in before["items"])
        self.command("add")
        try:
            added = self.call("navigation/list", version=before["version"])
            assert not added["full"]
            view = next(item for item in added["items"] if item["label"] == "New view" and item["zone"] == "tree")
            status = next(item for item in added["items"] if item["label"] == "Live status" and item["zone"] == "status")
            assert {view["id"], status["id"]} <= set(added["order"])
        finally:
            self.command("remove")
        removed = self.call("navigation/list", version=added["version"])
        assert {view["id"], status["id"]}.isdisjoint(removed["order"])
        self.call("open", expected=409, scope="navigation", id=view["id"])
        self.report["navigation"] = {"before": before, "added": added, "removed": removed}
        print("Verified live navigation and status addition/removal", flush=True)

    def menu(self, main):
        group = next(item for item in main["menus"] if item["label"] == "Fixture")
        params = {"id": self.main, "action": "menu", "menuId": group["id"]}
        assert group["enabled"]
        snapshots = []
        for _ in range(2):
            entries = self.call("window", **params)["menu"]
            snapshots.append(entries)
            assert entries[0]["label"].startswith("Dynamic ") and entries[0]["enabled"]
            assert not entries[1]["enabled"] and "id" not in entries[1]
        assert snapshots[0][0]["label"] != snapshots[1][0]["label"]
        self.report["menus"] = snapshots
        selected = snapshots[-1][0]
        self.evidence("top-menu", selected["label"],
                      lambda: self.call("window", **params, choice=selected["id"]))
        self.call("window", expected=409, **params, choice=selected["id"])
        print("Verified dynamic menu, disabled item and single-use actions", flush=True)

    def windows(self):
        rows = self.call("windows")
        assert all(row["title"] != "Unrelated window" for row in rows)
        return {row["id"]: row for row in rows}

    def temporary(self, command, title):
        prior = self.windows()
        self.command(command)
        return wait_for(lambda: next((row for key, row in self.windows().items()
                        if key not in prior and row["title"] == title), None), title)

    def window_actions(self):
        child = self.temporary("child", "New child")
        target = child["id"]
        history = [child]
        self.report["temporary"] = history
        try:
            assert child["parent"] == self.main and not child["main"]
            self.capture(target, "new-child")
            for action, values, check in (
                ("resize", {"width": 510, "height": 320}, lambda row: (row["width"], row["height"]) == (510, 320)),
                ("move", {"x": 68, "y": 96}, lambda row: (row["x"], row["y"]) != (child["x"], child["y"])),
                ("minimize", {}, lambda row: row["minimized"]),
                ("restore", {}, lambda row: not row["minimized"]),
                ("maximize", {}, lambda row: row["maximized"]),
                ("restore", {}, lambda row: not row["maximized"]),
                ("activate", {}, lambda row: row["active"] and not row["minimized"]),
            ):
                self.call("window", id=target, action=action, **values)
                row = wait_for(lambda: (row if check(row := self.windows()[target]) else None), action)
                history.append({"action": action, **row})
            resized = self.capture(target, "resized")
            assert resized["w"] > 420 and resized["h"] > 240
        finally:
            self.call("window", id=target, action="close")
        assert target not in self.windows()
        self.call("frame", expected=410, id=target)
        self.call("window", expected=409, id=self.main, action="close")
        print("Verified window ownership, resize, move, minimize, maximize, restore, activate and close", flush=True)

    def modal(self):
        modal = self.temporary("modal", "Fixture modal")
        try:
            rows = self.windows()
            self.report["modal"] = list(rows.values())
            assert modal["modal"] and modal["parent"] == self.main and not modal["blocked"]
            assert rows[self.main]["blocked"]
            self.call("window", expected=409, id=self.main, action="activate")
            self.send("focus", expected=409)
            self.capture(modal["id"], "modal")
        finally:
            self.call("window", id=modal["id"], action="close")
        assert not self.windows()[self.main]["blocked"]
        print("Verified modal blocking and unblocking", flush=True)

    def execute(self):
        status = self.call("status")
        assert status["control"] and status["available"] and not status["busy"]
        rows = self.windows()
        self.report["initial"] = list(rows.values())
        main = next(row for row in rows.values() if row["main"])
        assert main["title"] == "Isolated BiglyBT" and main["parent"] == ""
        self.main = main["id"]
        child = next(row for row in rows.values() if row["title"] == "Existing child")
        assert child["parent"] == self.main
        self.call("window", expected=403, id=self.main, action="activate")
        assert self.call("acquire")["owned"]
        try:
            self.capture(child["id"], "existing-child")
            if not self.legacy:
                self.repaint(child["id"])
            self.inputs()
            self.alpha()
            self.configure(status["background"])
            self.navigation()
            self.window_actions()
            if not self.legacy:
                self.menu(main)
                self.modal()
            self.report["passed"] = True
        finally:
            try:
                self.configure(status["background"])
            finally:
                self.call("release")
                final = self.call("status")
                assert not final["owned"] and final["background"] == status["background"]
                self.report["restored"] = True
                data = json.dumps(self.report, indent=2, ensure_ascii=False)
                (self.output / "report.json").write_text(data, encoding="utf-8")
                (ROOT / "controls-report.json").write_text(data, encoding="utf-8")
                print("Report", self.output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--legacy", action="store_true", help="Old fixture without a top menu or modal")
    Controls(parser.parse_args().legacy).execute()
