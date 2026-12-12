"""Use an ordinary browser session, a second HTTP session and real PIF parameter setters."""
import time
from playwright.sync_api import sync_playwright, expect
from check_host_config import *

def run(page, lang):
    zh=lang=="zh_CN"
    preferences(locale=lang)
    errors=[]
    page.on("pageerror",lambda msg:errors.append(str(msg)))
    page.on("response",lambda r: errors.append((r.url,r.status)) if r.status>=400 else None)
    page.goto("http://127.0.0.1:29831/")
    page.fill("#username","admin")
    page.fill("#password",PASS)
    page.click("#loginButton")
    page.click("#biglybtMenu")
    page.locator(".bb-menu button").filter(has_text="工具" if zh else "Tools").first.hover()
    page.locator(".bb-menu [data-client=settings]").click()
    page.wait_for_selector("#biglybtSettings .bb-param")
    page.select_option("#biglybtMode","2")
    page.locator('[data-section-id="transfer"]').click()
    page.wait_for_selector("#biglybtSettings .bb-param input[type=number]")
    page.screenshot(path=ROOT/f"host-settings-{lang}.png")
    page.fill("#biglybtSectionSearch","Fixture")
    page.locator('[data-section-id$="/qbt.fixture"]').click()
    def row(label):
        return page.locator(".bb-param").filter(has=page.get_by_text(label,exact=True))
    on=row("Fixture enabled").locator("input")
    count=row("Item count").locator("input")
    on.wait_for()
    on.uncheck()
    expect(count).to_be_disabled()
    on.check()
    expect(count).to_be_enabled()
    count.fill("7")
    title=row("Window name").locator("input")
    title.fill("web value")
    assert row("Fixture password").locator("input").input_value()==""
    def apply():
        with page.expect_response(lambda r:r.url.endswith("/config/update")) as r:
            page.locator("#biglybtApply").click()
        assert r.value.status==200
        expect(page.locator("#biglybtApply")).to_be_disabled()
    apply()
    assert native("fixture get title")=="web value"
    assert native("fixture get count")=="7"
    native("fixture set native value")
    expect(title).to_have_value("native value",timeout=11000)
    title.fill("unsaved edit")
    native("fixture set changed elsewhere")
    box=row("Window name").locator(".bb-conflict")
    expect(box).to_be_visible(timeout=11000)
    expect(title).to_have_value("unsaved edit")
    expect(page.locator("#biglybtApply")).to_be_disabled()
    box.locator("button").first.click()
    expect(title).to_have_value("changed elsewhere")
    page.select_option("#biglybtMode","0")
    expect(row("Advanced only")).to_be_hidden()
    page.select_option("#biglybtMode","2")
    expect(row("Advanced only")).to_be_visible()
    page.fill("#biglybtParameterSearch","count")
    expect(title).to_be_hidden()
    page.fill("#biglybtParameterSearch","")
    row("Item count").locator(".bb-reset").click()
    apply()
    assert native("fixture get count")=="3"
    on.uncheck()
    title.fill("original")
    apply()
    assert native("fixture get title")=="original"
    assert not errors,errors
    print("BROWSER HOST SETTINGS PASSED",lang)

if __name__=="__main__":
    login()
    original=call("app/preferences",session=session)["locale"]
    try:
        with sync_playwright() as pw:
            browser=pw.chromium.launch(headless=True)
            for lang in ["en","zh_CN"]:
                page=browser.new_page(viewport={"width":1360,"height":860})
                page.set_default_timeout(10500)
                try:run(page,lang)
                except Exception:
                    page.screenshot(path=ROOT/"host-settings-failure.png")
                    raise
                finally:page.close()
            browser.close()
    finally:
        preferences(locale=original)
        call("auth/logout",{},session=session)
