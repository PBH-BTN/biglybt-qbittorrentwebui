"""Drive the real SWT fixture via Chromium. Keep a second, idle window open.
Run from the repository root after starting tools/start-host.ps1 -Name swt.
"""
import json
import time
from pathlib import Path

from playwright.sync_api import sync_playwright


root = Path(".verification/swt")
assert (root / "isolated").is_file()
output = root / "paint-checks" / str(time.time_ns())
output.mkdir(parents=True)
with sync_playwright() as ctx:
    browser = ctx.chromium.launch()
    page = browser.new_page(viewport={"width": 1350, "height": 800})
    page.set_default_timeout(6000)
    page.goto("http://127.0.0.1:29836/")
    page.fill("#username", "admin")
    page.fill("#password", (root / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    page.click("#biglyDesktopTabLink")
    try:
        page.locator(".bb-desk-window .bb-swt-picture > :is(img,canvas)").nth(1).wait_for()
        page.wait_for_timeout(450)
        page.evaluate("""() => {
            const [main, child] = document.querySelectorAll(".bb-desk-window .bb-swt-picture");
            const log = window.paintLog = {times: [], blank: 0, child: 0, start: performance.now()};
            function presented(target) {
                const img = target.querySelector("img,canvas");
                if (!img || (img instanceof HTMLImageElement && (!img.naturalWidth || !img.complete)))
                    log.blank++;
                else if (target === main) log.times.push(performance.now());
                else log.child++;
            }
            for (const box of [main, child])
                new MutationObserver(() => presented(box)).observe(box,{childList:true});
            const draw = CanvasRenderingContext2D.prototype.drawImage;
            CanvasRenderingContext2D.prototype.drawImage = function(...args) {
                const result = draw.apply(this,args);
                if (main.contains(this.canvas)) presented(main);
                if (child.contains(this.canvas)) presented(child);
                return result;
            };
        }""")
        for _ in range(38):
            if not (root / "swt-cmd").exists():
                (root / "swt-cmd").write_text("repaint")
            page.wait_for_timeout(44)
        page.wait_for_timeout(750)
        # The fixture paints a red/blue rectangle and records the host's last state.
        result = page.evaluate("""() => {
            const img = document.querySelector(".bb-desk-window .bb-swt-picture > :is(img,canvas)");
            const ctx = document.createElement("canvas").getContext("2d");
            ctx.drawImage(img, -320, -75);
            const [r, g, b] = ctx.getImageData(0,0,1,1).data;
            return {...paintLog, red: r > b};
        }""")
        result["host"] = int((root / "painted").read_text().strip())
        times = result["times"]
        result["minInterval"] = min((b - a for a, b in zip(times, times[1:])), default=0)
        page.screenshot(path=output / "burst.png")
        (output / "summary.json").write_text(json.dumps(result, indent=2))
        print(result, output)
        assert not result["blank"] and not result["child"]
        assert result["red"] == bool(result["host"] % 2)
        # The observer runs a fraction of a millisecond after the actual swap.
        assert len(times) >= 6 and result["minInterval"] >= 199 and times[0] - result["start"] < 600
    finally:
        page.click(".bb-desk-exit")
        page.wait_for_timeout(450)
        browser.close()
