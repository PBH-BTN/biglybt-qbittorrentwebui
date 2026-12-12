"""SWT-lifetime PIF callbacks and menu permissions on the isolated 29836 fixture."""
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright

from check_navigation import bridge
from check_swt_forwarding import status
from check_swt_controls import wait_for
from check_swt_menu_state import modified, switch
from check_swt_views import Client, ORIGIN, PORT, ROOT


def plugins(api):
    items = api.call("menus/list", get=True, scope="main")["items"]
    return next(item["children"] for item in items if item["label"] in ("Plugins", "插件"))


def command(api):
    return next(item for item in plugins(api) if item["label"] == "SWT fixture action")


def configure(api, **changes):
    api.call("desktop/configure", revision=status(api)["revision"], **changes)


def permissions(api):
    assert status(api)["control"] and not status(api)["busy"]
    initial = command(api)
    assert initial["swt"] and initial["enabled"] and initial["confirm"] and not status(api)["owned"]
    invoke = dict(id=initial["id"], scope="main", confirmed="true")
    api.call("menus/invoke", expected=(403,), **invoke)
    api.call("desktop/acquire")
    other = Client(ROOT, PORT)
    try:
        assert not command(bridge(other))["enabled"]
    finally:
        other.call("auth/logout")
    stale = command(api)
    switch(True)
    blocked = command(api)
    assert not blocked["enabled"] and blocked["checked"] and blocked["image"] != initial["image"]
    api.call("menus/invoke", expected=(409,), scope="main", confirmed="true", id=stale["id"])
    switch(False)
    fresh = command(api)
    api.call("menus/invoke", expected=(409,), scope="main", id=fresh["id"])
    configure(api, level=2)
    limited = plugins(api)
    assert any(i.get("client") == "desktop" for i in limited)
    assert not any(i.get("swt") for i in limited)
    api.call("menus/invoke", expected=(403,), scope="main", confirmed="true", id=fresh["id"])
    configure(api, level=3)
    old = command(api)
    configure(api, forwarding="false")
    disabled = plugins(api)
    assert any(i["label"] == "Fixture tools" for i in disabled)
    assert not any(i.get("swt") or i["label"] == "SWT fixture action" for i in disabled)
    configure(api, forwarding="true")
    api.call("desktop/acquire")
    api.call("menus/invoke", expected=(403,), scope="main", confirmed="true", id=old["id"])
    api.call("desktop/release")
    print("PASS lease, competing session, disabled state, confirmation, limited access, off/on invalidation")


def exercise(page, output):
    page.set_default_timeout(9000)
    page.goto(ORIGIN + "/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    expect(page.locator("#biglyDesktopTabLink")).to_be_visible()
    page.locator("#biglybtMenu").click()
    page.locator('.bb-menu button[data-swt="true"]').filter(has_text="Fixture").hover()
    row = page.get_by_role("menuitem", name="Live action")
    check = page.get_by_role("menuitemcheckbox", name="Live check")
    expect(row).to_be_enabled()
    expect(check).to_have_attribute("aria-checked", "false")
    expect(row.locator("img")).to_be_visible()
    icon = row.locator("img").get_attribute("src")
    page.screenshot(path=output / "enabled.png")
    switch(True)
    expect(row).to_be_disabled(timeout=1900)
    expect(check).to_have_attribute("aria-checked", "true")
    assert row.locator("img").get_attribute("src") != icon
    page.screenshot(path=output / "disabled.png")
    switch(False)
    expect(row).to_be_enabled(timeout=1900)
    expect(check).to_have_attribute("aria-checked", "false")
    assert row.locator("img").get_attribute("src") == icon
    event = ROOT / "live-menu"
    prior = modified(event)
    check.click()
    expect(page.locator("#biglyDesktop")).to_be_visible()
    wait_for(lambda: modified(event) != prior and event.read_text() == "check:true", "No native menu selection")
    page.locator(".bb-desk-exit").click()
    print("PASS live top-level WebUI menu, icon, checkbox, disabled state and selection on SWT Display")


def main():
    output = ROOT / "plugin-menu" / uuid4().hex[:10]
    output.mkdir(parents=True)
    print("Evidence", output)
    client = Client(ROOT, PORT)
    api = bridge(client)
    original = status(api)
    path = ROOT / "swt-plugin-click"
    before = modified(path)
    try:
        switch(False)
        permissions(api)
        assert modified(path) == before
        # The fixture's real MenuBar has its own menu. Its independent PIF
        # registration remains accessible through the PIF menu API.
        api.call("desktop/acquire")
        item = command(api)
        api.call("menus/invoke", scope="main", confirmed="true", id=item["id"])
        wait_for(lambda: modified(path) != before and path.read_text() == "true:true", "No PIF selection")
        api.call("desktop/release")
        switch(False)
        with sync_playwright() as pw:
            browser = pw.chromium.launch(headless=True)
            page = browser.new_page()
            try:
                exercise(page, output)
                assert not status(api)["owned"]
            finally:
                page.request.post(ORIGIN + "/api/v2/auth/logout", headers={"Origin": ORIGIN})
                browser.close()
    finally:
        switch(False)
        api.call("desktop/release")
        if status(api)["configuredLevel"] != original["configuredLevel"] or status(api)["forwarding"] != original["forwarding"]:
            configure(api, level=original["configuredLevel"], forwarding=str(original["forwarding"]).lower())
        client.call("auth/logout")


if __name__ == "__main__":
    main()
