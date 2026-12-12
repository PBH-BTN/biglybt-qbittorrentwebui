"""Exercise the real studio status bar and the windows its buttons open.

Run against the isolated studio on port 29837 with full control authorized.
Use --require-alert with the studio's WebUI-A and WebUI-B notification pair.
Only --mark-fixture may acknowledge those two messages, after all other checks.
"""
import argparse
import json
import re
import sys
import time
from urllib.parse import parse_qsl, urlsplit
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright

from check_plugin_views import API, ORIGIN, PORT, ROOT
from check_navigation import bridge
from test_torrents import Client


BAR = "#biglyNavigationStatus"
READER = "#biglyNotification"
WARNING = BAR + ' .bn-chip[data-notification="open"]'
FAQ = "https://wiki.biglybt.com/w/FAQ"
FRIENDS = "https://wiki.biglybt.com/w/Friends"
PROGRESS = re.compile(r"^(显示进度报告窗口|Show the Progress Reporting Window)$", re.I)
TITLES = {
    "progress": ("操作进行中", "Operation In Progress"),
    "warning": ("通知", "Notification", "Notifications", "Alerts"),
}


def geometry(page):
    # Check the visible end of the strip, not just its full-width container.
    positions = page.locator("#desktopFooter").evaluate("""footer => {
        const table = footer.querySelector(":scope > table");
        const bar = footer.querySelector("#biglyNavigationStatus");
        const visible = [...bar.querySelectorAll("button")].filter(b => b.offsetWidth);
        const last = visible.at(-1).getBoundingClientRect();
        const first = visible[0].getBoundingClientRect();
        return {
            viewport: innerWidth,
            rightGap: innerWidth - last.right,
            separation: first.left - table.getBoundingClientRect().right,
            sameRow: Math.abs(first.top - last.top) < 2,
            originalFirst: !!(table.compareDocumentPosition(bar) & Node.DOCUMENT_POSITION_FOLLOWING),
            visible: visible.length
        };
    }""")
    assert positions["originalFirst"] and positions["sameRow"] and positions["separation"] >= -1, positions
    assert -1 <= positions["rightGap"] <= 18, positions
    for selector in ("#desktopFooterWrapper", "#DlInfos", "#UpInfos", "#torrentsTableDiv"):
        expect(page.locator(selector)).to_be_visible()
    return positions


def invoked(reply, action, operation=None):
    # A flattened context menu may also be polling navigation/invoke.
    if reply.url != API + "navigation/invoke" or reply.request.method != "POST":
        return False
    params = dict(parse_qsl(reply.request.post_data or ""))
    return params.get("action") == action and params.get("notification") == operation


def notification(page, operation, current=None):
    chip = page.locator(WARNING)
    expect(chip).to_be_visible()
    entry = chip.evaluate("""n => ({ id: n.record.id, icon: n.record.icon,
        action: n.record.actions.find(a => a.kind === 'activate')?.id })""")
    assert entry["icon"] == "warning" and entry["action"]
    reader = page.locator(READER)
    control = chip if operation == "open" else reader.locator(f'[data-notification="{operation}"]')
    with page.expect_response(lambda r: invoked(r, entry["action"], operation)) as reply:
        control.click()
    response = reply.value
    params = dict(parse_qsl(response.request.post_data))
    assert params["id"] == entry["id"] and params.get("current") == current
    assert response.status == 200, (operation, response.status)
    result = response.json()
    assert not result.get("desktop")
    expect(page.locator("#biglyDesktop")).to_have_count(0)
    if operation == "mark":
        assert result["ok"]
        expect(reader).to_have_count(0)
        expect(chip).to_have_count(0, timeout=10000)
        return

    alert = result["alert"]
    index = 1 if operation == "next" else 0
    assert alert["token"] and alert["token"] != current
    assert alert["index"] == index and alert["count"] == 2
    assert ("WebUI-A", "WebUI-B")[index] in alert["text"]
    assert alert["level"] == ("info", "warning")[index]
    expect(reader).to_be_visible()
    expect(reader).to_have_attribute("role", "dialog")
    expect(reader).to_have_attribute("data-level", alert["level"])
    expect(reader.locator(".bn-notification-text")).to_have_text(alert["text"])
    expect(reader.locator(".bn-notification-count")).to_have_text(f"{index + 1} / 2")
    expect(reader.locator(".bn-notification-details")).to_be_hidden()
    previous = reader.locator('[data-notification="previous"]')
    following = reader.locator('[data-notification="next"]')
    expect(previous if index == 0 else following).to_be_disabled()
    expect(following if index == 0 else previous).to_be_enabled()
    expect(reader.locator('[data-notification="mark"]')).to_be_enabled()
    clock = reader.locator("time")
    assert clock.inner_text().strip() and clock.evaluate("el => Date.parse(el.dateTime)") == alert["when"]
    expect(chip.locator(".bn-chip-copy")).to_have_text("2")
    return alert


def reader_shot(page, output, name):
    # Keep the notification and actual bottom strip together without exposing
    # unrelated rows, paths or the rest of the studio desktop in documentation.
    page.mouse.move(3, 450)
    clip = page.locator(READER).evaluate("""node => {
        const r = node.getBoundingClientRect();
        const bar = document.querySelector('#desktopFooter').getBoundingClientRect();
        if (bar.top < r.bottom || bar.top - r.bottom > 20 || innerWidth - r.right > 20
            || r.right > innerWidth || r.top < 0 || bar.bottom > innerHeight + 1) return null;
        const x = Math.max(0, Math.floor(r.left) - 15);
        const y = Math.max(0, Math.floor(r.top) - 15);
        return { x, y, width: innerWidth - x, height: innerHeight - y };
    }""")
    assert clip, "Expected an unobstructed notification at the lower right, above the status bar"
    page.screenshot(path=output / f"notification-{name}.png", clip=clip)


def check_link(page, section, url):
    link = section.locator(f'a[href="{url}"]')
    expect(link).to_be_visible()
    assert link.inner_text().strip()
    assert link.evaluate("""a => a.target === '_blank' && a.relList.contains('noopener')
        && a.relList.contains('noreferrer')""")
    with page.expect_popup() as opened:
        link.click()
    popup = opened.value
    try:
        popup.wait_for_url(url)
        expect(popup.locator("body")).to_have_text("Intercepted locally")
        assert popup.evaluate("window.opener === null && document.referrer === ''")
    finally:
        popup.close()
    expect(page.locator(READER)).to_be_visible()


def same_message(actual, original):
    return all(actual.get(k) == original.get(k) for k in ("index", "count", "text", "details", "when", "level"))


def web_notifications(page, output):
    page.context.route("https://wiki.biglybt.com/**",
                       lambda route: route.fulfill(body="Intercepted locally", content_type="text/plain"))
    reader = page.locator(READER)
    first = notification(page, "open")
    reader_shot(page, output, "first")
    check_link(page, reader.locator(".bn-notification-text"), FAQ)
    toggle = reader.locator('[data-notification="details"]')
    details = reader.locator(".bn-notification-details")
    toggle.click()
    expect(toggle).to_have_attribute("aria-expanded", "true")
    expect(details).to_be_visible()
    expect(details).to_have_text(first["details"])
    reader_shot(page, output, "details")
    check_link(page, details, FRIENDS)
    toggle.click()
    expect(toggle).to_have_attribute("aria-expanded", "false")
    expect(details).to_be_hidden()
    second = notification(page, "next", first["token"])
    reader_shot(page, output, "second")
    previous = notification(page, "previous", second["token"])
    assert same_message(previous, first)

    for close in ("button", "Escape", "outside"):
        if close == "button":
            reader.locator('[data-notification="close"]').click()
        elif close == "Escape":
            page.keyboard.press("Escape")
        else:
            page.locator("#desktopFooter").click(position={"x": 1, "y": 1})
        expect(reader).to_have_count(0)
        expect(page.locator(WARNING + " .bn-chip-copy")).to_have_text("2")
        if close != "outside":
            reopened = notification(page, "open")
            assert same_message(reopened, first)
    print("PASS native notification reader, details, safe links, paging and non-destructive close")
    return first, second


def verify_unread(page, original, mark):
    first = notification(page, "open")
    second = notification(page, "next", first["token"])
    if not same_message(first, original[0]) or not same_message(second, original[1]):
        raise AssertionError("Unread notifications changed after closing the readers")
    if not mark:
        page.locator(READER + ' [data-notification="close"]').click()
        expect(page.locator(READER)).to_have_count(0)
        return
    # Mark operates on a prefix. Refuse to acknowledge anything outside the
    # exact two-message fixture, including when Python assertions are disabled.
    if (first["count"] != 2 or second["count"] != 2 or first["index"] != 0 or second["index"] != 1
            or "WebUI-A" not in first["text"] or "WebUI-B" in first["text"]
            or "WebUI-B" not in second["text"] or "WebUI-A" in second["text"]):
        raise AssertionError("Refusing to mark unrelated history")
    notification(page, "mark", second["token"])
    print("PASS mark through WebUI-B removed only the verified WebUI-A and WebUI-B pair")


def exercise(page, button, kind, output, frames):
    expect(button).to_be_visible()
    expect(button).to_be_enabled()
    entry = button.evaluate("""node => ({
        tip: node.title, icon: node.record.icon, id: node.record.id,
        action: node.record.actions.find(a => a.kind === 'activate')?.id
    })""")
    assert entry["icon"] == ("activity" if kind == "progress" else "warning") and entry.get("action"), entry
    if kind == "progress":
        assert PROGRESS.fullmatch(entry["tip"])
    expect(page.locator("#biglyDesktop")).to_have_count(0)
    frames.clear()
    command = button
    if kind == "warning":
        button.click(button="right")
        command = page.locator(".bn-menu").get_by_role("menuitem", name=re.compile(r"^(在 BiglyBT 中打开|Open in BiglyBT)$"))
        expect(command).to_be_visible()
        page.locator(".bn-menu").screenshot(path=output / "notification-menu.png")
    with page.expect_response(lambda r: invoked(r, entry["action"])) as reply:
        command.click()
    response = reply.value
    params = dict(parse_qsl(response.request.post_data))
    assert response.request.method == "POST" and params["id"] == entry["id"] and params["action"] == entry["action"]
    assert "notification" not in params
    assert response.status == 200, (kind, response.status, response.text())
    assert response.json()["desktop"]
    expect(page.locator("#biglyDesktop")).to_be_visible()
    expect(page.locator("#desktopFooterWrapper")).to_be_hidden()
    titles = re.compile("^(?:" + "|".join(map(re.escape, TITLES[kind])) + ")$", re.I)
    child = page.locator("#biglyDesktop .bb-desk-window").filter(
        has=page.locator(".bb-win-title strong", has_text=titles))
    picture = child.locator(".bb-swt-picture > :is(img,canvas)")
    expect(picture).to_be_visible(timeout=12000)
    title = child.locator(".bb-win-title strong").inner_text()
    rows = page.request.get(API + "desktop/windows").json()
    main = next(row for row in rows if row["main"])
    window = next(row for row in rows if not row["main"] and row["title"] == title)
    assert window["closable"] and not window["minimized"] and not window["blocked"], window
    assert window["id"] != main["id"] and window["id"] in frames, (title, frames)
    expect(child.locator(".bb-win-close")).to_be_enabled()

    # A successful API call alone does not prove the user can see the window.
    page.mouse.move(1, 1)
    page.wait_for_timeout(300)
    pixels = picture.evaluate("""image => {
        const rect = image.getBoundingClientRect();
        const top = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
        const canvas = document.createElement('canvas');
        canvas.width = 180;
        canvas.height = 90;
        const ctx = canvas.getContext('2d');
        ctx.drawImage(image, 0, 0, 180, 90);
        return {
            foreground: top?.closest('.bb-desk-window') === image.closest('.bb-desk-window'),
            bodyColours: new Set(new Uint32Array(ctx.getImageData(6, 19, 165, 42).data.buffer)).size,
            colours: new Set(new Uint32Array(ctx.getImageData(0, 0, 180, 90).data.buffer)).size
        };
    }""")
    assert pixels["foreground"] and pixels["colours"] > 8, pixels
    if kind == "warning":
        # SystemWarningWindow draws on the shell itself. The footer buttons
        # alone are insufficient evidence that the alert message is visible.
        assert pixels["bodyColours"] > 8, pixels
    if kind == "warning":
        box = child.bounding_box()
        x = max(0, box["x"] - 10)
        y = max(0, box["y"] - 10)
        page.screenshot(path=output / "warning.png", clip={
            "x": x, "y": y, "width": min(box["width"] + 20, page.viewport_size["width"] - x),
            "height": min(box["height"] + 20, page.viewport_size["height"] - y)})
    else:
        page.screenshot(path=output / f"{kind}.png")
    child.screenshot(path=output / f"{kind}-window.png")

    def closing(reply):
        return (reply.url == API + "desktop/window"
                and dict(parse_qsl(reply.request.post_data or "")).get("action") == "close")

    # Only use the dedicated title-bar close command. Do not dismiss the
    # underlying alert, follow any link in its text or interact with plugins.
    with page.expect_response(closing) as closed:
        child.locator(".bb-win-close").click()
    result = closed.value
    assert result.status == 200 and dict(parse_qsl(result.request.post_data))["id"] == window["id"]
    expect(child).to_have_count(0)
    remaining = page.request.get(API + "desktop/windows").json()
    assert any(w["main"] for w in remaining) and not any(w["id"] == window["id"] for w in remaining)
    page.locator(".bb-desk-exit").click()
    expect(page.locator("#biglyDesktop")).to_have_count(0)
    expect(page.locator(BAR)).to_be_visible()
    end = time.monotonic() + 4
    while page.request.get(API + "desktop/status").json()["owned"]:
        assert time.monotonic() < end, "Control was not released on exit"
        page.wait_for_timeout(100)
    print("PASS automatic control, visible WebP, close and exit", kind, title)
    return {"title": title, "tip": entry["tip"], "frame": frames[window["id"]], **pixels}


def run(page, output, report, require_alert, mark_fixture):
    frames = {}

    def on_response(response):
        url = urlsplit(response.url)
        if response.status == 200 and url.path.endswith("/desktop/frame"):
            assert response.headers["content-type"].startswith("image/webp")
            frames[dict(parse_qsl(url.query))["id"]] = response.headers["x-frame"]

    page.on("response", on_response)
    page.on("pageerror", lambda error: report["errors"].append(error.stack))
    page.set_default_timeout(12000)
    page.goto(ORIGIN + "/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    progress = page.locator(BAR).get_by_title(PROGRESS)
    expect(progress).to_be_visible(timeout=10000)
    report["before"] = geometry(page)
    page.screenshot(path=output / "status.png")
    page.locator("#desktopFooter").screenshot(path=output / "footer.png")
    report["progress"] = exercise(page, progress, "progress", output, frames)
    expect(progress).to_be_visible()
    warning = page.locator(WARNING)
    if require_alert or mark_fixture:
        expect(warning).to_be_visible(timeout=10000)
    if warning.count():
        messages = web_notifications(page, output)
        report["reader"] = {"levels": [m["level"] for m in messages], "links": [FAQ, FRIENDS]}
        report["warning"] = exercise(page, warning, "warning", output, frames)
        verify_unread(page, messages, mark_fixture)
        report["reader"]["marked"] = mark_fixture
    else:
        report["warning"] = None
        print("No unread studio notification, skipped warning window")
    expect(progress).to_be_visible()
    report["after"] = geometry(page)
    page.screenshot(path=output / "returned.png")
    assert not report["errors"], report["errors"]
    print("PASS qBt controls and status alignment", report["after"])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--require-alert", action="store_true")
    parser.add_argument("--mark-fixture", action="store_true",
                        help="Require and mark only the verified WebUI-A and WebUI-B notifications")
    args = parser.parse_args()
    client = Client(ROOT, PORT)  # verifies the marker and server's isolated download path
    output = ROOT / "status-windows" / uuid4().hex[:10]
    output.mkdir(parents=True)
    print("Evidence", output)
    report = {"passed": False, "errors": []}
    try:
        state = bridge(client).call("desktop/status", get=True)
        assert state["available"] and state["forwarding"] and state["control"] and not state["busy"], state
        with sync_playwright() as runner:
            browser = runner.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1560, "height": 940})
            try:
                run(page, output, report, args.require_alert, args.mark_fixture)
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
        client.call("auth/logout")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
