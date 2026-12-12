from playwright.sync_api import sync_playwright
from check_primary import ROOT, PASS, PORT, call, native
import json
import sys

lang = sys.argv[1] if len(sys.argv)>1 else "en"
url = f"http://127.0.0.1:{PORT}"
session={}
call("auth/login",{"username":"admin","password":PASS},204,session)
call("app/setPreferences",{"json":json.dumps({"locale":lang})},session=session)
with sync_playwright() as p:
    browser=p.chromium.launch(headless=True)
    page=browser.new_page(viewport={"width":1440,"height":900})
    page.set_default_timeout(11000)
    errors=[]
    def error(msg):
        errors.append(str(msg))
        print("ERROR",msg)
    page.on("pageerror",lambda e:error(e.stack))
    page.on("response",lambda r: error(f"{r.status} {r.url}") if r.status>=400 else None)
    page.on("dialog",lambda d: (error(d.message),d.dismiss()))
    page.goto(url)
    page.fill("#username","admin")
    page.fill("#password",PASS)
    page.click("#loginButton")
    page.wait_for_selector("#preferencesButton")
    page.wait_for_timeout(1800)
    print(page.title(),page.locator("body").inner_text()[:130].encode("unicode_escape"))
    page.screenshot(path=str(ROOT/f"ui-{lang}.png"))
    page.click("#preferencesButton")
    page.wait_for_timeout(1400)
    print("save",page.locator("#biglybtSave").is_enabled(),page.locator("#biglybtReadOnly").inner_text()[:120].encode('unicode_escape'))
    page.screenshot(path=str(ROOT/f"prefs-{lang}.png"))
    page.click("#PrefAdvancedLink")
    page.wait_for_selector("#AdvancedTab")
    assert page.locator("#AdvancedTab input, #AdvancedTab select").count() == 10
    assert page.locator("#AdvancedTab a[href*='libtorrent']").count() == 0
    assert page.locator("#AdvancedTab :disabled").count() == 0
    page.screenshot(path=str(ROOT/f"advanced-{lang}.png"))
    page.click("#PrefBehaviorLink")
    old = page.is_checked("#confirmTorrentDeletion")
    rows = page.is_checked("#useAltRowColorsInput")
    page.click("#useAltRowColorsInput")
    page.locator("#confirmTorrentDeletion").click()
    page.locator("#biglybtSave").click()
    page.wait_for_timeout(4200)
    assert call("app/preferences",session=session)["confirm_torrent_deletion"] != old
    assert native("get gui.pref.confirm_torrent_deletion") == str(not old).lower()
    assert native("get gui.pref.qbt_use_alt_row_colors") == str(not rows).lower()
    native("set gui.pref.qbt_use_alt_row_colors "+str(rows).lower())
    native("set gui.pref.confirm_torrent_deletion "+str(old).lower())
    page.click("#preferencesButton")
    page.wait_for_function("document.querySelector('#biglybtSave')?.disabled === false")
    assert page.is_checked("#confirmTorrentDeletion")==old
    assert page.is_checked("#useAltRowColorsInput")==rows
    print("Errors",len(errors))
    assert not errors
    browser.close()
call("auth/logout",{},session=session)
