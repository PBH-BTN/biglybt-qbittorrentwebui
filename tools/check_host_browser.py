"""Headless browser regression for the isolated Host.java instance on 29834."""
import json
import os
import socketserver
import struct
import sys
import threading
from pathlib import Path
from urllib.parse import parse_qs

from playwright.sync_api import sync_playwright
from test_torrents import Client, FixtureServer, Seed, ThreadingHTTPServer, fixture


ROOT = Path(".verification/browser").resolve()
PORT = 29834
INVOKE = "/api/biglybt/v1/menus/invoke"


def run(page, c, tid, token, folder, seed):
    errors, actions = [], []
    page.set_default_timeout(12000)
    page.on("pageerror", lambda e: errors.append(e.stack))
    page.on("dialog", lambda d: (errors.append(d.message), d.dismiss()))
    page.on("response", lambda r: errors.append((r.status, r.url)) if r.status >= 400 else None)
    page.on("request", lambda r: actions.append(parse_qs(r.post_data)) if r.url.endswith(INVOKE) else None)
    page.goto(f"http://127.0.0.1:{PORT}/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    page.wait_for_selector("#biglybtMenu")
    task = page.locator("#torrentsTableDiv tbody tr").filter(has_text=token).first
    task.wait_for()

    def menu(label):
        return page.locator(".bb-menu button").filter(has=page.get_by_text(label, exact=True)).last

    def context(scope, target):
        target.click(button="right")
        page.locator(f"[data-bigly-scope={scope}]").hover()
        page.locator(".bb-menu button").first.wait_for()
        page.wait_for_function("getComputedStyle(document.querySelector('.contextMenu.visible')).opacity === '1'")

    def invoke(control, scope):
        with page.expect_response(lambda r: r.url.endswith(INVOKE)) as response:
            control.click()
        reply = response.value
        assert reply.status == 200 and reply.json()["ok"], (reply.status, reply.text())
        data = actions[-1]
        assert data["scope"] == [scope] and (scope == "main" or data["hashes"] == [tid]), data
        print("Invoked", scope, {k: v for k, v in data.items() if k not in ("id", "hashes")})
        return data

    try:
        print("Main menu and modal cancellation")
        page.click("#biglybtMenu")
        menu("Tools").hover()
        page.locator(".bb-menu [data-client=settings]").wait_for()
        page.screenshot(path=ROOT / "menu-main.png")
        menu("Transfers").hover()
        menu("Stop all").click()
        prompt = page.locator(".bb-prompt")
        prompt.get_by_text("Cancel", exact=True).click()
        prompt.wait_for(state="detached")
        assert not actions

        print("Download input, confirmation and server-side path picker")
        context("download", task)
        page.screenshot(path=ROOT / "menu-download.png")
        assert page.locator(".bb-menu button:disabled").filter(has_text="Show in file manager").count() == 1
        menu("Remove from library").click()
        page.keyboard.press("Escape")
        prompt.wait_for(state="detached")
        assert not actions and c.info(tid)["hash"] == tid
        context("download", task)
        menu("Rename display name…").click()
        name = token + " edited"
        prompt.locator("input").fill(name)
        data = invoke(prompt.locator(".bb-primary"), "download")
        assert data["value"] == [name] and "confirmed" not in data
        c.wait(tid, lambda row: row["name"] == name)
        context("download", task)
        menu("Speed limits").hover()
        menu("Upload limit…").click()
        prompt.locator("input").fill("-1")
        prompt.locator(".bb-primary").click()
        assert prompt.is_visible() and len(actions) == 1
        prompt.locator("input").fill("32")
        invoke(prompt.locator(".bb-primary"), "download")
        c.wait(tid, lambda row: row["up_limit"] == 32768)
        context("download", task)
        menu("Change save location…").click()
        assert prompt.locator(".bb-message").inner_text()
        moved = folder / "selected"
        moved.mkdir()
        prompt.locator(".bb-browse").click()
        picker = page.locator(".bb-path-dialog")
        picker.locator('input[type=text]').fill(str(folder))
        picker.locator('input[type=text]').press("Enter")
        picker.get_by_text("selected", exact=True).wait_for()
        picker.locator('input[type=search]').fill("sel")
        page.screenshot(path=ROOT / "menu-path.png")
        picker.get_by_text("selected", exact=True).click()
        picker.locator(".bb-primary").click()
        picker.wait_for(state="detached")
        assert Path(prompt.locator("input").input_value()).resolve() == moved
        data = invoke(prompt.locator(".bb-primary"), "download")
        assert data["confirmed"] == ["true"] and Path(data["value"][0]).resolve() == moved
        c.wait(tid, lambda row: Path(row["save_path"]).resolve() == moved)

        print("File priority menu")
        task.click()
        page.click("#propFilesLink")
        file = page.locator("#torrentFilesTableDiv tbody tr:visible").first
        context("file", file)
        menu("Priority").hover()
        page.screenshot(path=ROOT / "menu-file.png")
        data = invoke(menu("High"), "file")
        assert data["indexes"] == ["0"]
        assert c.call("files", hash=tid, get=True)[0]["priority"] == 6
        print("PIF file menu")
        context("file", file)
        menu("Table plugins · Files").hover()
        menu("Fixture file").click()
        data = invoke(prompt.locator(".bb-primary"), "file")
        assert data["confirmed"] == ["true"] and (ROOT / "file-click").read_text() == "0"

        print("Live loopback peer menu")
        page.click("#propPeersLink")
        c.call("setForceStart", hashes=tid, value="true")
        assert seed.ready.wait(18), c.info(tid)
        peer = page.locator("#torrentPeersTableDiv tbody tr:visible").first
        context("peer", peer)
        page.screenshot(path=ROOT / "menu-peer.png")
        before = menu("Priority connection").get_attribute("aria-checked")
        data = invoke(menu("Priority connection"), "peer")
        assert data["peers"] == [f"127.0.0.1:{seed.server_address[1]}"]
        context("peer", peer)
        assert menu("Priority connection").get_attribute("aria-checked") != before
        menu("Disconnect").click()
        prompt.get_by_text("Cancel", exact=True).click()
        assert len(actions) == 6
        seed.release.set()
        c.wait(tid, lambda row: row["progress"] == 1)
        c.call("stop", hashes=tid)

        print("Dynamic PIF submenu")
        for _ in range(2):
            page.click("#biglybtMenu")
            menu("Plugins").hover()
            menu("Fixture tools").hover()
            initial = menu("Fixture toggle").get_attribute("aria-checked")
            page.screenshot(path=ROOT / "menu-plugin.png")
            menu("Fixture toggle").click()
            data = invoke(prompt.locator(".bb-primary"), "main")
            assert data["confirmed"] == ["true"] and (ROOT / "menu-click").read_text() != initial

        print("Chinese menus")
        c.call("app/setPreferences", json=json.dumps({"locale": "zh_CN"}))
        page.reload()
        task.wait_for()
        page.click("#biglybtMenu")
        menu("工具").hover()
        menu("BiglyBT 设置").wait_for()
        page.screenshot(path=ROOT / "menu-zh.png")
        assert not errors, errors
        print("PASS", len(actions), "menu actions, 3 cancellations and no browser errors")
    except Exception:
        print("Errors", errors, "menus", page.locator(".bb-menu, .bb-notice").all_inner_texts())
        page.screenshot(path=ROOT / "menu-failure.png")
        raise


def main():
    c = Client(ROOT, PORT)
    initial_locale = c.call("app/preferences", get=True)["locale"]
    c.call("app/setPreferences", json=json.dumps({"locale": "en"}))
    token = "browser-" + os.urandom(6).hex()
    folder = ROOT / "downloads" / token
    folder.mkdir()
    with ThreadingHTTPServer(("127.0.0.1", 0), FixtureServer) as server, \
            socketserver.ThreadingTCPServer(("127.0.0.1", 0), Seed) as seed:
        tid, torrent, seed.payload = fixture(token, f"http://127.0.0.1:{server.server_port}")
        seed.daemon_threads = True
        seed.sent = 0
        seed.tid = bytes.fromhex(tid)
        seed.ready, seed.release = threading.Event(), threading.Event()
        server.announced = threading.Event()
        server.peers = b"\x7f\x00\x00\x01" + struct.pack(">H", seed.server_address[1])
        for listener in (server, seed):
            threading.Thread(target=listener.serve_forever, daemon=True).start()
        try:
            c.call("add", files={"fixture.torrent": torrent}, savepath=folder, stopped="true")
            with sync_playwright() as p:
                browser = p.chromium.launch(headless=True)
                try:
                    run(browser.new_page(viewport={"width": 1440, "height": 900}), c, tid, token, folder, seed)
                finally:
                    browser.close()
        finally:
            seed.release.set()
            for listener in (server, seed):
                listener.shutdown()
            c.call("app/setPreferences", json=json.dumps({"locale": initial_locale}))
            for row in c.call("info", hashes=tid, get=True):
                if row["hash"] == tid and Path(row["content_path"]).resolve().is_relative_to(folder):
                    c.call("delete", hashes=tid, deleteFiles="false")
            c.call("auth/logout")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
