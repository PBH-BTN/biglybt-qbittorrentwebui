"""Playwright checks for primary: real headless WebUI, then simulated desktop endpoints.

Only changes the isolated profile and two randomly named, stopped local test torrents.
This deliberately does not assert SWT behavior. Run against the JAR by default or use
--source to intercept the desktop and navigation assets while iterating on the browser code.
"""
import argparse
import base64
import sys
import time
from pathlib import Path
from urllib.parse import parse_qsl, urlsplit
from uuid import uuid4

from playwright.sync_api import sync_playwright

from test_torrents import Client, fixture

ROOT = Path(".verification/primary").resolve()
PORT = 29832
WEB = f"http://127.0.0.1:{PORT}/"
FRAME = ".bb-swt-picture > img"
REFRESH = ".bb-swt-refresh"
RUN = uuid4().hex[:8]


class Desktop:
    def __init__(self, page):
        # Chromium generates an alpha-bearing WebP at twice the logical dimensions.
        encoded = page.evaluate("""() => {
            const canvas = document.createElement('canvas');
            canvas.width = 1600;
            canvas.height = 800;
            const ctx = canvas.getContext('2d');
            ctx.fillStyle = '#397bc7';
            for (let i = 0; i < 50; ++i) ctx.fillRect(20 + i * 31, 230, 28, 320 - (i % 13) * 16);
            ctx.font = '32px sans-serif';
            ctx.fillText('Synthetic WebP · browser checks', 20, 80);
            return canvas.toDataURL('image/webp').split(',')[1];
        }""")
        self.frame = base64.b64decode(encoded)
        self.status = dict(available=True, view=True, input=True, control=True, owned=False,
                           busy=False, signedIn=True, timeout=300, revision=1, maximum=3, level=3)
        self.views = [dict(id="map", label="Piece map"), dict(id="logs", label="Console"),
                      dict(id="extra", label="Blocks", hidden=True)]
        self.windows = [self.window("main", "Main", True), self.window("child", "Child", False)]
        self.inputs, self.opens, self.frames, self.closed, self.actions = [], [], [], [], []
        self.frame_error = None
        self.paints, self.images, self.changes = {}, [], []
        self.released = 0

    @staticmethod
    def window(id_, title, main):
        return dict(id=id_, title=title, main=main, active=not main, parent="" if main else "main",
                    x=0 if main else 500, y=0 if main else 180,
                    width=960 if main else 360, height=540 if main else 240,
                    menus=[dict(id="file", label="File", enabled=True)] if main else [],
                    maximized=False, minimized=False, blocked=False, resizable=True, closable=True)

    def handle(self, route):
        req = route.request
        url = urlsplit(req.url)
        method = url.path.split("/")[-1]
        data = dict(parse_qsl(req.post_data or url.query))
        result = {}
        if method in ("status", "acquire", "release"):
            if method != "status":
                assert req.method == "POST"
                self.status["owned"] = method == "acquire"
                if method == "release":
                    self.released += 1
            result = self.status
        elif method == "views":
            result = self.views
        elif method == "open":
            self.opens.append(data)
            result = {"id": "bound-" + str(len(self.opens))}
        elif method == "close":
            self.closed.append(data["id"])
        elif method == "windows":
            result = self.windows
        elif method == "changes":
            since = dict(pair.rsplit(":", 1) for pair in data["since"].split(","))
            self.changes.append(since)
            result = {"ids": [key for key, value in since.items() if self.paints.get(key, 0) > int(value)]}
        elif method == "frame":
            self.frames.append((time.monotonic(), data))
            if self.frame_error:
                return route.fulfill(status=self.frame_error, body="Failed frame")
            headers = {"X-Frame": str(len(self.frames)), "X-Width": "800", "X-Height": "400"}
            image = self.frame
            if paint := self.paints.get(data["id"]):
                headers["X-Paint"] = str(paint)
                image = self.images[paint % len(self.images)]
            return route.fulfill(content_type="image/webp", body=image, headers=headers)
        elif method == "input":
            assert self.status["owned"] and req.method == "POST"
            self.inputs.append(data)
            if data["type"] == "context":
                result = dict(menu=[dict(label="Options", enabled=True,
                                        items=[dict(id="toggle", label="Toggle", enabled=True)])])
        elif method == "window":
            assert self.status["owned"] and req.method == "POST"
            self.actions.append(data)
            win = next(w for w in self.windows if w["id"] == data["id"])
            action = data["action"]
            if action == "menu":
                assert data["menuId"] == "file"
                if "choice" not in data:
                    result = dict(menu=[dict(id="entry", label="Menu entry", enabled=True)])
            elif action == "close":
                self.windows.remove(win)
            elif action in ("move", "resize"):
                for name in ("x", "y", "width", "height"):
                    if name in data:
                        win[name] = int(data[name])
            else:
                for w in self.windows:
                    w["active"] = w is win
                win["minimized"] = action == "minimize"
                win["maximized"] = action == "maximize"
        else:
            raise AssertionError(method)
        route.fulfill(json=result)


def until(page, check, seconds=8):
    end = time.monotonic() + seconds
    while not check():
        assert time.monotonic() < end, "condition timeout"
        page.wait_for_timeout(50)


def check_order(page):
    page.locator("#Filters_pad #biglyNavigationTree").wait_for()
    page.locator("#desktopFooter #biglyNavigationStatus").wait_for()
    assert page.locator("#torrentsFilterToolbar").is_visible()
    assert page.evaluate("""() => {
        const get = id => document.getElementById(id);
        const controls = ['statusFilterList', 'categoryFilterList', 'tagFilterList', 'trackerFilterList',
                          'biglyNavigationTree', 'desktopFooter', 'DlInfos', 'UpInfos', 'biglyNavigationStatus'];
        const original = window.testControls ??= controls.map(get);
        const before = (a, b) => a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING;
        return controls.every((id, i) => get(id) === original[i] && document.querySelectorAll('#' + id).length === 1)
            && controls.slice(0, 4).every((id, i) => before(get(id), get(controls[i + 1])))
            && before(get('desktopFooter').querySelector('table'), get('biglyNavigationStatus'))
            && get('mainWindowTabsList').lastElementChild.id === 'biglyDesktopTabLink'
            && get('propertiesTabs').lastElementChild.id === 'propBiglyLink'
            && [...document.querySelectorAll('.bb-desk-parents')].every(el =>
                el.firstElementChild.textContent === 'qBittorrent' && el.lastElementChild.textContent === 'BiglyBT');
    }""")


def check_workspace(page):
    page.locator("#biglyDesktop .bb-desk-exit").wait_for()
    for selector in ("#desktopHeader", "#desktopFooterWrapper", "#mainWindowTabsList", "#filtersColumn",
                     "#biglyNavigationTree", "#biglyNavigationStatus", "#pageWrapper", "#torrentsFilterToolbar"):
        assert not page.locator(selector).is_visible(), selector
    assert not page.locator("#biglyDesktop .bn-tree, #biglyDesktop .bn-status").count()
    assert page.evaluate("""() => {
        const area = document.querySelector('#biglyDesktop .bb-desk-viewport').getBoundingClientRect();
        return area.width === innerWidth && area.height >= innerHeight - 70 && area.bottom === innerHeight;
    }""")


def headless(page, name):
    page.goto(WEB)
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    page.wait_for_selector("#biglyDesktopTabLink")
    page.locator("#torrentsTableDiv tbody tr").filter(has_text=name).first.click()
    check_order(page)
    for tab, table in [("Files", "Files"), ("Peers", "Peers"), ("Trackers", "Trackers")]:
        page.click(f"#prop{tab}Link")
        box = page.locator(f"#torrent{table}TableDiv").bounding_box()
        assert box and box["width"] > 600 and box["height"] > 200, (tab, box)
    page.click("#propGeneralLink")
    page.locator("#stopped_filter .link").click()
    page.click("#propBiglyLink")
    page.get_by_text("No SWT interface attached.").wait_for()
    page.screenshot(path=ROOT / f"desktop-transfers-{RUN}.png")
    page.click("#biglyDesktopTabLink")
    page.locator("#biglyDesktop .bb-desk-message").filter(has_text="No SWT").wait_for()
    assert page.locator(FRAME).count() == 0
    check_workspace(page)
    page.screenshot(path=ROOT / f"desktop-headless-{RUN}.png")
    page.click(".bb-desk-exit")
    page.wait_for_selector("#mainColumn")
    check_order(page)
    assert page.locator("#propBiglyLink.selected").count() == 1
    assert page.locator("#stopped_filter.selectedFilter").count() == 1
    page.locator("#all_filter .link").click()
    page.click("#propGeneralLink")
    print("PASS real headless mode, native details, isolated control mode, restored filters, tab and status order")


def check_tabs(page, desktop, torrents):
    row = lambda token: page.locator("#torrentsTableDiv tbody tr").filter(has_text=token).first
    name, tid = torrents[0]
    row(name).click()
    page.click("#propBiglyLink")
    page.wait_for_selector(FRAME)
    assert desktop.opens[-1]["hash"] == tid
    assert desktop.opens[-1]["id"] == "map"
    image = page.locator(".bb-swt-picture")
    assert page.locator(FRAME).evaluate("""img => {
        const c = document.createElement('canvas').getContext('2d');
        c.drawImage(img, 0, 0);
        return img.naturalWidth === 1600 && c.getImageData(0, 0, 1, 1).data[3] === 0;
    }""")
    assert not page.locator(REFRESH).is_visible()
    until(page, lambda: len(desktop.frames) >= 2)
    interval = desktop.frames[1][0] - desktop.frames[0][0]
    assert 4.5 < interval < 5.7, interval
    image.hover()
    refresh = page.locator(REFRESH)
    refresh.wait_for()
    frame_box, refresh_box = image.bounding_box(), refresh.bounding_box()
    assert 0 <= frame_box["x"] + frame_box["width"] - refresh_box["x"] - refresh_box["width"] < 12
    assert 0 <= refresh_box["y"] - frame_box["y"] < 12
    refresh.click()
    until(page, lambda: len(desktop.frames) >= 3)
    assert desktop.frames[-1][1].get("force") == "true"
    page.wait_for_timeout(150)
    initial = page.locator(FRAME).get_attribute("src")
    desktop.frame_error = 503
    refresh.click()
    page.get_by_text("Failed frame", exact=False).wait_for()
    assert page.locator(FRAME).get_attribute("src") == initial
    desktop.frame_error = None
    refresh.click()
    page.get_by_text("Failed frame", exact=False).wait_for(state="detached")
    page.mouse.move(1, 1)
    assert not refresh.is_visible()
    image.click()
    until(page, lambda: any(e["type"] == "up" for e in desktop.inputs))
    down = next(e for e in desktop.inputs if e["type"] == "down")
    assert abs(int(down["x"]) - 400) < 3 and abs(int(down["y"]) - 200) < 3
    assert [e["type"] for e in desktop.inputs][:3] == ["focus", "down", "up"]
    page.keyboard.press("Control+a")
    page.keyboard.type("abcXYZ")
    cdp = page.context.new_cdp_session(page)
    cdp.send("Input.imeSetComposition", {"text": "拼", "selectionStart": 1, "selectionEnd": 1})
    cdp.send("Input.insertText", {"text": "拼音"})
    page.mouse.wheel(0, 120)
    image.dblclick()
    page.mouse.down()
    page.mouse.move(1, 1, steps=5)
    page.mouse.up()
    image.click(button="right")
    page.locator(".bb-desk-menu").get_by_text("Options").click()
    page.locator(".bb-desk-menu").get_by_text("Toggle").click()
    until(page, lambda: any(e.get("item") == "toggle" for e in desktop.inputs))
    assert [e["text"] for e in desktop.inputs if e["type"] == "text"] == [*list("abcXYZ"), "拼音"], desktop.inputs
    assert {"keydown", "keyup", "double", "move", "wheel", "blur"} <= {e["type"] for e in desktop.inputs}
    seq = [int(e["seq"]) for e in desktop.inputs]
    assert sorted(set(seq)) == seq
    page.keyboard.press("Shift+Escape")
    page.wait_for_timeout(200)
    count = len(desktop.inputs)
    page.keyboard.press("j")
    page.wait_for_timeout(200)
    assert len(desktop.inputs) == count
    page.screenshot(path=ROOT / f"desktop-mock-tab-{RUN}.png")
    page.locator("#propBigly").get_by_text("Show hidden tabs").click()
    page.locator("#propBigly").get_by_text("Blocks", exact=True).click()
    until(page, lambda: desktop.opens[-1]["id"] == "extra")
    assert "bound-1" in desktop.closed
    row(torrents[1][0]).click()
    until(page, lambda: desktop.opens[-1]["hash"] == torrents[1][1])
    desktop.views.pop()
    until(page, lambda: desktop.opens[-1]["id"] == "map")
    assert "bound-3" in desktop.closed
    print(f"PASS mock WebP alpha, refresh {interval:.2f}s, keyboard/IME/context/drag, dynamic rebind")
    page.click("#propFilesLink")
    page.locator("#torrentFilesTableDiv tbody tr:visible").first.click()
    page.locator("#propFiles .bb-desk-parents").get_by_text("BiglyBT").click()
    until(page, lambda: desktop.opens[-1]["scope"] == "file")
    assert desktop.opens[-1]["index"] == "0"
    for tab in ("search", "rss"):
        page.click(f"#{tab}TabLink")
        page.locator(f"#{tab}TabColumn .bb-desk-parents").get_by_text("BiglyBT").click()
        until(page, lambda: desktop.opens[-1]["scope"] == tab)
        page.locator(f"#{tab}TabColumn {FRAME}").wait_for()
        page.locator(f"#{tab}TabColumn .bb-desk-parents").get_by_text("qBittorrent").click()
    print("PASS mock file selection, search and RSS views")


def check_windows(page, desktop):
    page.click("#transfersTabLink")
    check_order(page)
    page.click("#biglyDesktopTabLink")
    main = page.locator(".bb-desk-window").filter(has_text="Main")
    child = page.locator(".bb-desk-window").filter(has_text="Child")
    child.locator(FRAME).wait_for()
    main.locator(FRAME).wait_for()
    page.screenshot(path=ROOT / f"desktop-mock-windows-{RUN}.png")
    check_workspace(page)
    assert main.bounding_box()["width"] > 1300
    menu = main.locator(".bb-win-menubar")
    assert menu.bounding_box()["height"] >= 24
    assert not child.locator(".bb-win-menubar").is_visible()
    menu.get_by_text("File", exact=True).click()
    page.locator(".bb-desk-menu").get_by_text("Menu entry").click()
    until(page, lambda: any(a.get("choice") == "entry" for a in desktop.actions))
    page.locator(".bb-desk-tools").get_by_title("Full screen").click()
    page.wait_for_function("!!document.fullscreenElement")
    check_workspace(page)
    page.locator(".bb-desk-tools").get_by_title("Full screen").click()
    page.wait_for_function("!document.fullscreenElement")
    child.locator(".bb-swt-picture").click()
    until(page, lambda: desktop.inputs[-1]["id"] == "child")
    page.locator(".bb-desk-tools select").select_option("0.75")

    def drag(handle, dx, dy):
        handle.hover()
        box = handle.bounding_box()
        page.mouse.down()
        page.mouse.move(box["x"] + box["width"] / 2 + dx, box["y"] + box["height"] / 2 + dy, steps=5)
        page.mouse.up()

    drag(child.locator("strong"), 30, -15)
    until(page, lambda: desktop.actions and desktop.actions[-1]["action"] == "move")
    assert int(desktop.actions[-1]["x"]) == 540, desktop.actions
    drag(child.locator(".bb-win-se"), 30, 15)
    until(page, lambda: desktop.actions[-1]["action"] == "resize")
    assert int(desktop.actions[-1]["width"]) == 400, desktop.actions
    child.get_by_title("Maximize", exact=True).click()
    child.get_by_title("Restore", exact=True).click()
    child.get_by_title("Minimize", exact=True).click()
    child.wait_for(state="hidden")
    page.locator(".bb-desk-tasks").get_by_text("Child").click()
    child.locator(FRAME).wait_for()
    child.get_by_title("Close", exact=True).click()
    child.wait_for(state="detached")
    main.get_by_title("Close", exact=True).click()
    page.locator(".bb-prompt").get_by_text("Cancel", exact=True).click()
    assert not any(e["action"] == "close" and e["id"] == "main" for e in desktop.actions)
    main.locator(".bb-swt-picture").click()
    until(page, lambda: desktop.inputs[-1]["id"] == "main" and desktop.inputs[-1]["type"] == "up")
    desktop.windows[0]["blocked"] = True
    desktop.windows.append({**desktop.window("dialog", "Modal", False), "modal": True})
    modal = page.locator(".bb-desk-window").filter(has_text="Modal")
    modal.locator(FRAME).wait_for()
    modal.locator(".bb-swt-input:focus").wait_for()
    page.screenshot(path=ROOT / f"desktop-mock-modal-{RUN}.png")
    assert main.get_by_title("Close", exact=True).is_disabled()
    desktop.windows.pop()
    desktop.windows[0].update(blocked=False, active=True)
    main.locator(".bb-swt-input:focus").wait_for()
    page.keyboard.press("Shift+Escape")
    page.wait_for_timeout(200)
    desktop.status.update(owned=False, busy=True)
    page.evaluate("document.dispatchEvent(new CustomEvent('biglybt-desktop-change'))")
    page.get_by_text("Read only · In use by another session").wait_for()
    assert page.locator(".bb-swt-input:enabled").count() == 0
    desktop.status.update(control=False, input=False, view=False, busy=False)
    page.evaluate("document.dispatchEvent(new CustomEvent('biglybt-desktop-change'))")
    page.locator(".bb-desk-window").first.wait_for(state="detached")
    page.click(".bb-desk-exit")
    page.wait_for_selector("#mainColumn")
    assert page.locator("#biglyDesktop").count() == 0
    assert page.locator("#desktopFooterWrapper").is_visible()
    check_order(page)
    desktop.windows.clear()
    desktop.status.update(control=True, input=True, view=True)
    page.click("#rssTabLink")
    page.wait_for_selector("#rssView")
    page.click("#biglyDesktopTabLink")
    page.get_by_text("No BiglyBT windows are open.").wait_for()
    page.set_viewport_size({"width": 520, "height": 780})
    check_workspace(page)
    desktop.windows.append(Desktop.window("main", "Main", True))
    main.locator(FRAME).wait_for()
    assert main.bounding_box()["width"] <= 520
    page.screenshot(path=ROOT / f"desktop-mock-narrow-{RUN}.png")
    until(page, lambda: desktop.status["owned"])
    before = desktop.released
    page.click(".bb-desk-exit")
    page.wait_for_selector("#rssView")
    assert page.locator("#rssTabLink.selected").count() == 1
    page.click("#transfersTabLink")
    check_order(page)
    until(page, lambda: desktop.released > before)
    print("PASS mock main/child/modal focus, drag, resize, maximize, restore, minimize, close, read only, revoke and release")


def check_paints(page, desktop):
    """Delay the browser's fetch and decode promises independently of the host."""
    page.set_viewport_size({"width": 1280, "height": 800})
    desktop.windows[:] = [{**Desktop.window("paint-test", "Repaint test", True), "active": True}]
    desktop.paints["paint-test"] = 1
    encoded = page.evaluate("""() => {
        const test = window.paintProbe = { starts: [], swaps: [], pending: 0, peak: 0, blanks: 0, tracking: false };
        new MutationObserver(records => {
            for (const change of records) for (const child of change.addedNodes)
                if (child.matches?.('.bb-win-content .bb-swt-picture > img'))
                    test.swaps.push(performance.now());
        }).observe(document.body, { subtree: true, childList: true });
        const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
        const fetch = window.fetch.bind(window);
        window.fetch = async (input, init) => {
            const url = new URL(input.url || input, location.href);
            if (url.pathname.endsWith('/desktop/changes')) await wait(100);
            if (!url.pathname.endsWith('/desktop/frame') || url.searchParams.get('id') !== 'paint-test')
                return fetch(input, init);
            test.starts.push(performance.now());
            test.peak = Math.max(test.peak, ++test.pending);
            try {
                const response = await fetch(input, init);
                if (test.holdFetch) await new Promise(done => test.releaseFetch = done);
                return response;
            }
            finally { test.pending--; }
        };
        const decode = HTMLImageElement.prototype.decode;
        HTMLImageElement.prototype.decode = async function () {
            if (test.holdDecode && this.src.startsWith('blob:'))
                await new Promise(done => test.releaseDecode = done);
            return decode.call(this);
        };
        const canvas = document.createElement('canvas');
        canvas.width = 800;
        canvas.height = 400;
        const ctx = canvas.getContext('2d');
        test.current = () => {
            const img = [...document.querySelectorAll('.bb-win-content .bb-swt-picture > img')].findLast(img =>
                img.complete && img.naturalWidth && img.offsetWidth && Number(getComputedStyle(img).opacity));
            if (!img) return -1;
            ctx.drawImage(img, 0, 0, 1, 1, 0, 0, 1, 1);
            return ctx.getImageData(0, 0, 1, 1).data[0];
        };
        function sample() {
            if (test.tracking && test.current() < 0) test.blanks++;
            requestAnimationFrame(sample);
        }
        requestAnimationFrame(sample);
        return ['#2563eb', '#d97706'].map((color, i) => {
            ctx.fillStyle = color;
            ctx.fillRect(0, 0, 800, 400);
            ctx.fillStyle = '#fff';
            ctx.font = '20px sans-serif';
            ctx.fillText('Synthetic frame ' + i + ' · renderer checks', 22, 48);
            return canvas.toDataURL('image/webp').split(',')[1];
        });
    }""")
    desktop.images = [base64.b64decode(item) for item in encoded]
    page.click("#biglyDesktopTabLink")
    page.wait_for_function("paintProbe.current() > 180")
    until(page, lambda: any(change.get("paint-test") == "1" for change in desktop.changes), 3)
    page.evaluate("paintProbe.tracking = paintProbe.holdDecode = true")
    desktop.paints["paint-test"] = 2
    page.wait_for_function("!!paintProbe.releaseDecode", timeout=3000)
    picture = page.locator(".bb-win-content .bb-swt-picture")
    picture.hover()
    start = page.evaluate("paintProbe.starts.length")
    for _ in range(3):
        page.locator(".bb-win-content .bb-swt-refresh").click()
    page.wait_for_timeout(320)
    assert page.evaluate("paintProbe.current() > 180 && paintProbe.starts.length") == start
    page.screenshot(path=ROOT / f"desktop-mock-decode-{RUN}.png")
    page.evaluate("paintProbe.holdDecode = false; paintProbe.releaseDecode()")
    page.wait_for_function("paintProbe.current() >= 0 && paintProbe.current() < 100")
    page.wait_for_function("n => paintProbe.starts.length > n", arg=start, timeout=1600)
    page.evaluate("paintProbe.holdFetch = true")
    desktop.paints["paint-test"] = 3
    page.wait_for_function("!!paintProbe.releaseFetch", timeout=3000)
    before = len(desktop.inputs)
    picture.click()
    page.keyboard.type("burst")
    until(page, lambda: any(e.get("text") == "t" for e in desktop.inputs[before:]), 2)
    desktop.paints["paint-test"] = 4
    page.wait_for_timeout(350)
    assert page.evaluate("paintProbe.current() >= 0 && paintProbe.current() < 100 && paintProbe.pending === 1")
    page.evaluate("paintProbe.holdFetch = false; paintProbe.releaseFetch()")
    for version in range(5, 18):
        desktop.paints["paint-test"] = version
        page.keyboard.press("ArrowRight")
        page.wait_for_timeout(55)
    until(page, lambda: any(change.get("paint-test") == "17" for change in desktop.changes), 3)
    page.wait_for_function("paintProbe.current() > 180")
    times, swaps, blanks, peak = page.evaluate("""() => {
        paintProbe.tracking = false;
        return [paintProbe.starts, paintProbe.swaps, paintProbe.blanks, paintProbe.peak];
    }""")
    intervals = [b - a for stamps in (times, swaps) for a, b in zip(stamps, stamps[1:])]
    # A MutationObserver callback runs after the synchronous DOM insertion.
    assert len(swaps) >= 6 and min(intervals) >= 199 and blanks == 0 and peak == 1, (intervals, blanks, peak)
    page.click(".bb-desk-exit")
    print(f"PASS mock repaint, delayed decode/fetch, {len(times)} requests / {len(swaps)} swaps, minimum {min(intervals):.1f} ms, "
          f"{blanks} blank frames and {peak} in flight")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", action="store_true")
    options = parser.parse_args()
    c = Client(ROOT, PORT)
    torrents = []
    try:
        for i in range(2):
            name = f"swt-browser-{i}-{uuid4().hex[:8]}"
            tid, torrent, _ = fixture(name, "http://127.0.0.1:1")
            c.call("add", files={"test.torrent": torrent}, savepath=ROOT / "downloads", stopped="true")
            torrents.append((name, tid))
        with sync_playwright() as runner:
            browser = runner.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1440, "height": 900})
            page.set_default_timeout(8500)
            errors = []
            page.on("pageerror", lambda e: errors.append(e.stack))
            desktop = None
            try:
                if options.source:
                    for module in ("desktop", "navigation"):
                        for ext in ("js", "css"):
                            asset = f"biglybt-{module}.{ext}"
                            page.route("**/" + asset + "*", lambda route, request, file=asset:
                                       route.fulfill(path=Path("tools/biglybt") / file))
                headless(page, torrents[0][0])
                desktop = Desktop(page)
                page.route("**/api/biglybt/v1/desktop/**", desktop.handle)
                page.reload()
                check_tabs(page, desktop, torrents)
                check_windows(page, desktop)
                check_paints(page, desktop)
                assert not errors, errors
            except Exception:
                print("Browser errors", errors)
                if desktop:
                    print("Recent", desktop.inputs[-5:], desktop.opens[-3:], desktop.actions[-3:])
                page.screenshot(path=ROOT / f"desktop-mock-failure-{RUN}.png")
                raise
            finally:
                browser.close()
    finally:
        for name, tid in torrents:
            for row in c.call("info", hashes=tid, get=True):
                if row["hash"] == tid and row["name"] == name:
                    c.call("delete", hashes=tid, deleteFiles="false")
        c.call("auth/logout")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    print("Screenshot run", RUN)
    main()
