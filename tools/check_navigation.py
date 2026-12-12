"""Exercise navigation, shared rates and desktop settings in the isolated headless browser profile."""
from copy import copy
import json
import os
from pathlib import Path
import re
import sys
import threading
import time

from playwright.sync_api import sync_playwright, expect
from test_torrents import Client, FixtureServer, ThreadingHTTPServer, fixture


ROOT = Path(".verification/browser").resolve()
PORT = 29834


def bridge(c):
    api = copy(c)
    api.base = c.base.removesuffix("v2/") + "biglybt/v1/"
    return api


def native(action):
    path = ROOT / "cmd"
    result = ROOT / "result"
    assert not path.exists(), "Another test is using this profile"
    changed = result.stat().st_mtime_ns if result.exists() else -1
    path.write_text(action, encoding="utf-8")
    until = time.monotonic() + 8
    while time.monotonic() < until:
        if not path.exists() and not action.startswith("get "):
            return
        if result.exists() and result.stat().st_mtime_ns != changed and result.read_text().strip():
            return result.read_text().strip()
        time.sleep(.1)
    raise AssertionError(action)


def backend(c):
    api = bridge(c)
    status = api.call("desktop/status", get=True)
    assert status["signedIn"] and not status["available"] and not status["owned"], status
    api.call("desktop/acquire", expected=(403,))
    api.call("desktop/configure", revision=status["revision"], level=4, expected=(403,))
    api.call("desktop/configure", revision=-1, expected=(409,))
    api.call("desktop/configure", revision=status["revision"], timeout=29, expected=(400,))
    api.call("navigation/list", expected=(405,))
    api.call("navigation/invoke", get=True, expected=(405,))
    initial = api.call("navigation/list", get=True)
    assert initial["full"] and not initial["native"]
    assert [i["id"] for i in initial["items"]] == initial["order"]
    assert len(set(initial["order"])) == len(initial["order"])
    assert {"library", "down", "up", "complete", "globe", "network", "ratio", "shield"} <= {
        i["icon"] for i in initial["items"]}
    by_direction = {i["rate"]: i for i in initial["items"] if i.get("rate")}
    assert len(by_direction) == 2
    for row in by_direction.values():
        assert row["unit"] == "B/s" and row["raw"] >= 0 and row["protocol"] >= 0
    diff = api.call("navigation/list", version=initial["version"], get=True)
    assert not diff["full"] and diff["order"] == initial["order"]
    assert all(item["zone"] == "status" for item in diff["items"])
    assert api.call("navigation/list", version="out-of-date", get=True)["full"]
    action = by_direction["up"]["actions"][0]
    assert action["kind"] == "number"
    valid = {"id": by_direction["up"]["id"], "action": action["id"]}
    api.call("navigation/invoke", expected=(409,), id=valid["id"], action="rate.up", value=1)
    api.call("navigation/invoke", expected=(409,), id=by_direction["down"]["id"], action=valid["action"], value=1)
    api.call("navigation/invoke", expected=(400,), **valid, value=-1)
    other = Client(ROOT, PORT)
    try:
        second = bridge(other)
        second.call("navigation/list", get=True)
        second.call("navigation/invoke", expected=(409,), **valid, value=1)
    finally:
        other.call("auth/logout")
    assert int(c.call("transfer/uploadLimit", get=True)) == by_direction["up"]["limit"]
    print("PASS navigation snapshot, delta, invalidation, session isolation and authorization")
    return status


def rates(page, c):
    old = int(c.call("transfer/uploadLimit", get=True))
    new = 53 if old != 53 * 1024 else 47
    button = page.locator("#UpInfos")
    expect(button).to_be_visible()
    expect(page.locator("#DlInfos")).to_be_visible()
    expect(button).to_contain_text("(")
    button.click()
    expect(page.locator("#globalSpeedLimitsPage")).to_be_visible()
    # Mocha shows its window shell before the embedded qBittorrent view has loaded.
    expect(page.locator("#globalSpeedLimitsPage #uploadValue")).to_have_value(re.compile(r".+"))
    page.evaluate("window.qBittorrent.Client.closeWindow(document.getElementById('globalSpeedLimitsPage'))")
    expect(page.locator("#globalSpeedLimitsPage")).not_to_be_visible()
    assert page.locator("#biglyNavigationStatus .bn-rate").count() == 0
    try:
        button.click(button="right")
        popup = page.locator(".bn-menu")
        expect(popup).to_contain_text("qBittorrent speed limits")
        expect(popup).to_contain_text("Automatic upload")
        expect(popup).to_contain_text("Separate seeding limit")
        popup.get_by_text("Upload limit…", exact=True).click()
        prompt = page.locator(".bb-prompt")
        prompt.locator("input").fill(str(new))
        with page.expect_response(lambda r: r.url.endswith("/navigation/invoke")) as sent:
            prompt.locator(".bb-primary").click()
        assert sent.value.status == 200 and sent.value.json()["ok"]
        assert int(c.call("transfer/uploadLimit", get=True)) == new * 1024
        expect(button).to_have_attribute("title", re.compile(rf"\[{new}K"))
        c.call("transfer/setUploadLimit", limit=65 * 1024)
        expect(button).to_have_attribute("title", re.compile(r"\[65K"))
        button.click(button="right")
        popup.get_by_text("Upload limit…", exact=True).click()
        expect(prompt.locator("input")).to_have_value("65")
        page.keyboard.press("Escape")
        assert int(c.call("transfer/uploadLimit", get=True)) == 65 * 1024
    finally:
        c.call("transfer/setUploadLimit", limit=old)
    print("PASS original qBittorrent rate totals and speed dialog, BiglyBT right-click and bidirectional limit changes")


def coexistence(page, original=None):
    """Check identity as well as order so duplicate or cloned controls cannot pass."""
    selectors = ["#Filters_pad", "#statusFilterList", "#categoryFilterList", "#tagFilterList", "#trackerFilterList",
                 "#biglyNavigationTree", "#desktopFooter", "#desktopFooter > table", "#UpInfos", "#DlInfos",
                 "#biglyNavigationStatus", ".bn-tree", ".bn-status"]
    for selector in selectors:
        expect(page.locator(selector)).to_have_count(1)
    assert page.locator("#Filters_pad > .filterWrapper > .filterList, #biglyNavigationTree").evaluate_all(
        "nodes => nodes.map(n => n.id)") == [
            "statusFilterList", "categoryFilterList", "tagFilterList", "trackerFilterList", "biglyNavigationTree"]
    assert page.locator("#desktopFooter > table, #biglyNavigationStatus").evaluate_all(
        "nodes => nodes.map(n => n.id)") == ["", "biglyNavigationStatus"]
    assert page.locator("#desktopFooter > table [id]").evaluate_all("nodes => nodes.map(n => n.id)") == [
        "freeSpaceOnDisk", "externalIPs", "DHTNodes", "connectionStatus", "alternativeSpeedLimits", "DlInfos", "UpInfos"]
    if original is None:
        return page.evaluate_handle("selectors => selectors.map(s => document.querySelector(s))", selectors)
    assert page.evaluate("([before, selectors]) => selectors.every((s, i) => before[i] === document.querySelector(s))",
                         [original, selectors])


def dynamic_counts(page, c):
    """Stopped and incomplete torrents must still contribute to LibraryDL."""
    token = "navigation-" + os.urandom(8).hex()
    folder = ROOT / "downloads" / token
    folder.mkdir()
    side = page.locator("#biglyNavigationTree")
    badge = side.locator(".bn-main").filter(has_text="Downloading").locator(".bn-badge")
    count = int(badge.inner_text())
    with ThreadingHTTPServer(("127.0.0.1", 0), FixtureServer) as server:
        server.announced = threading.Event()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        tid, data, _ = fixture(token, f"http://127.0.0.1:{server.server_port}")
        assert not c.call("info", get=True, hashes=tid)
        try:
            c.call("add", files={"test.torrent": data}, savepath=folder, stopped="true")
            c.wait(tid, lambda d: d["state"] == "stoppedDL")
            expect(badge).to_have_text(str(count + 1))
        finally:
            server.shutdown()
            for row in c.call("info", hashes=tid, get=True):
                if row["hash"] == tid and Path(row["content_path"]).resolve().is_relative_to(folder):
                    c.call("delete", hashes=tid, deleteFiles="false")
    expect(badge).to_have_text(str(count))
    print("PASS stopped incomplete torrent increases and removal decreases the live badge")


def settings(page, c, prior):
    api = bridge(c)
    page.locator("#biglybtMenu").click()
    page.locator(".bb-menu button").filter(has=page.get_by_text("Tools", exact=True)).last.hover()
    page.locator(".bb-menu [data-client=desktop]").click()
    dialog = page.locator(".bb-access")
    expect(dialog).to_contain_text("No SWT interface attached")
    assert dialog.locator("select option:disabled").count() == 3 - prior["maximum"]
    number = dialog.locator("input[type=number]")
    expect(number).to_have_value(str(prior["timeout"]))
    expected = 412 if prior["timeout"] != 412 else 413
    try:
        number.fill(str(expected))
        dialog.locator("#biglyIncludeBackground").click()
        with page.expect_response(lambda r: r.url.endswith("/desktop/configure")) as response:
            dialog.locator(".bb-primary").click()
        assert response.value.status == 200
        assert native("get desktop.timeout") == str(expected)
        assert native("get desktop.background") == str(not prior["background"]).lower()
        number.fill("400")
        native("set desktop.timeout 501")
        expect(dialog.locator(".bb-error")).to_contain_text("Settings have changed", timeout=8000)
        expect(dialog.locator(".bb-primary")).to_be_disabled()
        dialog.get_by_text("Reload", exact=True).click()
        expect(number).to_have_value("501")
        assert api.call("desktop/status", get=True)["timeout"] == 501
        page.screenshot(path=ROOT / "navigation-access.png")
    finally:
        latest = api.call("desktop/status", get=True)
        api.call("desktop/configure", revision=latest["revision"], timeout=prior["timeout"],
                 background=str(prior["background"]).lower(), level=prior["level"])
    dialog.get_by_text("Close", exact=True).click()
    toast = page.locator("#biglybtNotice .bb-x")
    if toast.is_visible():
        toast.click()
    print("PASS desktop access limits, native mirroring, concurrent edit conflict and reload")


def control_page(page, original):
    # The full window is the only control surface here. WebUI elements must remain
    # in their original DOM locations while hidden, ready to resume after exit.
    page.click("#biglyDesktopTabLink")
    desktop = page.locator("#biglyDesktop")
    expect(desktop).to_be_visible()
    expect(desktop.locator(".bb-desk-exit")).to_be_visible()
    expect(desktop.locator("#Filters_pad,#desktopFooter,.bn-tree,.bn-status")).to_have_count(0)
    coexistence(page, original)
    for selector in ("#desktopHeader", "#desktopNavbar", "#mochaToolbar", "#mainWindowTabsList",
                     "#Filters_pad", "#desktopFooterWrapper", "#biglyNavigationTree", "#biglyNavigationStatus"):
        expect(page.locator(selector)).to_be_hidden()
    assert page.locator("#Filters_pad").evaluate("node => !!node.closest('#filtersColumn')")
    assert page.locator("#desktopFooter").evaluate("node => node.parentElement.id === 'desktopFooterWrapper'")
    expect(page.locator(".bn-menu")).to_have_count(0)
    return desktop


def exit_control(page, desktop, original):
    with page.expect_response(lambda r: "/navigation/list?" in r.url) as response:
        desktop.locator(".bb-desk-exit").click()
    assert response.value.ok
    expect(desktop).to_have_count(0)
    coexistence(page, original)
    for selector in ("#desktopHeader", "#desktopFooterWrapper", "#biglyNavigationTree", "#biglyNavigationStatus"):
        expect(page.locator(selector)).to_be_visible()
    expect(page.locator("#completed_filter")).to_have_class("statusesFilterContextMenuTarget selectedFilter")


def browser_checks(page, c, before):
    errors = []
    page.set_default_timeout(9000)
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.on("response", lambda r: errors.append((r.status, r.url)) if r.status >= 400 else None)
    page.goto(f"http://127.0.0.1:{PORT}/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    tree = page.locator("#biglyNavigationTree")
    expect(tree.locator(".bn-main")).to_have_count(6)
    expect(tree.locator(".bn-main").first).to_be_visible()
    assert page.locator("#biglyNavigationStatus .bn-chip").count() == 4
    assert not page.locator(".bn-tree canvas,.bn-status canvas,.bn-tree img[src*=frame],.bn-status img[src*=frame]").count()
    expect(page.locator("#statusFilterList")).to_be_visible()
    heading = tree.locator(".bn-main").first
    heading.press("ArrowLeft")
    expect(tree.get_by_text("Library", exact=True)).not_to_be_visible()
    page.reload()
    expect(tree.locator(".bn-main")).to_have_count(3)
    heading.press("ArrowRight")
    expect(tree.get_by_text("Library", exact=True)).to_be_visible()
    tree.get_by_text("Completed", exact=True).click()
    expect(page.locator("#completed_filter")).to_have_class("statusesFilterContextMenuTarget selectedFilter")
    tree.get_by_text("Library", exact=True).click()
    assert "selectedFilter" in page.locator("#all_filter").get_attribute("class")
    tree.get_by_text("Settings", exact=True).click()
    expect(page.locator(".bb-settings")).to_be_visible()
    page.keyboard.press("Escape")
    expect(page.locator(".bb-settings")).not_to_be_visible()
    page.set_viewport_size({"width": 1440, "height": 1280})
    page.locator("#statusFilterList").scroll_into_view_if_needed()
    original = coexistence(page)
    page.screenshot(path=ROOT / "navigation.png")
    print("PASS transfer sidebar, keyboard fold persistence, qBittorrent filters and native settings link")
    dynamic_counts(page, c)
    rates(page, c)
    settings(page, c, before)
    page.set_viewport_size({"width": 520, "height": 680})
    coexistence(page, original)
    overflow = page.locator("#biglyNavigationStatus .bn-more")
    expect(overflow).to_be_visible()
    overflow.click()
    expect(page.locator(".bn-menu")).to_be_visible()
    page.screenshot(path=ROOT / "navigation-small.png")
    page.keyboard.press("Escape")
    page.set_viewport_size({"width": 1440, "height": 1280})
    page.locator("#completed_filter").click()
    desktop = control_page(page, original)
    page.screenshot(path=ROOT / "navigation-control.png")
    exit_control(page, desktop, original)
    page.locator("#all_filter").click(button="right")
    expect(page.locator("#statusesFilterMenu.visible")).to_be_visible()
    # The original context menu covers adjacent filters until an outside click.
    page.mouse.click(600, 350)
    expect(page.locator("#statusesFilterMenu")).to_be_hidden()
    page.locator("#completed_filter").click()
    page.set_viewport_size({"width": 650, "height": 730})
    desktop = control_page(page, original)
    page.screenshot(path=ROOT / "navigation-control-small.png")
    exit_control(page, desktop, original)
    page.set_viewport_size({"width": 1440, "height": 1280})
    page.locator("#all_filter").click()
    original.dispose()
    expect(page.locator("#desktopFooterWrapper")).to_be_visible()
    c.call("app/setPreferences", json=json.dumps({"locale": "zh_CN"}))
    page.reload()
    expect(tree.get_by_text("媒体库", exact=True)).to_be_visible()
    expect(tree.get_by_text("下载中", exact=True)).to_be_visible()
    expect(page.locator("#UpInfos")).to_contain_text("(")
    expect(page.locator("#categoryFilterList > li").first).to_be_visible()
    expect(page.locator("#trackerFilterList > li").first).to_be_visible()
    page.screenshot(path=ROOT / "navigation-zh.png")
    assert not errors, errors
    print("PASS original DOM identity, control-only workspace, restored filters, status and menus, narrow layout, Chinese")


def main():
    c = Client(ROOT, PORT)
    initial = c.call("app/preferences", get=True)["locale"]
    try:
        c.call("app/setPreferences", json=json.dumps({"locale": "en"}))
        before = backend(c)
        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1440, "height": 900})
            try:
                browser_checks(page, c, before)
            except Exception:
                page.screenshot(path=ROOT / "navigation-failure.png")
                raise
            finally:
                browser.close()
    finally:
        c.call("app/setPreferences", json=json.dumps({"locale": initial}))
        c.call("auth/logout")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
