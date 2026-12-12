"""Exercise BiglyBT > View in Chromium against the isolated studio on 29837.

The studio must already be running with forwarding and full control authorized.
Only the view commands below may be clicked. Do not invoke other plugin actions.
"""
import hashlib
import json
import re
import sys
import time
from urllib.parse import parse_qsl, urlsplit
from uuid import UUID, uuid4

from playwright.sync_api import expect, sync_playwright

from check_navigation import bridge
from check_window_menubar import API, ORIGIN, PORT, ROOT, choose, open_group, refresh_reply, title
from test_torrents import Client


# MainMenuV3 puts MainMDISetup's plugin callbacks under View. Only use
# their MDI names to check the host's selection, never as request parameters.
VIEWS = {
    "TagsOverview": ("Tags Overview", "标签概览"),
    "TagDiscovery": ("Tag Discoveries", "标签探索"),
    "ChatOverview": ("Chat Overview", "聊天概览"),
    "ArchivedDownloads": ("Archived Downloads", "已存档的下载"),
    "DownloadHistory": ("Download History", "下载历史"),
    "AllTrackers": ("All Trackers", "全部 Tracker"),
    "AllPeersView": ("All Peers", "全部节点"),
    "AllPiecesView": ("All Pieces", "全部区块"),
    "AllBlocksView": ("All Blocks", "所有分块"),
    "DiskOps": ("Disk Operations", "磁盘"),
    "SwarmDiscoveries": ("Swarm Discoveries", "种群发现"),
}
OPTIONAL = {"ChatOverview", "SwarmDiscoveries"}


def selected(api):
    # A separate read-only observer session avoids racing the WebUI's navigation
    # delta requests. Selection belongs to the actual studio MDI, not the tab.
    nav = api.call("navigation/list", get=True)
    assert nav["native"] and nav["full"]
    return [row for row in nav["items"] if row["zone"] == "tree" and row.get("selected")]


def matches(row, view):
    if view == "SwarmDiscoveries":
        return row["label"] in VIEWS[view]
    # HostNavigation uses UUID.nameUUIDFromBytes for the stable layout key.
    # This also handles menu and sidebar captions that differ, e.g. "Disk".
    key = UUID(bytes=hashlib.md5(("mdi/" + view).encode()).digest(), version=3)
    return row.get("layout") == str(key)


def open_plugins(page):
    opened = open_group(page, "View", "查看", "视图")
    items = [item for item in opened[2]["menu"] if not item.get("separator")]
    found = {}
    for item in items:
        view = next((name for name, labels in VIEWS.items() if title(item) in labels), None)
        if not view:
            continue
        assert view not in found, f"Ambiguous command: {item['label']}"
        assert item["enabled"] and item.get("id") and not item.get("items"), item
        found[view] = item
    missing = VIEWS.keys() - OPTIONAL - found.keys()
    assert not missing, (missing, [title(item) for item in items])
    return opened, found


def exercise(page, api, output, report):
    frames = {}
    start = time.monotonic()

    def trace(event, status=None):
        route = urlsplit(event.url).path.rsplit("/", 1)[-1]
        if route in ("acquire", "release", "window", "windows", "menu") and event.url.startswith(API):
            report["network"].append([round(1000 * (time.monotonic() - start)), route, status or "request"])
        if route == "frame" and status == 200 and event.url.startswith(API):
            frames[dict(parse_qsl(urlsplit(event.url).query))["id"]] = event.headers["x-frame"]

    page.on("request", trace)
    page.on("response", lambda reply: trace(reply, reply.status))
    page.set_default_timeout(12000)
    page.goto(ORIGIN + "/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    expect(page.locator("#biglyDesktopTabLink")).to_be_visible()
    expect(page.locator("#biglyNavigationTree .bn-main").first).to_be_visible()
    before = selected(api)
    opened, commands = open_plugins(page)
    # Poll an open menu once without rebuilding its SWT items or changing targets.
    with page.expect_response(lambda r: refresh_reply(r, opened[2]["popup"]), timeout=4500) as updated:
        page.screenshot(path=output / "plugins.png")
    assert updated.value.status == 200 and "version" in updated.value.json()
    report["notRegistered"] = sorted(OPTIONAL - commands.keys())
    if report["notRegistered"]:
        print("Optional views not registered:", report["notRegistered"])
    # Ensure even the first click must change the real selection.
    # Leave the optional device-manager view for last so an embedded host
    # missing its registration still produces evidence for the other entries.
    order = sorted(commands, key=lambda view: (
        view == "DiskOps", view == "SwarmDiscoveries", any(matches(row, view) for row in before)))
    for index, view in enumerate(order, 1):
        if index > 1:
            frames.clear()
            opened, commands = open_plugins(page)
        item = commands[view]
        print("Clicking", title(item))
        choose(page, opened, item)
        window = page.locator(".bb-desk-window:has(.bb-win-menubar button)").first
        picture = window.locator(".bb-swt-picture")
        expect(picture.locator(":scope > :is(img,canvas)")).to_be_visible(timeout=12000)

        limit = time.monotonic() + 7
        while True:
            rows = selected(api)
            if len(rows) == 1 and matches(rows[0], view):
                break
            assert time.monotonic() < limit, (view, [(row["label"], row["layout"]) for row in rows])
            page.wait_for_timeout(150)
        state = page.request.get(API + "desktop/status").json()
        assert state["owned"] and state["control"], state
        # This plugin can display its first-use dialog after selecting the
        # underlying MDI entry. Never interact with the dialog's client area.
        if view == "SwarmDiscoveries":
            page.wait_for_timeout(800)
        windows = page.request.get(API + "desktop/windows").json()
        main = next(w for w in windows if w["main"])
        assert not main["minimized"], main["title"]
        welcome = next((w for w in windows if not w["main"] and w["title"] in VIEWS["SwarmDiscoveries"]), None)
        assert not main["blocked"] or (view == "SwarmDiscoveries" and welcome), main["title"]

        # Request a new frame after the selection is observable so a picture
        # captured before a delayed host callback cannot be the only evidence.
        def refreshed(response):
            url = urlsplit(response.url)
            query = dict(parse_qsl(url.query))
            return url.path.endswith("/desktop/frame") and query.get("id") == main["id"] and query.get("force") == "true"

        if view == "SwarmDiscoveries":
            # The dialog covers the main window's manual refresh button. Use
            # the real WebP already displayed and leave both choices untouched.
            if welcome:
                welcome_title = page.locator(".bb-win-title strong").filter(has_text=re.compile("^" + re.escape(welcome["title"]) + "$"))
                popup = page.locator(".bb-desk-window").filter(has=welcome_title)
                expect(popup.locator(".bb-swt-picture > :is(img,canvas)")).to_be_visible()
                report["welcome"] = {"title": welcome["title"], "frame": frames[welcome["id"]], "accepted": False}
            frame_id = frames[main["id"]]
        else:
            picture.hover()
            with page.expect_response(refreshed) as frame:
                picture.locator(".bb-swt-refresh").click()
            update = frame.value
            assert update.status in (200, 204) and update.headers.get("x-frame"), update.status
            update.finished()
            frame_id = update.headers["x-frame"]
        page.mouse.move(1, 1)
        page.wait_for_timeout(400)
        shot = f"{index:02d}-{view}.png"
        page.screenshot(path=output / shot)
        report["opened"].append({"menu": item["label"], "view": view, "selected": rows[0]["label"],
                                 "frame": frame_id, "screenshot": shot})
        print("PASS", view, "selected", rows[0]["label"], "frame", frame_id)
        if view == "SwarmDiscoveries" and welcome and welcome["closable"]:
            popup.locator(".bb-win-close").click()
            expect(popup).to_have_count(0)
        page.locator(".bb-desk-exit").click()
        expect(page.locator("#biglyDesktop")).to_have_count(0)
        expect(page.locator("#torrentsTableDiv")).to_be_visible()
        expect(page.locator("#biglybtMenu")).to_be_visible()
        limit = time.monotonic() + 4
        while page.request.get(API + "desktop/status").json()["owned"]:
            assert time.monotonic() < limit, "Exit did not release desktop control"
            page.wait_for_timeout(100)
    page.screenshot(path=output / "returned.png")


def main():
    client = Client(ROOT, PORT)  # checks the isolated marker and actual server save path
    output = ROOT / "plugin-views" / uuid4().hex[:10]
    output.mkdir(parents=True)
    report = {"opened": [], "errors": [], "network": [], "passed": False}
    print("Evidence", output)
    try:
        api = bridge(client)
        state = api.call("desktop/status", get=True)
        assert state["available"] and state["forwarding"] and state["control"] and not state["busy"], state
        with sync_playwright() as runner:
            browser = runner.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1560, "height": 940})
            page.on("pageerror", lambda e: report["errors"].append(e.stack))
            try:
                exercise(page, api, output, report)
                assert not report["errors"], report["errors"]
                report["passed"] = True
                print("PASS", len(report["opened"]), "plugin views and return to WebUI")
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
