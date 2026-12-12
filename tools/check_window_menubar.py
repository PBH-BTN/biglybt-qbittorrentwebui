"""Compare the ordinary WebUI menu with the attached 29837 BiglyBT studio.

Run with an isolated studio and full control available. Only About is invoked.
No native file, configuration, plugin management or shutdown command is clicked.
"""
import json
from pathlib import Path
import re
import sys
import time
from urllib.parse import parse_qsl, urlsplit
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright

from check_navigation import bridge
from test_torrents import Client


ROOT = Path(".verification/studio").resolve()
PORT = 29837
ORIGIN = f"http://127.0.0.1:{PORT}"
API = ORIGIN + "/api/biglybt/v1/"
PANELS = "body > .bb-menu:not(.bb-desk-menu)"
ABOUT = re.compile(r"^(?:关于|About)\s+(?:BiglyBT\s+)?[0-9]+(?:\.[0-9]+)+(?:\S*)$", re.I)


def title(item):
    return item["label"].split("\t")[0].strip()


def named(items, *names):
    # Chinese SWT captions include the keyboard mnemonic, e.g. 文件(F).
    found = [i for i in items if not i.get("separator")
             and re.sub(r"\s*\([A-Za-z]\)$", "", title(i)) in names]
    assert len(found) == 1, (names, [i.get("label") for i in items])
    return found[0]


def button(panel, item):
    return panel.locator('button[data-swt="true"]').filter(
        has=panel.page.locator(".bb-menu-copy", has_text=re.compile(r"^\s*" + re.escape(title(item)) + r"\s*$")))


def windows(page):
    response = page.request.get(API + "desktop/windows")
    assert response.status == 200, response.status
    return response.json()


def menu_reply(reply, window, menu, choice=None):
    if reply.url != API + "desktop/window" or reply.request.method != "POST":
        return False
    params = dict(parse_qsl(reply.request.post_data or ""))
    return (params.get("action") == "menu" and params.get("mainBar") == "true"
            and params.get("id") == window and params.get("menuId") == menu
            and params.get("choice") == choice and params.get("dismiss") != "true")


def refresh_reply(reply, token):
    url = urlsplit(reply.url)
    query = dict(parse_qsl(url.query))
    return (url.path.endswith("/desktop/menu") and query.get("popup") == token
            and query.get("bar") == "true" and query.get("mainBar") == "true")


def compare(panel, items):
    rows = [item for item in items if not item.get("separator")]
    buttons = panel.locator('button[data-swt="true"]')
    expect(buttons).to_have_count(len(rows))
    actual = buttons.evaluate_all("""async buttons => Promise.all(buttons.map(async btn => {
        const img = btn.querySelector("img.bb-swt-icon");
        if (img) await img.decode();
        return {
            label: btn.querySelector(".bb-menu-copy").textContent.trim(),
            enabled: !btn.disabled, checked: btn.getAttribute("aria-checked"),
            role: btn.getAttribute("role"), cascade: btn.getAttribute("aria-haspopup") === "menu",
            shortcut: btn.querySelector(".bb-menu-shortcut")?.textContent.trim() || "",
            icon: img?.naturalWidth && img.offsetWidth ? img.src : null,
            mark: !!btn.querySelector(".bb-menu-check")
        };
    }))""")
    for item, row in zip(rows, actual):
        icon = row.pop("icon")
        assert row["label"] == title(item), (row, title(item))
        assert row["enabled"] == item["enabled"], (row, item["enabled"])
        assert icon == item.get("image"), ("icon mismatch", row["label"])
        kind = item.get("type")
        if kind in ("check", "radio"):
            assert row["role"] == ("menuitemcheckbox" if kind == "check" else "menuitemradio"), row
            assert row["checked"] == str(item["checked"]).lower() and row["mark"] == item["checked"], row
        if kind == "submenu" or item.get("items"):
            assert row["cascade"], row
        shortcut = (item.get("shortcut") or item["label"].partition("\t")[2]).strip()
        if shortcut:
            assert row["shortcut"] == shortcut, (row, shortcut)
        row["icon"] = bool(icon)
    return actual


def open_group(page, *names, report=None):
    """Hover the live main menu. Reading it must not acquire the input lease."""
    page.locator("#biglybtMenu").hover()
    root = page.locator(PANELS).first
    expect(root.locator('button[data-swt="true"]').first).to_be_visible()
    main = next(w for w in windows(page) if w["main"])
    assert not main["blocked"] and not main["minimized"]
    rows = compare(root, main["menus"])
    assert root.locator("button[data-client]").evaluate_all(
        "nodes => nodes.map(n => n.dataset.client)") == ["settings", "desktop", "preferences"]
    if report is not None:
        report["bar"] = rows
    group = named(main["menus"], *names)
    assert group["type"] == "submenu" and group["enabled"]
    with page.expect_response(lambda r: menu_reply(r, main["id"], group["id"])) as opened:
        button(root, group).hover()
    result = opened.value
    assert result.status == 200, (title(group), result.status, result.text()[:140])
    data = result.json()
    assert data["popup"] and data["menu"]
    panel = page.locator(PANELS).nth(1)
    rows = compare(panel, data["menu"])
    if report is not None:
        report[names[0]] = rows
    state = page.request.get(API + "desktop/status").json()
    assert not state["owned"] and not state["busy"], state
    return main["id"], group["id"], data, panel


def choose(page, opened, item):
    window, menu, data, panel = opened
    assert item["enabled"] and item["id"] and not item.get("items")
    with page.expect_response(lambda r: menu_reply(r, window, menu, item["id"])) as selection:
        button(panel, item).click()
    result = selection.value
    params = dict(parse_qsl(result.request.post_data))
    assert params["popup"] == data["popup"]
    assert result.status == 200, (title(item), result.status, result.text()[:100])
    assert result.json()["ok"] and result.json()["desktop"]
    expect(page.locator("#biglyDesktop")).to_be_visible()
    assert page.request.get(API + "desktop/status").json()["owned"]


def dismiss(page, opened):
    window, menu, data, _ = opened

    def closing(response):
        if response.url != API + "desktop/window":
            return False
        params = dict(parse_qsl(response.request.post_data or ""))
        return (params.get("id") == window and params.get("menuId") == menu
                and params.get("popup") == data["popup"] and params.get("dismiss") == "true")

    with page.expect_response(closing) as dismissed:
        page.keyboard.press("Escape")
    assert dismissed.value.status == 200
    expect(page.locator(PANELS)).to_have_count(0)
    stale = page.request.get(API + "desktop/menu", params={
        "id": window, "popup": data["popup"], "bar": "true", "mainBar": "true", "version": "0"})
    assert stale.status == 409


def exercise(page, output, report):
    page.set_default_timeout(11000)
    page.on("pageerror", lambda e: report["errors"].append(e.stack))
    page.goto(ORIGIN + "/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    expect(page.locator("#biglyDesktopTabLink")).to_be_visible()
    expect(page.locator("#biglyNavigationTree .bn-main").first).to_be_visible()
    assert page.locator("#desktopNavbar > ul > li > a").evaluate_all(
        "nodes => nodes.map(n => n.textContent.trim())")[:5] == ["文件", "编辑", "视图", "工具", "帮助"]
    assert not any(ABOUT.fullmatch(w["title"]) for w in windows(page)), "Pre-existing About dialog"

    opened = open_group(page, "File", "文件", report=report)
    _, _, data, panel = opened
    submenu = named(data["menu"], "Open", "打开")
    assert submenu["enabled"] and submenu["items"]
    button(panel, submenu).hover()
    report["Open"] = compare(page.locator(PANELS).nth(2), submenu["items"])
    with page.expect_response(lambda r: refresh_reply(r, data["popup"]), timeout=3500) as refresh:
        page.screenshot(path=output / "file-open-zh.png")
        clip = page.locator(PANELS).evaluate_all("""panels => {
            const rects = panels.map(el => el.getBoundingClientRect());
            const x = Math.max(0, Math.min(...rects.map(r => r.left)) - 48);
            return {x, y: 0, width: Math.max(...rects.map(r => r.right)) + 16 - x,
                    height: Math.max(...rects.map(r => r.bottom)) + 16};
        }""")
        page.screenshot(path=output / "file-detail-zh.png", clip=clip)
    assert refresh.value.status == 200 and "version" in refresh.value.json()
    dismiss(page, opened)
    print("PASS ordinary BiglyBT menu matches host, three levels, live refresh and no lease")

    opened = open_group(page, "View", "查看", "视图", report=report)
    assert any(row["checked"] is not None for row in report["View"])
    page.screenshot(path=output / "view-zh.png")
    dismiss(page, opened)
    opened = open_group(page, "Help", "帮助", report=report)
    about = named(opened[2]["menu"], "About BiglyBT", "关于 BiglyBT")
    page.screenshot(path=output / "help-zh.png")
    choose(page, opened, about)
    child = page.locator(".bb-desk-window").filter(has=page.locator(".bb-win-title strong", has_text=ABOUT))
    picture = child.locator(".bb-swt-picture > :is(img,canvas)")
    expect(picture).to_be_visible()
    host = next(w for w in windows(page) if not w["main"] and ABOUT.fullmatch(w["title"]))
    assert host["closable"] and not host["blocked"] and not host["minimized"]
    report["window"] = host["title"]
    page.mouse.move(1, 1)
    page.wait_for_timeout(400)
    assert picture.evaluate("""img => {
        const rect = img.getBoundingClientRect();
        const top = document.elementFromPoint(rect.left + rect.width/2, rect.top + rect.height/2);
        const ctx = document.createElement('canvas').getContext('2d');
        ctx.drawImage(img,0,0,200,140);
        const colors = new Set(new Uint32Array(ctx.getImageData(0,0,200,140).data.buffer));
        return colors.size > 8 && top?.closest('.bb-desk-window') === img.closest('.bb-desk-window');
    }"""), "About window is blank or behind another window"
    page.screenshot(path=output / "about-zh.png")

    def close_reply(response):
        if response.url != API + "desktop/window":
            return False
        params = dict(parse_qsl(response.request.post_data or ""))
        return params.get("action") == "close" and params.get("id") == host["id"]

    with page.expect_response(close_reply) as closed:
        child.locator(".bb-win-close").click()
    assert closed.value.status == 200
    expect(child).to_have_count(0)
    assert host["id"] not in {w["id"] for w in windows(page)}
    main = next(w for w in windows(page) if w["main"])
    help_menu = named(main["menus"], "Help", "帮助")
    page.locator(".bb-win-menubar button").filter(has_text=title(help_menu)).click()
    expect(page.locator(".bb-desk-menu")).to_contain_text(title(about))
    page.screenshot(path=output / "desktop-zh.png")
    page.keyboard.press("Escape")
    page.locator(".bb-desk-exit").click()
    expect(page.locator("#biglyDesktop")).to_have_count(0)
    end = time.monotonic() + 4
    while page.request.get(API + "desktop/status").json()["owned"]:
        assert time.monotonic() < end, "Control was not released"
        page.wait_for_timeout(100)
    opened = open_group(page, "Help", "帮助")
    dismiss(page, opened)
    expect(page.locator("#torrentsTableDiv")).to_be_visible()
    assert not report["errors"], report["errors"]
    print("PASS About opened from a native command, closed on host, menu usable in and after control")


def main():
    client = Client(ROOT, PORT)
    prior = client.call("app/preferences", get=True)["locale"]
    output = ROOT / "menubar-checks" / uuid4().hex[:10]
    output.mkdir(parents=True)
    report = {"errors": [], "passed": False}
    print("Evidence", output)
    try:
        status = bridge(client).call("desktop/status", get=True)
        assert status["control"] and status["available"] and not status["busy"], status
        client.call("app/setPreferences", json=json.dumps({"locale": "zh_CN"}))
        with sync_playwright() as runner:
            browser = runner.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1560, "height": 940})
            try:
                exercise(page, output, report)
                report["passed"] = True
            except Exception as error:
                report["failure"] = str(error)
                page.screenshot(path=output / "failure.png")
                raise
            finally:
                page.request.post(ORIGIN + "/api/v2/auth/logout", headers={"Origin": ORIGIN})
                browser.close()
    finally:
        try:
            client.call("app/setPreferences", json=json.dumps({"locale": prior}))
        finally:
            client.call("auth/logout")
            (output / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
