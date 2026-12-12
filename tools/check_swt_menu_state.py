"""Check an open SWT menu via unmodified Chromium on the 29836 fixture."""

import json
import os
import time
from urllib.parse import parse_qsl, urlsplit

from playwright.sync_api import expect, sync_playwright

from check_swt_controls import wait_for
from check_swt_views import ORIGIN, PORT, ROOT


def modified(path):
    return path.stat().st_mtime_ns if path.exists() else None


def switch(blocked):
    command = "menu-block" if blocked else "menu-reset"
    state = ROOT / "live-state"
    before = modified(state)
    with (ROOT / "swt-cmd").open("x", encoding="utf-8") as stream:
        stream.write(command)
    wait_for(lambda: modified(state) != before and state.read_text() == command, "No menu state update")


def menu_request(response):
    return (urlsplit(response.url).path.endswith("/desktop/window")
            and dict(parse_qsl(response.request.post_data or "")).get("action") == "menu")


def run(page, output):
    errors, updates = [], []
    page.on("pageerror", lambda e: errors.append(e.stack))
    page.on("response", lambda r: updates.append(r) if urlsplit(r.url).path.endswith("/desktop/menu")
            and r.status == 200 else None)
    page.set_default_timeout(11000)
    page.goto(ORIGIN + "/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    page.click("#biglyDesktopTabLink")
    group = page.locator(".bb-win-menubar button").filter(has_text="Fixture")
    popup = page.locator(".bb-desk-menu")
    action = popup.locator("button").filter(has_text="Live action")
    check = popup.locator("button").filter(has_text="Live check")
    first = popup.locator("button").filter(has_text="Live first")
    second = popup.locator("button").filter(has_text="Live second")
    expect(group).to_be_enabled()
    expect(group.locator("img")).to_be_visible()

    def open_menu():
        with page.expect_response(menu_request) as opened:
            group.click()
        response = opened.value
        assert response.status == 200
        payload = response.json()
        items = payload["menu"]
        assert items[0]["label"].startswith("Dynamic ") and items[0]["enabled"]
        assert items[1]["label"] == "Unavailable" and not items[1]["enabled"] and "id" not in items[1]
        expect(popup.locator("button").nth(1)).to_be_disabled()
        expect(check).to_have_attribute("role", "menuitemcheckbox")
        for option in (first, second):
            expect(option).to_have_attribute("role", "menuitemradio")
        return dict(parse_qsl(response.request.post_data)), items

    def verify(blocked):
        if blocked:
            expect(action).to_be_disabled(timeout=1800)
        else:
            expect(action).to_be_enabled(timeout=1800)
        for control, expected in ((check, blocked), (first, not blocked), (second, blocked)):
            expect(control).to_have_attribute("aria-checked", str(expected).lower())
        icon = action.locator("img")
        expect(icon).to_be_visible()
        color = icon.evaluate("""async image => {
            await image.decode();
            const ctx = document.createElement("canvas").getContext("2d");
            ctx.drawImage(image, 0, 0);
            return [image.naturalWidth, image.naturalHeight, ...ctx.getImageData(8,8,1,1).data];
        }""")
        assert color == ([16, 16, 255, 0, 0, 255] if blocked else [16, 16, 0, 0, 255, 255]), color

    params, initial = open_menu()
    verify(False)
    page.screenshot(path=output / "enabled.png")
    timings = []
    for blocked in (True, False, True):
        count = len(updates)
        start = time.monotonic()
        switch(blocked)
        page.wait_for_function("""blocked => [...document.querySelectorAll('.bb-desk-menu button')]
            .some(item => item.textContent.includes('Live action') && item.disabled === blocked)""",
            arg=blocked, polling=16, timeout=1500)
        verify(blocked)
        elapsed = round((time.monotonic() - start) * 1000, 1)
        timings.append(elapsed)
        assert elapsed < 1500 and len(updates) > count, timings
        changed = [r.json().get("menu") for r in updates[count:]]
        refreshed = next(m for m in reversed(changed) if m)
        assert refreshed[0]["label"] == initial[0]["label"], "A refresh fired another SWT.Show"
        assert refreshed[2]["key"] == initial[2]["key"]
        assert refreshed[2]["enabled"] != blocked and ("id" in refreshed[2]) != blocked
    with page.expect_response(lambda r: urlsplit(r.url).path.endswith("/desktop/menu"), timeout=1500) as idle:
        page.screenshot(path=output / "disabled.png")
    assert idle.value.status == 200 and "menu" not in idle.value.json()
    print("PASS live 16x16 icon, disabled, checkbox, radio and stable identity, elapsed ms", timings)

    # Submit the previously valid choice in the same browser session. No
    # listener may run after the underlying MenuItem was disabled.
    event = ROOT / "live-menu"
    before = modified(event)
    response = page.request.post(ORIGIN + "/api/biglybt/v1/desktop/window",
                                 form={**params, "choice": initial[2]["id"]}, headers={"Origin": ORIGIN})
    assert response.status == 409 and modified(event) == before, (response.status, response.text())
    print("PASS disabled choice rejected by server, no SWT.Selection")
    if popup.is_visible():
        page.keyboard.press("Escape")
    expect(popup).to_be_hidden()
    switch(False)

    def select(control, expected):
        old = modified(event)
        with page.expect_response(menu_request) as selected:
            control.click()
        assert selected.value.status == 200
        wait_for(lambda: modified(event) != old and event.read_text() == expected, expected)
        expect(popup).to_be_hidden()

    _, reopened = open_menu()
    assert reopened[0]["label"] != initial[0]["label"]
    select(check, "check:true")
    open_menu()
    expect(check).to_have_attribute("aria-checked", "true")
    select(second, "second")
    open_menu()
    expect(first).to_have_attribute("aria-checked", "false")
    expect(second).to_have_attribute("aria-checked", "true")
    page.screenshot(path=output / "selected.png")
    select(action, "action")
    page.locator(".bb-desk-exit").click()
    expect(page.locator("#biglyDesktop")).to_have_count(0)
    assert not errors, errors
    (output / "report.json").write_text(json.dumps({"updateMs": timings, "disabled": response.status,
        "events": ["check:true", "second", "action"]}, indent=2), encoding="utf-8")
    print("PASS real checkbox, radio selection, enabled action and fresh Show on reopen")


def main():
    assert PORT == 29836 and ROOT.name == "swt" and (ROOT / "isolated").is_file()
    output = ROOT / "menu-checks" / os.urandom(6).hex()
    output.mkdir(parents=True)
    print("Evidence", output)
    switch(False)
    try:
        with sync_playwright() as ctx:
            browser = ctx.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1380, "height": 850})
            try:
                run(page, output)
            except Exception:
                page.screenshot(path=output / "failure.png")
                raise
            finally:
                page.request.post(ORIGIN + "/api/v2/auth/logout", headers={"Origin": ORIGIN})
                browser.close()
    finally:
        switch(False)


if __name__ == "__main__":
    main()
