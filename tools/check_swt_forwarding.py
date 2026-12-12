"""Verify the global forwarding switch through PIF, HTTP and headless Chromium.

Run from the repository root against tools/start-host.ps1 -Name swt (29836)
with full local authorization. No other test should use the fixture concurrently.
"""
from concurrent.futures import ThreadPoolExecutor
import json
import os
import time
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

from check_navigation import bridge
from check_swt_controls import wait_for
from check_swt_delta import fetch, windows
from check_swt_views import Client, ORIGIN, PORT, ROOT


def native(command):
    """Use Host.java's parameter bridge, including the native Apply action."""
    path, result = ROOT / "cmd", ROOT / "result"
    before = result.stat().st_mtime_ns if result.exists() else -1
    with path.open("x", encoding="utf-8") as f:
        f.write(command)
    wait_for(lambda: not path.exists(), f"No PIF response to {command}")
    if command.startswith("get "):
        return wait_for(lambda: result.exists() and result.stat().st_mtime_ns != before
                        and result.read_text().strip(), f"No PIF value for {command}")


def status(api):
    return api.call("desktop/status", get=True)


def parameters(api, section):
    return api.call("config/parameters", get=True, section=section)["parameters"]


def verify_disabled(api, before, ids, widget, previous):
    off = status(api)
    assert off["available"] and not off["forwarding"] and off["level"] == 0, off
    assert not any(off[key] for key in ("view", "input", "control", "owned", "busy", "controller")), off
    for key in ("maximum", "configuredLevel", "timeout", "background"):
        assert off[key] == before[key], (key, before, off)
    assert native("get desktop.forwarding") == "false"
    assert native("get desktop.mode") == str(before["configuredLevel"])
    api.call("desktop/configure", expected=(409,), revision=before["revision"], forwarding="true")

    main, panel = ids
    for operation, args in (
        ("frame", {"id": main, "base": previous["X-Frame"]}),
        ("frame", {"id": panel}),
        ("views", {"scope": "global"}),
        ("windows", {}),
        ("changes", {"since": main + ":" + previous["X-Paint"]}),
        ("acquire", {}),
        ("open", widget),
        ("input", {"id": main, "frame": previous["X-Frame"], "seq": 1, "type": "focus"}),
        ("window", {"id": main, "action": "menu"}),
        ("close", {"id": panel}),
    ):
        read = operation in {"frame", "views", "windows", "changes"}
        api.call("desktop/" + operation, get=read, expected=(403,), **args)
    assert not status(api)["forwarding"]
    nav = api.call("navigation/list", get=True)
    assert not nav["native"] and any(item["icon"] == "library" for item in nav["items"])
    assert all(p["type"] != "swt" for p in parameters(api, widget["section"]))
    print("PASS permission shutdown, stale configure, SWT endpoint denial, PIF-only navigation and settings")


def tools(page, action):
    page.locator("#biglybtMenu").click()
    expect(page.locator(".bb-menu button").first).to_be_visible()
    if not page.locator(".bb-menu [data-client=desktop]").count():
        # When forwarding is off or control is busy, use the fallback submenu.
        page.locator(".bb-menu button").filter(has=page.get_by_text("Tools", exact=True)).last.hover()
    else:
        expect(page.locator('.bb-menu [data-swt="true"]').filter(has_text="Fixture")).to_be_visible()
    page.locator(f".bb-menu [data-client={action}]").click()


def web_switch(page, enabled, output):
    tools(page, "desktop")
    dialog = page.locator("dialog.bb-access")
    switch = dialog.locator("#biglyAllowForwarding")
    apply = dialog.locator(".bb-primary")
    expect(apply).to_be_enabled()
    expect(switch).to_be_checked(checked=not enabled)
    switch.set_checked(enabled)
    with page.expect_response(lambda r: r.url.endswith("/desktop/configure")) as reply:
        apply.click()
    assert reply.value.status == 200 and reply.value.json()["forwarding"] is enabled
    expect(apply).to_be_enabled()
    page.screenshot(path=output / ("web-on.png" if enabled else "web-off.png"))
    dialog.get_by_text("Close", exact=True).click()
    close = page.locator("#biglybtNotice .bb-x")
    if close.is_visible():
        close.click()
    assert native("get desktop.forwarding") == str(enabled).lower()


def hidden(page):
    expect(page.locator("body.bb-swt-off")).to_have_count(1, timeout=10000)
    expect(page.locator("#biglyDesktop")).to_have_count(0)
    for selector in ("#biglyDesktopTabLink", "#propBiglyLink", ".bb-desk-parents", ".bb-embedded",
                     ".bb-desk-dialog", ".bb-swt-picture", ".bb-swt-input", ".bb-swt-refresh"):
        expect(page.locator(selector + ":visible")).to_have_count(0)
    for selector in ("#desktopHeader", "#desktopFooterWrapper", "#statusFilterList",
                     "#biglyNavigationTree", "#biglyNavigationStatus", "#biglybtMenu"):
        expect(page.locator(selector)).to_be_visible()


def run(page, c, api, initial, output):
    errors, requests = [], []
    page.set_default_timeout(12000)
    page.on("pageerror", lambda e: errors.append(e.stack))
    page.on("request", lambda r: requests.append(urlsplit(r.url).path.rsplit("/", 1)[-1])
            if "/api/biglybt/v1/desktop/" in r.url else None)
    main, _ = windows(c)
    sections = api.call("config/sections", get=True)["sections"]
    section = next(s["id"] for s in sections if s["id"].endswith("/swt.fixture"))
    control = next(p for p in parameters(api, section) if p["type"] == "swt")
    widget = {"scope": "parameter", "section": section, "id": control["id"]}
    panel = api.call("desktop/open", **widget)["id"]
    assert api.call("desktop/views", scope="global", get=True)
    headers = fetch(c, "frame", 200, id=main, base=0)[0]

    page.goto(ORIGIN + "/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    entry = page.locator("#biglyDesktopTabLink")
    entry.click()
    expect(page.locator("#biglyDesktop .bb-swt-picture > :is(img,canvas)").first).to_be_visible()
    wait_for(lambda: status(api)["busy"], "The browser did not acquire control")
    page.screenshot(path=output / "control.png")
    # A waiting read on the independent settings view must lose access too.
    paint = fetch(c, "frame", 200, id=panel)[0]["X-Paint"]
    with ThreadPoolExecutor(max_workers=1) as pool:
        pending = pool.submit(fetch, c, "changes", 403, since=panel + ":" + paint)
        time.sleep(.15)
        assert not pending.done(), "Subscription did not wait"
        native("set desktop.forwarding false")
        elapsed = pending.result(timeout=4)[2]
        print("PASS pending repaint subscription denied on revocation after", elapsed, "ms")
    hidden(page)
    verify_disabled(api, initial, (main, panel), widget, headers)
    page.screenshot(path=output / "after-revocation.png")

    # A clean load must not create any SWT targets or poll the desktop when disabled.
    requests.clear()
    page.reload()
    hidden(page)
    page.click("#completed_filter")
    expect(page.locator("#completed_filter.selectedFilter")).to_be_visible()
    page.click("#all_filter")
    expect(page.locator("#all_filter.selectedFilter")).to_be_visible()
    tools(page, "settings")
    page.fill("#biglybtSectionSearch", "Fixture")
    page.locator('[data-section-id$="/qbt.fixture"]').click()
    native_box = page.locator(".bb-param").filter(has=page.get_by_text("Fixture enabled", exact=True))
    expect(native_box.locator("input")).to_be_enabled()
    expect(page.locator(".bb-embedded:visible")).to_have_count(0)
    page.screenshot(path=output / "pif-while-off.png")
    page.locator("#biglybtSettings > .bb-title .bb-x").click()
    expect(page.locator(".bb-settings")).to_be_hidden()
    page.wait_for_timeout(3000)
    assert not set(requests) - {"status", "release"}, requests
    print("PASS active control exits, disabled cold start, qBittorrent filters and native PIF settings")

    web_switch(page, True, output)
    expect(entry).to_be_visible(timeout=10000)
    on = status(api)
    assert on["control"] and on["level"] == initial["level"] and not on["owned"] and not on["busy"], on
    assert api.call("navigation/list", get=True)["native"]
    for old in (main, panel):
        fetch(c, "frame", 410, id=old)
    fresh, _ = windows(c)
    assert fresh != main
    fetch(c, "frame", 200, id=fresh)
    assert api.call("desktop/acquire")["owned"]
    web_switch(page, False, output)
    hidden(page)
    assert not status(api)["owned"] and not status(api)["forwarding"]
    native("set desktop.forwarding true")
    expect(entry).to_be_visible(timeout=10000)
    fetch(c, "frame", 410, id=fresh)
    tools(page, "settings")
    page.fill("#biglybtSectionSearch", "Fixture")
    page.locator('[data-section-id$="/swt.fixture"]').click()
    expect(page.locator(".bb-embedded .bb-swt-picture > :is(img,canvas)").first).to_be_visible()
    page.screenshot(path=output / "custom-restored.png")
    page.locator("#biglybtSettings > .bb-title .bb-x").click()
    expect(page.locator(".bb-settings")).to_be_hidden()
    assert not errors, errors
    print("PASS WebUI and PIF switches in both directions, expired targets, fresh views and custom settings")


def main():
    assert PORT == 29836 and ROOT.name == "swt"
    c = Client(ROOT, PORT)
    api = bridge(c)
    output = ROOT / "forwarding-checks" / os.urandom(6).hex()
    output.mkdir(parents=True)
    before = status(api)
    language = c.call("app/preferences", get=True)["locale"]
    try:
        assert before["forwarding"] and before["control"] and not before["busy"], before
        assert native("get desktop.forwarding") == "true"
        if language != "en":
            c.call("app/setPreferences", json=json.dumps({"locale": "en"}))
        with sync_playwright() as ctx:
            browser = ctx.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1440, "height": 940})
            try:
                run(page, c, api, before, output)
            except Exception:
                page.screenshot(path=output / "failure.png")
                raise
            finally:
                page.request.post(ORIGIN + "/api/v2/auth/logout", headers={"Origin": ORIGIN})
                browser.close()
    finally:
        try:
            api.call("desktop/release")
            if status(api)["forwarding"] != before["forwarding"]:
                native("set desktop.forwarding " + str(before["forwarding"]).lower())
            if language != "en":
                c.call("app/setPreferences", json=json.dumps({"locale": language}))
            after = status(api)
            for key in ("forwarding", "maximum", "configuredLevel", "level", "timeout", "background"):
                assert before[key] == after[key], (key, before, after)
        finally:
            c.call("auth/logout")
            print("Screenshots", output)


if __name__ == "__main__":
    main()
