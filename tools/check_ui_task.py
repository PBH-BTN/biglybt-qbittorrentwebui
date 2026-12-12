from playwright.sync_api import sync_playwright
from check_primary import ROOT, PASS, PORT, call
from test_torrents import fixture
import uuid, time

sid={}
def api(path,**values):
    return call(path,values or None,session=sid)
call("auth/login",{"username":"admin","password":PASS},204,sid)
name="UI-"+uuid.uuid4().hex[:8]+".bin"
tid,data,_=fixture(name,"http://127.0.0.1:1")
with sync_playwright() as p:
    browser=p.chromium.launch(headless=True)
    page=browser.new_page(viewport={"width":1480,"height":960})
    errors=[]
    def error(msg):
        errors.append(str(msg))
        print("ERROR",ascii(msg))
    page.set_default_timeout(12000)
    page.on("pageerror",lambda e:error(e.stack))
    page.on("response",lambda r: error(f"{r.status} {r.url}") if r.status>=400 else None)
    page.on("dialog",lambda d: (error(d.message),d.dismiss()))
    try:
        page.goto(f"http://127.0.0.1:{PORT}")
        page.fill("#username","admin")
        page.fill("#password",PASS)
        page.click("#loginButton")
        page.wait_for_selector("#preferencesButton")
        page.wait_for_timeout(1500)
        page.locator("#fileselectButton").set_input_files({"name":"ui.torrent","mimeType":"application/x-bittorrent","buffer":data})
        page.wait_for_timeout(1800)
        print([f.url for f in page.frames])
        page.screenshot(path=str(ROOT/"add.png"))
        frame=next(f for f in page.frames if f.locator("#startTorrent").count())
        frame.locator("#startTorrent").uncheck()
        frame.locator("#submitbutton button:visible").last.click()
        page.get_by_text(name,exact=True).first.wait_for()
        page.get_by_text(name,exact=True).first.click()
        page.wait_for_timeout(1500)
        assert api("torrents/info",hashes=tid)[0]["state"]=="stoppedDL"
        page.screenshot(path=str(ROOT/"task.png"))
        page.click("#startButton")
        page.wait_for_timeout(2300)
        assert api("torrents/info",hashes=tid)[0]["state"]!="stoppedDL"
        page.click("#stopButton")
        page.wait_for_timeout(2000)
        assert api("torrents/info",hashes=tid)[0]["state"]=="stoppedDL"
        assert not errors
        print("BROWSER TASK PASSED")
    finally:
        page.screenshot(path=str(ROOT/"task-end.png"))
        browser.close()
        if api("torrents/info",hashes=tid):
            api("torrents/delete",hashes=tid,deleteFiles="false")
        api("auth/logout",unused=1)
