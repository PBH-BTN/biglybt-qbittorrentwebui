"""Check real PIF help labels on the isolated host and never contact the wiki."""
import os
import re
from playwright.sync_api import expect, sync_playwright
from check_host_config import (
    ROOT, PASS, api, call, change, fields, login, preferences, sections, session, update,
)

PROFILE = "https://wiki.biglybt.com/w/Friends#public-profile"
TAG = re.compile(r"<\s*/?\s*(?:a|br|b|i|strong|em|u)(?:\s|/?>)", re.I)


def inventory():
    count = 0
    tree = sections()
    for section in tree:
        assert not TAG.search(section["label"])
        if section.get("client"):
            continue
        for p in fields(section["id"]):
            count += 1
            for key in ("label", "group", "hint", "button", "suffix", "reason", "value"):
                if key == "value" and p["type"] != "info":
                    continue
                assert not TAG.search(p.get(key, "")), (section["id"], p["id"], key)
                parts = p.get(key + "Parts")
                if parts:
                    assert "".join(x if isinstance(x, str) else x["text"] for x in parts) == p[key]
                    assert all(x["url"].startswith(("http://", "https://")) for x in parts if isinstance(x, dict))
            for option in p.get("options", []):
                assert not TAG.search(option["label"])

    def inspect(data):
        if isinstance(data, dict):
            for key, value in data.items():
                if key in ("label", "title", "text", "tip", "reason") and isinstance(value, str):
                    assert not TAG.search(value), key
                inspect(value)
        if isinstance(data, list):
            for child in data:
                inspect(child)

    inspect(api("navigation/list"))
    inspect(api("menus/list", {"scope": "main"}))
    print("Scanned", len(tree), "sections and", count, "fields")
    return next(s["id"] for s in tree if s["id"].endswith("/Views.plugins.azbuddy.title"))


def run(page, lang, folder):
    zh = lang == "zh_CN"
    errors = []
    page.set_default_timeout(10000)
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.context.route("https://wiki.biglybt.com/**", lambda route: route.fulfill(body="local check", content_type="text/plain"))
    preferences(locale=lang)
    friends = inventory()
    toggle = next(p for p in fields(friends) if p["label"] in ("启用好友", "Friends Enabled"))
    try:
        if not toggle["value"]:
            update(friends, [change(toggle, True)])
        page.goto("http://127.0.0.1:29831/")
        page.fill("#username", "admin")
        page.fill("#password", PASS)
        page.click("#loginButton")
        page.click("#biglybtMenu")
        page.locator(".bb-menu button").filter(has_text="工具" if zh else "Tools").first.hover()
        page.locator(".bb-menu [data-client=settings]").click()
        box = page.locator("#biglybtSettings")
        box.locator(".bb-param").first.wait_for()
        page.select_option("#biglybtMode", "2")
        box.locator('[data-section-id$="/Views.plugins.azbuddy.title"]').click()
        links = box.locator(f'.bb-label a[href="{PROFILE}"]')
        expect(links).to_have_count(2)
        expect(box.locator("textarea").first).to_be_enabled()
        for link in links.all():
            assert link.evaluate("a => a.target === '_blank' && a.relList.contains('noopener') && a.relList.contains('noreferrer')")
            assert link.inner_text().strip() and "<a" not in link.inner_text()
            # Anonymous profiles are disabled on a host without the I2P plugin.
            disabled = link.locator("xpath=../..").locator("textarea").is_disabled()
            expect(link).to_have_js_property("inert", disabled)
            if disabled:
                continue
            with page.expect_popup() as popup:
                link.click()
            popup.value.wait_for_url(PROFILE)
            assert popup.value.evaluate("!window.opener")
            popup.value.close()
        expect(box.locator("#biglybtApply")).to_be_disabled()
        box.locator(".bb-fields").evaluate("e => e.scrollTop = 0")
        page.mouse.move(15, 15)
        box.screenshot(path=folder / f"friends-{lang}.png")
        page.fill("#biglybtParameterSearch", links.first.inner_text().strip())
        expect(box.locator(".bb-param:visible")).to_have_count(2)
        box.locator('[data-section-id="connection.advanced"]').click()
        expect(box.locator('.bb-info a[href$="/RegularExpressions"]')).to_have_count(1)
        wiki = box.locator('.bb-label a[href="https://wiki.biglybt.com/"]')
        expect(wiki).to_be_visible()
        assert not wiki.evaluate("a => a.inert")
        page.fill("#biglybtParameterSearch", "IPv4")
        # Capture only the help row, excluding the list of local network interfaces.
        wiki.locator("xpath=../..").screenshot(path=folder / f"network-help-{lang}.png")
        box.locator('[data-section-id="proxy"]').click()
        expect(box.locator(".bb-label").filter(has_text="<none>").first).to_be_visible()
        box.locator('[data-section-id$="/qbt.fixture"]').click()
        row = box.locator(".bb-param").filter(has_text="Help field")
        expect(row.locator("input")).to_have_value("<a href='https://example.org/'>literal input</a>")
        expect(row.locator("input")).to_have_attribute("placeholder", "See example")
        suffix = row.locator(".bb-suffix a")
        enable = box.locator(".bb-param").filter(has_text="Fixture enabled").locator("input")
        enable.uncheck()
        expect(suffix).to_have_js_property("inert", True)
        enable.check()
        expect(suffix).to_have_js_property("inert", False)
        multiple = box.locator(".bb-label").filter(has_text="First A & B")
        expect(multiple.locator("a")).to_have_count(2)
        expect(multiple.locator("a").first).to_have_attribute("href", "https://example.org/?a=1&b=2")
        assert "\nalso help and <none>" in multiple.text_content()
        invalid = box.locator(".bb-info").filter(has_text="local relative unsupported")
        expect(invalid).to_be_visible()
        expect(invalid.locator("a")).to_have_count(0)
        assert not errors, errors
        print("PASS settings help", lang)
    finally:
        if not toggle["value"]:
            current = next(p for p in fields(friends) if p["id"] == toggle["id"])
            if current["value"]:
                update(friends, [change(current, False, reset=not toggle["resettable"])])


if __name__ == "__main__":
    assert (ROOT / "isolated").is_file()
    folder = ROOT / "settings-links" / os.urandom(6).hex()
    folder.mkdir(parents=True)
    print("Screenshots", folder)
    login()
    original = call("app/preferences", session=session)["locale"]
    try:
        with sync_playwright() as pw:
            browser = pw.chromium.launch(headless=True)
            for lang in ("zh_CN", "en"):
                page = browser.new_page(viewport={"width": 1366, "height": 880})
                try:
                    run(page, lang, folder)
                finally:
                    page.context.close()
            browser.close()
    finally:
        preferences(locale=original)
        call("auth/logout", {}, session=session)
