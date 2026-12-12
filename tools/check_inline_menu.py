"""Check the transfer page's combined context menus on isolated studio 29837.

Only right-clicks, submenu disclosure and Escape. No host or WebUI command
is selected. A stale version on one poll requests a fresh real SWT snapshot.
"""
import json
import sys
from urllib.parse import parse_qsl, urlencode
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright

from check_navigation import bridge
from check_window_menubar import API, ORIGIN, PORT, ROOT
from test_torrents import Client


INVOKE = API + "navigation/invoke"
HOST_LABELS = {"Host menu", "宿主菜单"}


def params(request):
    return dict(parse_qsl(request.post_data or ""))


def expected(item, native):
    # The entry's actions come from navigation/list. Its SWT popup is obtained
    # separately by the browser on right-click, never by direct test dispatch.
    extra = [a for a in item["actions"] if a["kind"] != "menu"]
    if item.get("open") or item.get("custom"):
        extra.insert(0, {"label": "打开"})
    assert native and not native[0].get("separator")
    if extra and not native[-1].get("separator"):
        return native + [{"separator": True}] + extra
    return native + extra


def compare(menu, rows):
    """Compare direct children only. A top-level wrapper cannot pass."""
    children = menu.locator(":scope > *")
    expect(children).to_have_count(len(rows))
    actual = children.evaluate_all("""async nodes => Promise.all(nodes.map(async node => {
        const b = node.querySelector(':scope > button');
        if (!b) return { separator: node.matches('hr') && node.offsetHeight > 0 };
        const img = b.querySelector('.bn-picture img');
        if (img) await img.decode();
        return {
            label: b.querySelector('.bn-menu-text').textContent,
            visible: b.offsetHeight > 0 && b.offsetWidth > 0 && b.checkVisibility(),
            enabled: !b.disabled, checked: b.getAttribute('aria-checked'),
            role: b.getAttribute('role'), expanded: b.getAttribute('aria-expanded'),
            icon: img?.naturalWidth && img.offsetWidth ? img.src : null
        };
    }))""")
    for i, (row, seen) in enumerate(zip(rows, actual)):
        if row.get("separator"):
            assert seen == {"separator": True}, (i, seen)
            continue
        icon = seen.pop("icon")
        assert seen["visible"] and seen["label"] == row["label"] and seen["label"] not in HOST_LABELS, (i, seen)
        assert icon == row.get("image"), ("icon", i, seen)
        cascade = "items" in row
        assert (seen["expanded"] is not None) == cascade, (i, seen)
        enabled = row.get("enabled", True) and (not cascade or bool(row["items"]))
        assert seen["enabled"] == enabled, (i, seen, enabled)
        checked = row.get("checked")
        assert seen["checked"] == (str(checked).lower() if checked is not None else None), (i, seen)
        role = {"check": "menuitemcheckbox", "radio": "menuitemradio"}.get(row.get("type"), "menuitem")
        assert seen["role"] == role, (i, seen)
    return actual


def open_submenus(menu, rows, path, expand):
    levels = [compare(menu, rows)]
    for names in path:
        matches = [i for i, r in enumerate(rows) if r.get("items") and r.get("label") in names]
        assert len(matches) == 1, (names, [r.get("label") for r in rows])
        i = matches[0]
        group = menu.locator(":scope > *").nth(i)
        disclosure = group.locator(":scope > button[aria-expanded]")
        if expand:
            expect(disclosure).to_have_attribute("aria-expanded", "false")
            # Only a verified parent can be expanded. Never click its children.
            disclosure.press("ArrowRight")
        expect(disclosure).to_have_attribute("aria-expanded", "true")
        menu = group.locator(":scope > .bn-sub")
        expect(menu).to_be_visible()
        rows = rows[i]["items"]
        levels.append(compare(menu, rows))
    return levels


def examine(page, item, anchor, path, name, output):
    host = next(a for a in item["actions"] if a["kind"] == "menu")
    token = None

    def reply(response, dismiss=False):
        if response.url != INVOKE:
            return False
        form = params(response.request)
        return (form.get("action") == host["id"] and form.get("id") == item["id"]
                and form.get("popup") == token and ("dismiss" in form) == dismiss)

    expect(anchor).to_be_visible()
    anchor.scroll_into_view_if_needed()
    with page.expect_response(reply) as opening:
        anchor.click(button="right")
    response = opening.value
    assert response.status == 200, response.status
    first = response.json()
    token = first["popup"]
    assert first["ok"] and token and first["version"] == 0
    menu = page.locator("body > .bn-menu[role=menu]")
    expect(menu).to_be_visible()
    rows = expected(item, first["menu"])
    initial = compare(menu, rows)
    if name == "chat":
        assert initial[-1]["label"] == "打开插件" and initial[-2].get("separator"), initial
    expect(menu.locator(".bn-sub:visible")).to_have_count(0)
    page.mouse.move(650, 400)
    page.screenshot(path=output / f"{name}.png")
    if name == "chat":
        bounds = menu.bounding_box()
        left = max(0, bounds["x"] - 75)
        top = max(0, bounds["y"] - 14)
        page.screenshot(path=output / "chat-detail.png", clip={
            "x": left, "y": top, "width": page.viewport_size["width"] - left,
            "height": page.viewport_size["height"] - top})
    with page.expect_response(reply) as normal:
        open_submenus(menu, rows, path, True)
    assert normal.value.status == 200 and "version" in normal.value.json()
    assert params(normal.value.request).get("version") == "0"
    focus = page.evaluate_handle("document.activeElement")
    assert menu.evaluate("(m, focus) => m.contains(focus)", focus)

    # Keep studio state intact. Request a full refresh rather than changing
    # plugin state to generate a delta. No response is synthesized or replaced.
    def stale(route):
        data = params(route.request)
        assert data["popup"] == token and "choice" not in data and "dismiss" not in data
        route.continue_(post_data=urlencode({**data, "version": -1}))

    page.route(INVOKE, stale, times=1)
    with page.expect_response(reply) as refreshed:
        pass
    assert refreshed.value.status == 200
    data = refreshed.value.json()
    assert "version" in data and data["menu"]
    # Wait for the subsequent poll to prove the browser applied this response.
    with page.expect_response(reply) as next_poll:
        pass
    assert next_poll.value.status == 200 and int(params(next_poll.value.request)["version"]) == data["version"]
    levels = open_submenus(menu, expected(item, data["menu"]), path, False)
    assert page.evaluate("old => document.activeElement === old", focus)
    focus.dispose()
    if name == "chat":
        assert levels[0][-1]["label"] == "打开插件" and levels[0][-2].get("separator")
    if name == "tags":
        assert any(not r.get("enabled", True) for r in levels[-1]), levels[-1]
    expect(page.locator("#biglyDesktop")).to_have_count(0)
    page.screenshot(path=output / f"{name}-refreshed.png")
    with page.expect_response(lambda r: reply(r, True)) as closed:
        page.keyboard.press("Escape")
    assert closed.value.status == 200 and closed.value.json()["ok"]
    expect(menu).to_have_count(0)
    print("PASS", name, "inline, live refresh, retained focus, dismissal", [r.get("label", "|") for r in initial])
    return {"initial": initial, "refreshed": levels, "version": data["version"]}


def exercise(page, output, report):
    page.set_default_timeout(8500)
    page.goto(ORIGIN + "/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    with page.expect_response(lambda r: r.url.startswith(API + "navigation/list")) as navigation:
        page.click("#loginButton")
    snapshot = navigation.value.json()
    assert snapshot["full"] and snapshot["native"]
    entries = snapshot["items"]
    chat = next(row for row in entries if row["zone"] == "status" and row.get("tip") in ("没有消息", "No messages"))
    assert {"double", "menu"} <= {a["kind"] for a in chat["actions"]}
    button = page.locator("#biglyNavigationStatus .bn-chip[title^=" + json.dumps(chat["tip"], ensure_ascii=False) + "]")
    expect(button).to_be_visible()
    assert button.evaluate("b => b.record.id") == chat["id"]
    report["chat"] = examine(page, chat, button, [("创建聊天", "Create Chat")], "chat", output)
    for name, labels, path in [
        ("library", ("媒体库", "Library"), []),
        ("tags", ("我的种子", "My Torrents"), [("标签", "Tags"), ("手动", "Manual")])
    ]:
        item = next(row for row in entries if row["zone"] == "tree" and row["label"] in labels)
        anchor = page.locator(f'#biglyNavigationTree .bn-main[data-key="{item["id"]}"]')
        report[name] = examine(page, item, anchor, path, name, output)


def main():
    client = Client(ROOT, PORT)
    output = ROOT / "inline-menu" / uuid4().hex[:10]
    output.mkdir(parents=True)
    print("Evidence", output)
    report = {"errors": [], "passed": False}
    locale = client.call("app/preferences", get=True)["locale"]
    try:
        state = bridge(client).call("desktop/status", get=True)
        assert state["available"] and state["forwarding"] and state["control"] and not state["busy"], state
        if locale != "zh_CN":
            client.call("app/setPreferences", json=json.dumps({"locale": "zh_CN"}))
        with sync_playwright() as runner:
            browser = runner.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1560, "height": 1050})
            page.on("pageerror", lambda error: report["errors"].append(error.stack))
            page.on("request", lambda r: report["errors"].append("Unexpected choice")
                    if r.url == INVOKE and "choice" in params(r) else None)
            try:
                exercise(page, output, report)
                assert not report["errors"], report["errors"]
                report["passed"] = True
            except Exception as error:
                report["failure"] = str(error)
                page.screenshot(path=output / "failure.png")
                raise
            finally:
                page.request.post(ORIGIN + "/api/v2/auth/logout", headers={"Origin": ORIGIN})
                browser.close()
    finally:
        (output / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
        if locale != "zh_CN":
            client.call("app/setPreferences", json=json.dumps({"locale": locale}))
        client.call("auth/logout")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
