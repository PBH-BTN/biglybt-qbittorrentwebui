"""Real SWT Link/Label clicks in a dedicated child of the local 29836 fixture.

Only the test child is exercised. Its listeners write markers and cannot launch
the OS browser. Chromium intercepts every external URL before network access.
"""
import json
import os
from urllib.parse import parse_qsl, urlsplit

from playwright.sync_api import expect, sync_playwright

from check_swt_controls import wait_for
from check_swt_views import ROOT, PORT, ORIGIN


BASE = "https://links.invalid/"


def command(action):
    path = ROOT / "swt-cmd"
    with path.open("x", encoding="utf-8") as f:
        f.write(action)
    wait_for(lambda: not path.exists(), "SWT did not accept the test command")


def modified(path):
    return path.stat().st_mtime_ns if path.exists() else None


def click_reply(response):
    if not urlsplit(response.url).path.endswith("/desktop/input"):
        return False
    params = dict(parse_qsl(response.request.post_data or ""))
    events = json.loads(params["batch"]) if "batch" in params else [params]
    return response.status != 200 or any(e.get("type") == "up" for e in events)


def batch(page, output):
    """Two links followed by unrelated events must survive the same input batch."""
    endpoint = ORIGIN + "/api/biglybt/v1/desktop/"

    def post(action, **data):
        response = page.request.post(endpoint + action, form=data, headers={"Origin": ORIGIN})
        assert response.status == 200, (action, response.status, response.text())
        return response.json()

    assert post("acquire")["owned"]
    try:
        items = page.request.get(endpoint + "windows").json()
        target, = [w["id"] for w in items if w["title"] == "Link fixture"]
        image = page.request.get(endpoint + "frame", params={"id": target})
        assert image.status == 200 and image.headers["content-type"].startswith("image/webp")
        (output / "fixture.webp").write_bytes(image.body())
        frame = image.headers["x-frame"]
        events = [("focus", 0), ("down", 66), ("up", 66), ("down", 110), ("up", 110),
                  ("move", 146), ("blur", 0)]
        data = [dict(type=t, frame=frame, seq=i, x=40, y=y, button=0)
                for i, (t, y) in enumerate(events, start=1)]
        result = post("input", id=target, batch=json.dumps(data))
        assert result == {"url": BASE + "label", "urls": [BASE + "label", BASE + "about"]}, result
        print("PASS input batch preserves two links after move and blur")
        return result
    finally:
        post("release")


def run(page, output):
    captured, errors, results = [], [], []
    callback = ROOT / "link-host-attempt"
    before = modified(callback)

    def intercept(route):
        if route.request.url.startswith(ORIGIN + "/"):
            route.continue_()
        elif route.request.url.startswith(BASE):
            if route.request.is_navigation_request():
                captured.append(route.request.url)
            route.fulfill(body="Intercepted locally", content_type="text/plain")
        else:
            route.abort()

    page.context.route("**/*", intercept)
    page.on("pageerror", lambda error: errors.append(error.stack))
    page.set_default_timeout(9000)
    page.goto(ORIGIN + "/")
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    page.locator("#biglyDesktopTabLink").wait_for()
    batch_result = batch(page, output)
    assert modified(callback) == before
    page.click("#biglyDesktopTabLink")
    title = "Link fixture"
    task = page.locator(".bb-desk-tasks button").filter(has_text=title)
    task.click()
    child = page.locator(".bb-desk-window").filter(has_text=title)
    image = child.locator(".bb-swt-picture > :is(img,canvas)")
    expect(image).to_be_visible()
    page.wait_for_timeout(400)
    page.screenshot(path=output / "fixture.png")

    def point(x, y):
        return image.evaluate("""(img, xy) => {
            const rect = img.getBoundingClientRect();
            return [rect.x + rect.width * xy[0] / (img.naturalWidth || img.width),
                    rect.y + rect.height * xy[1] / (img.naturalHeight || img.height)];
        }""", [x, y])

    def click(name, x, y, button="left", drag=None, status=200):
        # Closing a new tab can restore the main shell above this NO_FOCUS child.
        # Check the actual rendered recipient before sending any pointer input.
        if not page.evaluate("""xy => document.elementFromPoint(...xy)?.closest(".bb-desk-window")
                ?.textContent.includes("Link fixture")""", point(x, y)):
            task.click()
        page.wait_for_function("""xy => document.elementFromPoint(...xy)?.closest(".bb-desk-window")
                ?.textContent.includes("Link fixture")""", arg=point(x, y))
        with page.expect_response(click_reply) as replied:
            if drag:
                page.mouse.move(*point(x, y))
                page.mouse.down()
                page.mouse.move(*point(*drag))
                page.mouse.up()
            else:
                page.mouse.click(*point(x, y), button=button)
        response = replied.value
        assert response.status == status, (name, response.status, response.text())
        result = response.json() if status == 200 else {}
        results.append({"name": name, "status": response.status, "result": result})
        assert modified(callback) == before, "A link listener ran on the SWT host"
        return result

    def positive(name, x, y):
        url = BASE + name
        with page.expect_popup(timeout=4000) as opened:
            result = click(name, x, y)
            assert result.get("url") == url, (name, result)
        popup = opened.value
        try:
            popup.wait_for_url(url)
            expect(popup.locator("body")).to_have_text("Intercepted locally")
            assert popup.evaluate("window.opener === null && document.referrer === ''")
            if name == "first":
                popup.screenshot(path=output / "intercepted.png")
        finally:
            popup.close()
        fallback = page.locator(".bb-swt-links a")
        expect(fallback).to_have_attribute("href", url)
        assert fallback.evaluate("""a => a.target === "_blank"
            && a.relList.contains("noopener") && a.relList.contains("noreferrer")""")
        page.screenshot(path=output / (name + ".png"))
        page.locator("#biglybtNotice .bb-x").click()
        print("PASS", name, "opens only in the WebUI browser")

    def negative(name, *args, **kwargs):
        count = len(captured)
        payload = click(name, *args, **kwargs)
        assert "url" not in payload and "urls" not in payload, (name, payload)
        page.wait_for_timeout(180)
        assert len(captured) == count and len(page.context.pages) == 1, name
        expect(page.locator(".bb-swt-links a")).to_have_count(0)
        print("PASS", name, "does not open a link")

    # Derive the two actual underlined spans from native pixels. Host font
    # size and DPI change the gap, unlike the fixed control coordinates.
    spans = image.evaluate("""img => {
        const canvas = document.createElement('canvas');
        canvas.width = img.naturalWidth || img.width;
        canvas.height = img.naturalHeight || img.height;
        const ctx = canvas.getContext('2d');
        ctx.drawImage(img, 0, 0);
        const pixels = ctx.getImageData(0, 20, canvas.width, 28).data;
        const spans = [];
        for (let y=0; y<28; y++) {
            let start = null;
            for (let x=20; x<=465; x++) {
                const i = 4 * (y*canvas.width+x);
                if (x < 465 && pixels[i+2] - pixels[i] > 60 && pixels[i+3] > 128) {
                    start ??= x;
                } else if (start !== null) {
                    if (x - start > 30) spans.push([start,x-1]);
                    start = null;
                }
            }
            if (spans.length === 2) break;
        }
        return spans;
    }""")
    assert len(spans) == 2, spans
    first, second = ((start + end) // 2 for start, end in spans)
    positive("first", first, 28)
    positive("second", second, 28)
    positive("label", 40, 66)
    positive("about", 40, 110)
    negative("plain text", (spans[0][1] + spans[1][0]) // 2, 28)
    negative("link blank", (spans[1][1] + 465) // 2, 28)
    negative("label blank", 400, 66)
    negative("about blank", 400, 110)
    negative("credentials", 40, 142)
    negative("right click", 40, 110, button="right")
    negative("drag away", first, 28, drag=(second, 28))
    button = ROOT / "link-button"
    old = modified(button)
    negative("ordinary button", 60, 220)
    wait_for(lambda: modified(button) != old and button.read_text() == "clicked", "Button not delivered")
    negative("disabled", 40, 180, status=403)
    assert not errors, errors
    assert captured == [BASE + suffix for suffix in ("first", "second", "label", "about")]
    (output / "report.json").write_text(json.dumps({"navigation": captured, "batch": batch_result, "events": results,
        "hostLaunchAttempts": 0, "pageErrors": errors}, indent=2), encoding="utf-8")
    print("PASS no host launch callbacks and no page errors")


def main():
    if PORT != 29836 or ROOT.name != "swt" or not (ROOT / "isolated").is_file():
        raise RuntimeError("Only the isolated 29836 SWT fixture is supported")
    output = ROOT / "link-checks" / os.urandom(6).hex()
    output.mkdir(parents=True)
    print("Evidence", output, flush=True)
    command("link-fixture")
    try:
        with sync_playwright() as pw:
            browser = pw.chromium.launch(headless=True)
            page = browser.new_page(viewport={"width": 1400, "height": 850}, service_workers="block")
            try:
                run(page, output)
            except Exception:
                page.screenshot(path=output / "failure.png")
                raise
            finally:
                page.request.post(ORIGIN + "/api/v2/auth/logout", headers={"Origin": ORIGIN})
                browser.close()
    finally:
        command("link-done")


if __name__ == "__main__":
    main()
