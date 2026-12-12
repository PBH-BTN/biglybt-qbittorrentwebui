"""Check real login, main window and Help → About branding on isolated primary.

Run from the repository root with tools/start-host.ps1 -Name primary ready.
Requires Playwright Chromium. Does not substitute assets or API responses.
"""
import json
import os
from pathlib import Path
import re
from urllib.parse import urlsplit
from zipfile import ZipFile

from playwright.sync_api import expect, sync_playwright

from test_torrents import Client


ROOT = Path(".verification/primary").resolve()
PORT = 29832
ORIGIN = f"http://127.0.0.1:{PORT}"
TABS = ("About", "Author", "SpecialThanks", "Translators", "License", "SoftwareUsed")


def check_notices(pane, wrapper, filenames):
    details = pane.locator("details")
    expect(details).to_have_count(len(filenames))
    for item, filename in zip(details.all(), filenames):
        summary = item.locator("summary")
        summary.click()
        expect(item).to_have_js_property("open", True)
        notice = item.locator("pre")
        expect(notice).to_be_visible()
        source = Path("src/main/resources/META-INF", filename).read_text(encoding="utf-8")
        assert notice.text_content().strip() == source.strip(), filename
        assert wrapper.evaluate("el => el.scrollWidth <= el.clientWidth + 1"), filename
        summary.click()
        expect(item).to_have_js_property("open", False)


def check_versions(text):
    jars = list((ROOT / "profile/plugins/qbtwebui").glob("qbtwebui_*.jar"))
    assert len(jars) == 1, jars
    with ZipFile(jars[0]) as jar:
        for component, artifact in (("Javalin", "io.javalin/javalin"),
                                    ("Eclipse Jetty", "org.eclipse.jetty/jetty-server"),
                                    ("Gson", "com.google.code.gson/gson"),
                                    ("Eclipse Angus Mail", "org.eclipse.angus/jakarta.mail"),
                                    ("Activation", "org.eclipse.angus/angus-activation")):
            data = jar.read(f"META-INF/maven/{artifact}/pom.properties").decode()
            version = re.search(r"^version=(.+)$", data, re.M).group(1).strip()
            assert f"{component} {version}" in text, (component, version, text)
        plugin = jar.read("plugin.properties").decode()
        version = re.search(r"^plugin\.version=(.+)$", plugin, re.M).group(1).strip()
        assert re.search(r"BiglyBT WebUI\s+" + re.escape(version), text), text


def logo(element):
    expect(element).to_be_visible()
    assert element.evaluate("""async img => {
        await img.decode();
        return new URL(img.currentSrc).pathname.endsWith('/images/biglybt.svg')
            && img.naturalWidth > 0 && img.naturalHeight > 0;
    }""")


def branding_meta(page):
    expect(page.locator('link[rel="icon"]')).to_have_count(1)
    expect(page.locator('link[rel="icon"]')).to_have_attribute("href", "images/biglybt.svg")
    expect(page.locator('meta[name="description"]')).to_have_attribute("content", "BiglyBT WebUI")
    assert "qbittorrent" not in page.title().lower()


def fits(page, selectors):
    """Check complete control bounds, including the actual clipping ancestors."""
    boxes = page.locator(selectors)
    assert boxes.count()
    clipped = boxes.evaluate_all("""nodes => nodes.flatMap(node => {
        const bounds = node.getBoundingClientRect();
        let left = 0, top = 0, right = innerWidth, bottom = innerHeight;
        for (let p = node.parentElement; p; p = p.parentElement) {
            const style = getComputedStyle(p);
            const box = p.getBoundingClientRect();
            if (style.overflowX !== "visible") {
                left = Math.max(left, box.left + p.clientLeft);
                right = Math.min(right, box.left + p.clientLeft + p.clientWidth);
            }
            if (style.overflowY !== "visible") {
                top = Math.max(top, box.top + p.clientTop);
                bottom = Math.min(bottom, box.top + p.clientTop + p.clientHeight);
            }
        }
        return bounds.width > 0 && bounds.height > 0
            && bounds.left >= left - 1 && bounds.top >= top - 1
            && bounds.right <= right + 1 && bounds.bottom <= bottom + 1
            && node.scrollWidth <= node.clientWidth + 1 ? [] :
            [{name: node.id || node.outerHTML.slice(0, 80), bounds, left, top, right, bottom}];
    })""")
    assert not clipped, clipped


def run(page, lang, info, output):
    zh = lang == "zh_CN"
    errors = []
    page.set_default_timeout(11000)
    page.on("pageerror", lambda e: errors.append(e.stack))
    page.on("response", lambda r: errors.append((r.status, urlsplit(r.url).path)) if r.status >= 400 else None)
    page.on("dialog", lambda d: (errors.append(d.message), d.dismiss()))
    page.goto(ORIGIN + "/")
    expect(page).to_have_title("BiglyBT WebUI")
    branding_meta(page)
    expect(page.locator("html")).to_have_attribute("lang", lang[:2])
    logo(page.locator("#logo img"))
    expect(page.locator("#main h1")).to_have_text("BiglyBT WebUI")
    expect(page.locator('label[for="username"]')).to_have_text("用户名" if zh else "Username")
    expect(page.locator('label[for="password"]')).to_have_text("密码" if zh else "Password")
    expect(page.locator("#loginButton")).to_have_value("登录" if zh else "Login")
    assert "qbittorrent" not in page.locator("body").inner_text().lower()
    for width, height in ((1366, 850), (375, 667)):
        page.set_viewport_size({"width": width, "height": height})
        fits(page, "#main h1, #logo img, #username, #password, #loginButton")
        page.screenshot(path=output / f"login-{lang}-{width}.png")
    page.set_viewport_size({"width": 1366, "height": 850})
    page.fill("#username", "admin")
    page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
    page.click("#loginButton")
    expect(page.locator("#preferencesButton")).to_be_visible()
    version = "BiglyBT " + info["biglybt"]
    expect(page).to_have_title(re.compile(re.escape(version + " WebUI")), timeout=12000)
    branding_meta(page)
    expect(page.locator('meta[name="application-name"]')).to_have_attribute("content", "BiglyBT")
    expect(page.locator("#shutdownLink")).to_have_text("退出 BiglyBT" if zh else "Exit BiglyBT")
    assert "qbittorrent" not in page.locator("#desktopHeader").inner_text().lower()
    page.locator("#desktopNavbar > ul > li").filter(has=page.locator("#aboutLink")).locator(":scope > a").hover()
    logo(page.locator("#aboutLink img"))
    page.screenshot(path=output / f"help-{lang}.png")
    page.click("#aboutLink")
    page.mouse.move(20, 820)

    about = page.locator("#aboutpage")
    title = about.locator(".mochaTitlebar h3")
    expect(title).to_have_text("关于 BiglyBT" if zh else "About BiglyBT")
    assert "images/biglybt.svg" in title.evaluate("el => getComputedStyle(el).backgroundImage")
    expect(about.locator("#biglybtVersion")).to_have_text(version)
    expect(about.locator(".bb-about-header h3")).to_have_text("BiglyBT WebUI")
    logo(about.locator(".bb-about-header img"))
    intro = page.locator("#aboutAboutContent")
    expect(intro.locator("p").first).to_have_text("BiglyBT 是一款免费开源的 BitTorrent 客户端。" if zh else
                                                "BiglyBT is a free, open-source BitTorrent client.")
    assert "qbittorrent" not in intro.locator(".bb-about-header, p, .bb-about-links").evaluate_all(
        "nodes => nodes.map(n => n.innerText).join(' ').toLowerCase()")
    credit = intro.locator(".bb-about-credit")
    expect(credit).to_contain_text("本 WebUI 基于 qBittorrent WebUI 修改而来。" if zh else
                                   "This WebUI is a modified version of the qBittorrent WebUI.")
    expect(credit.locator("a")).to_have_attribute("href", "https://www.qbittorrent.org/")
    expect(page.locator("#aboutTabs > li")).to_have_count(len(TABS))
    fits(page, "#aboutTabs a, #aboutpage .mochaTitlebar h3, .bb-about-header, .bb-about-links, .bb-about-credit")
    page.screenshot(path=output / f"about-{lang}.png")

    snapshots = {"Author": "credits", "License": "license", "SoftwareUsed": "runtime"}
    for tab in TABS[1:] + TABS[:1]:
        link = page.locator(f"#about{tab}Link")
        link.click()
        expect(link).to_have_class(re.compile(r"\bselected\b"))
        pane = page.locator(f"#about{tab}Content")
        expect(pane).to_be_visible()
        expect(about.locator(".aboutTabContent:visible")).to_have_count(1)
        text = pane.inner_text()
        assert "BiglyBT" in text and "QBT_TR(" not in text and "undefined" not in text, tab
        wrapper = about.locator(".mochaContentWrapper")
        assert wrapper.evaluate("el => el.scrollWidth <= el.clientWidth + 1"), ("horizontal clipping", lang, tab)
        if tab in snapshots:
            page.mouse.move(20, 820)
            wrapper.evaluate("el => el.scrollTop = 0")
            expect(title).to_be_visible()
            fits(page, "#aboutTabs a, #aboutpage .mochaTitlebar h3")
        if tab == "Author":
            for credit in ("Ghost_chu", "BiglyBT", "qBittorrent WebUI"):
                assert credit in text, (lang, credit, text)
        if tab == "SoftwareUsed":
            expect(pane.locator("#biglybtRuntime")).to_have_text(info["biglybt"])
            expect(pane.locator("#biglybtJava")).to_have_text(info["java"])
            platform = {"windows": "Windows", "macos": "macOS", "linux": "Linux"}.get(info["platform"], info["platform"])
            expect(pane.locator("#biglybtPlatform")).to_contain_text(platform)
            expect(pane.locator("#biglybtPlatform")).to_contain_text(str(info["bitness"]) + "-bit")
            check_versions(text)
            assert "MooTools " + page.evaluate("window.MooTools.version") in text, text
            assert not re.search(r"MaxMind|\bQt\b|libtorrent|DB-IP", text, re.I), text
            fits(page, "#biglybtRuntime, #biglybtJava, #biglybtPlatform")
        if tab == "License":
            assert "qBittorrent WebUI" in text and re.search(r"GNU\s+(GPL|General Public License)", text, re.I), text
            expect(pane.locator("details[open]")).to_have_count(0)
            first = pane.locator("details").first
            summary = first.locator("summary").first
            expect(summary).to_be_visible()
            expect(summary).to_contain_text(re.compile(r"(GPL|General Public License)\s*[-v ]*\s*2", re.I))
        if tab in snapshots:
            about.screenshot(path=output / f"{snapshots[tab]}-{'zh' if zh else 'en'}.png", animations="disabled")
        if tab == "Author":
            check_notices(pane, wrapper, ["AUTHORS"])
        if tab == "License":
            check_notices(pane, wrapper, ["COPYING.GPLv2", "qBittorrent-COPYING", "COPYING.GPLv3"])

    about.locator(".mochaCloseButton").click()
    expect(about).to_be_hidden()
    assert not errors, errors
    print("PASS", lang, page.title(), "login, logo, credit, six tabs, runtime and bounds", flush=True)


def main():
    client = Client(ROOT, PORT)
    previous = client.call("app/preferences", get=True)["locale"]
    info = client.call("app/buildInfo", get=True)
    output = ROOT / "branding-checks" / os.urandom(6).hex()
    output.mkdir(parents=True)
    print("Screenshots", output, flush=True)
    try:
        with sync_playwright() as ctx:
            browser = ctx.chromium.launch(headless=True)
            for lang in ("en", "zh_CN"):
                client.call("app/setPreferences", json=json.dumps({"locale": lang}))
                page = browser.new_page(viewport={"width": 1366, "height": 850},
                                        locale="zh-CN" if lang == "zh_CN" else "en-US")
                try:
                    run(page, lang, info, output)
                except Exception:
                    page.screenshot(path=output / f"failure-{lang}.png")
                    raise
                finally:
                    page.request.post(ORIGIN + "/api/v2/auth/logout", headers={"Origin": ORIGIN})
                    page.context.close()
            browser.close()
    finally:
        try:
            client.call("app/setPreferences", json=json.dumps({"locale": previous}))
            assert client.call("app/preferences", get=True)["locale"] == previous
        finally:
            client.call("auth/logout")


if __name__ == "__main__":
    main()
