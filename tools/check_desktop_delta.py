"""Check the packaged WebUI's frame compositor against a synthetic SWT window.

Start the isolated primary fixture first. Only desktop API responses are mocked.
"""
import base64
from urllib.parse import parse_qsl, urlsplit

from playwright.sync_api import sync_playwright

from check_desktop_browser import Desktop, REFRESH, ROOT, RUN, WEB, until


class DeltaDesktop(Desktop):
    def __init__(self, page):
        super().__init__(page)
        self.page = page
        self.windows = [dict(self.window("main", "Synthetic WebP updates", True), active=True,
                             width=800, height=400)]
        self.requests, self.polls, self.bases = [], [], []

    def prepare_pixels(self):
        # Compare all pixels against the decoded WebPs, not the pre-compression
        # colours. Typed array copies replace alpha independently of drawImage.
        encoded = self.page.evaluate("""async () => {
            const expected = new Uint32Array(800 * 400);
            function pixels(source) {
                const c = document.createElement("canvas");
                c.width = source.naturalWidth || source.width;
                c.height = source.naturalHeight || source.height;
                const ctx = c.getContext("2d");
                ctx.drawImage(source, 0, 0);
                return new Uint32Array(ctx.getImageData(0, 0, c.width, c.height).data.buffer);
            }
            const images = {}, urls = {};
            for (const [name, width, height, colour, label] of [
                ["full", 800, 400, "#204874", "Full frame"],
                ["reset", 800, 400, "#433478", "Resynchronised"],
                ["left", 272, 176, "#9e410b", "Transparent cutout"],
                ["right", 240, 136, "#126857", "Second update"]
            ]) {
                const c = document.createElement("canvas");
                c.width = width;
                c.height = height;
                const ctx = c.getContext("2d");
                ctx.fillStyle = colour;
                ctx.fillRect(0, 0, width, height);
                ctx.fillStyle = "white";
                ctx.font = "20px sans-serif";
                ctx.fillText(label, 24, 39);
                if (name === "left") ctx.clearRect(24, 64, 224, 88);
                const image = new Image();
                image.src = c.toDataURL("image/webp", 0.94);
                await image.decode();
                images[name] = {width, height, data: pixels(image)};
                urls[name] = image.src.split(",")[1];
            }
            window.checkPixels = (element, [name, x, y]) => {
                if (name) {
                    const {width, height, data} = images[name];
                    for (let i = 0; i < height; i++)
                        expected.set(data.subarray(i * width, (i + 1) * width), (i + y) * 800 + x);
                }
                const actual = pixels(element);
                const i = expected.findIndex((value, index) => actual[index] !== value);
                if (i >= 0) return {x: i % 800, y: Math.floor(i / 800), expected: expected[i], actual: actual[i]};
                return null;
            };
            return urls;
        }""")
        self.webp = {name: base64.b64decode(data) for name, data in encoded.items()}

    def handle(self, route):
        url = urlsplit(route.request.url)
        if url.path.endswith("/frame"):
            self.requests.append((dict(parse_qsl(url.query)), route))
        elif url.path.endswith("/changes"):
            self.polls.append((dict(parse_qsl(url.query))["since"], route))
        else:
            super().handle(route)

    def refresh(self):
        self.page.locator(".bb-win-content .bb-swt-picture").hover()
        self.page.locator(REFRESH).click()

    def reply(self, base, version, name, x=0, y=0, *, wrong_base=None):
        until(self.page, lambda: self.requests, 3)
        data, route = self.requests.pop(0)
        self.bases.append(data.get("base"))
        assert data["id"] == "main" and data.get("base") == str(base), (base, data, self.bases)
        reference = 0 if name in ("full", "reset") else base
        headers = {"X-Frame": str(version), "X-Paint": str(1000 + version),
                   "X-Width": "800", "X-Height": "400", "X-Left": str(x), "X-Top": str(y),
                   "X-Base": str(reference if wrong_base is None else wrong_base)}
        body = self.webp.get(name, b"invalid WebP") if name else b""
        route.fulfill(status=200 if name else 204, content_type="image/webp", headers=headers, body=body)

    def displayed(self, version, name, x=0, y=0):
        # The next long poll must acknowledge this paint, including on HTTP 204.
        def subscribed():
            if not self.polls:
                return False
            if self.polls[0][0] == f"main:{1000 + version}":
                return True
            self.polls.pop(0)[1].fulfill(json={"ids": []})
            return False

        until(self.page, subscribed, 3)
        self.tag = "img" if name in ("full", "reset") else "canvas"
        self.compare(name, x, y)

    def compare(self, name=None, x=0, y=0):
        surface = self.page.locator(".bb-win-content .bb-swt-picture > :is(img,canvas)")
        assert surface.count() == 1 and surface.is_visible()
        assert surface.evaluate("e => [e.localName, e.naturalWidth || e.width, e.naturalHeight || e.height]") == [
            self.tag, 800, 400]
        mismatch = surface.evaluate("(element, args) => window.checkPixels(element, args)", [name, x, y])
        assert mismatch is None, mismatch


def check(page, desktop):
    page.route("**/api/biglybt/v1/desktop/**", desktop.handle)
    page.goto(WEB)
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    page.wait_for_selector("#biglyDesktopTabLink")
    desktop.prepare_pixels()
    page.click("#biglyDesktopTabLink")
    desktop.reply(0, 101, "full")
    desktop.displayed(101, "full")
    for version, name, x, y in [(102, "left", 64, 96), (103, "right", 464, 208)]:
        desktop.refresh()
        desktop.reply(version - 1, version, name, x, y)
        desktop.displayed(version, name, x, y)
    page.screenshot(path=ROOT / f"desktop-delta-composite-{RUN}.png")
    print("PASS mock full frame and two patches, all 320000 pixels including transparent replacement")

    for version, bad, replacement in [
        (104, dict(name="right", x=36, y=40, wrong_base=101), "reset"),
        (106, dict(name="left", x=700, y=300), "full"),
        (108, dict(name="corrupt", x=64, y=96), "reset"),
    ]:
        desktop.refresh()
        desktop.reply(version - 1, version, **bad)
        # Hold the automatically requested full frame to inspect the previous
        # surface before the browser has any replacement pixels available.
        until(page, lambda: desktop.requests, 3)
        desktop.compare()
        desktop.reply(0, version + 1, replacement)
        desktop.displayed(version + 1, replacement)
    page.screenshot(path=ROOT / f"desktop-delta-reset-{RUN}.png")
    print("PASS automatic base=0 recovery from stale reference, overflowing rectangle and undecodable WebP")

    desktop.refresh()
    desktop.reply(109, 110, "left", 120, 80)
    desktop.displayed(110, "left", 120, 80)
    desktop.refresh()
    desktop.reply(110, 111, None)
    desktop.displayed(111, None)
    size = page.locator(".bb-swt-picture > canvas").bounding_box()
    assert abs(size["width"] - 800) > 10, size
    page.mouse.click(size["x"] + size["width"] * 0.75, size["y"] + size["height"] * 0.625)
    until(page, lambda: any(item["type"] == "up" for item in desktop.inputs))
    down = next(item for item in desktop.inputs if item["type"] == "down")
    assert down["frame"] == "111" and abs(int(down["x"]) - 600) <= 1 and abs(int(down["y"]) - 250) <= 1, down
    desktop.reply(111, 112, None)
    desktop.displayed(112, None)
    page.click(".bb-desk-exit")
    print("PASS 204 keeps pixels and advances frame, paint and input coordinates", down["x"], down["y"])


def main():
    print("Screenshot run", RUN)
    with sync_playwright() as runner:
        browser = runner.chromium.launch(headless=True)
        page = browser.new_page(viewport={"width": 1440, "height": 900})
        page.set_default_timeout(8000)
        errors = []
        page.on("pageerror", lambda error: errors.append(error.stack))
        desktop = DeltaDesktop(page)
        try:
            check(page, desktop)
            assert not errors, errors
        except Exception:
            print("Requested bases", desktop.bases, "browser errors", errors)
            page.screenshot(path=ROOT / f"desktop-delta-failure-{RUN}.png")
            raise
        finally:
            browser.close()


if __name__ == "__main__":
    main()
