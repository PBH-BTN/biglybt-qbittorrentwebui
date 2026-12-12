"""Run with an isolated Host.java instance on 29831. No user downloads or config."""
import http.client
import json
import os
import time
import urllib.parse
from pathlib import Path

ROOT = Path(".verification/host")
PASS = (ROOT / "pass").read_text().strip()
assert (ROOT / "isolated").exists()
PORT = 29831

def call(route, data=None, status=200, session=None, headers=None, method=None):
    c = http.client.HTTPConnection("127.0.0.1", PORT, timeout=20)
    hs = dict(headers or {})
    if session is not None and "cookie" in session:
        hs["Cookie"] = session["cookie"]
    if data is not None:
        hs["Content-Type"] = "application/x-www-form-urlencoded"
    path = route if route.startswith("/api/biglybt/v1/") else "/api/v2/"+route
    c.request(method or ("POST" if data is not None else "GET"),path,
              urllib.parse.urlencode(data).encode() if data is not None else None, hs)
    r = c.getresponse()
    raw = r.read()
    if session is not None and r.getheader("Set-Cookie"):
        session["cookie"] = r.getheader("Set-Cookie").split(";")[0]
    assert r.status == status, (route,r.status,status,raw[:140])
    print("OK", r.status, route.split("?")[0])
    return json.loads(raw) if raw and "application/json" in r.getheader("Content-Type","") else raw.decode()

def native(command):
    path = ROOT / "result"
    path.unlink(missing_ok=True)
    (ROOT / "tmp.cmd").write_text(command)
    os.replace(ROOT/"tmp.cmd",ROOT/"cmd")
    for _ in range(70):
        time.sleep(.1)
        if command.startswith("set ") and not (ROOT / "cmd").exists():
            time.sleep(.6)
            return
        if path.exists() and path.stat().st_size:
            return path.read_text()
    raise TimeoutError(command)

def main():
    a,b = {},{}
    def api(*args,**kwargs):
        return call(*args,session=a,**kwargs)
    call("app/version",status=403)
    call("auth/login",status=405)
    call("auth/login",{"username":"admin","password":"wrong"},401)
    for session in (a,b):
        call("auth/login",{"username":"admin","password":PASS},204,session)
    assert a != b
    api("app/version",headers={"Origin":"http://example.org"},status=401)
    assert api("app/version")=="v5.3.1"
    assert api("app/webapiVersion")=="2.16.2"
    assert api("app/buildInfo")["biglybt"]=="4.2.0.0"
    assert Path(api("app/defaultSavePath")).resolve()==(ROOT/"downloads").resolve()
    assert "pass" in [e["name"] for e in api("app/getDirectoryContent",{"dirPath":ROOT.absolute(),"withMetadata":"true"})]
    assert int(api("app/getFreeSpaceAtPath",{"path":ROOT.absolute()}))>0
    api("app/getDirectoryContent",{"dirPath":"."},400)
    api("app/setPreferences",{"json":"{"},400)
    api("app/setPreferences",{"json":json.dumps({"web_ui_port":0})},400)
    def prefs(**values):
        api("app/setPreferences",{"json":json.dumps(values)})
    orig = api("app/preferences")
    refresh = orig["refresh_interval"]
    prefs(refresh_interval=1375)
    time.sleep(3.6)
    assert native("get gui.pref.refresh_interval")=="1375"
    native("set gui.pref.refresh_interval 1625")
    assert api("app/preferences")["refresh_interval"]==1625, native("listener")
    prefs(refresh_interval=refresh)
    api("clientdata/store",{"data":json.dumps({"test":[1,2]})},204)
    assert api("clientdata/load",{"keys":'["test"]'})=={"test":[1,2]}
    api("clientdata/store",{"data":'{"test":null}'},204)
    assert "test" not in api("clientdata/load")
    api("clientdata/store",{"data":"[]"},400)
    k=api("app/rotateAPIKey",{})["apiKey"]
    bearer={"Authorization":"Bearer "+k}
    call("app/version",headers=bearer)
    api("app/deleteAPIKey",{},204)
    call("app/version",headers=bearer,status=403)
    api("transfer/info")
    limits = api("transfer/getSpeedLimits")
    mode = api("transfer/speedLimitsMode")
    api("transfer/setSpeedLimitsMode",{"mode":0})
    api("transfer/setSpeedLimits",dict(dl_limit=4096,up_limit=8192,alt_dl_limit=16384,alt_up_limit=8192),204)
    assert api("transfer/downloadLimit")=="4096"
    api("transfer/toggleSpeedLimitsMode",{})
    assert api("transfer/downloadLimit")=="16384"
    api("transfer/setDownloadLimit",{"limit":"10240"})
    api("transfer/setUploadLimit",{"limit":"4096"})
    assert api("transfer/uploadLimit")=="4096"
    api("transfer/setSpeedLimitsMode",{"mode":mode})
    api("transfer/setSpeedLimits",limits,204)
    api("transfer/pauseSession",{},204)
    api("transfer/resumeSession",{},204)
    base = api("sync/maindata?rid=0")
    assert base["full_update"]
    name = "测试"+str(int(time.time()))
    api("torrents/createCategory",dict(category=name,savePath=str((ROOT/"downloads").resolve())))
    api("torrents/createTags",{"tags":name})
    assert name in api("torrents/tags") and name in api("torrents/categories")
    delta = api("sync/maindata?rid="+str(base["rid"]))
    assert name in delta["categories"] and name in delta["tags"]
    assert call("sync/maindata?rid=0",session=b)["full_update"]
    api("torrents/editCategory",dict(category=name,savePath=str((ROOT/"downloads"/"other").resolve())))
    api("torrents/removeCategories",{"categories":name})
    api("torrents/deleteTags",{"tags":name})
    diff = api("sync/maindata?rid="+str(delta["rid"]))
    assert name in diff["categories_removed"] and name in diff["tags_removed"]
    assert api("sync/maindata?rid=999999")["full_update"]
    api("auth/logout",{})
    api("app/version",status=403)
    call("auth/logout",{},session=b)
    print("PRIMARY PASSED")

if __name__ == "__main__":
    main()
