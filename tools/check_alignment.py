"""Check the pinned controller inventory, access rules and state across PIF reload."""
import json
import re
import socket
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from check_primary import call, PORT, ROOT, PASS

src = Path(".upstream/qBittorrent/src/webui")
routes = dict(x.split("=") for x in Path("src/main/resources/routes.properties").read_text().splitlines())
posts = set(re.findall(r'\{\{u"(\w+)"_s, u"(\w+)"_s\}, Http::HEADER_REQUEST_METHOD_POST', (src/"webapplication.h").read_text(encoding="utf-8")))
upstream = {}
for cpp in (src / "api").glob("*controller.cpp"):
    scope = cpp.stem.removesuffix("controller")
    for action in re.findall(r'^void \w+Controller::(\w+)Action\(', cpp.read_text(encoding="utf-8"), re.M):
        upstream[scope+"/"+action] = "POST" if (scope,action) in posts else "ANY"
assert routes == upstream and len(routes) == 132 and len(posts) == 85

def login():
    s = {}
    call("auth/login", {"username":"admin","password":PASS}, 204, s)
    return s

def isolated_shutdown():
    s = login()
    assert (ROOT/"configured").exists()
    assert Path(call("app/defaultSavePath", session=s)).resolve() == (ROOT/"downloads").resolve()
    assert call("app/buildInfo", session=s)["biglybt"] == "4.2.0.0"
    call("app/shutdown", {}, session=s)
    for _ in range(80):
        time.sleep(.25)
        with socket.socket() as sock:
            sock.settimeout(1)
            if sock.connect_ex(("127.0.0.1",PORT)):
                print("Isolated listener closed")
                return
    raise AssertionError("Listener stayed open")

if __name__ == "__main__":
    if sys.argv[1:] == ["--shutdown"]:
        isolated_shutdown()
        sys.exit()
    s = login()
    for name, mode in routes.items():
        if name != "auth/login":
            call(name, {} if mode=="POST" else None, 403)
        if mode=="POST":
            call(name, status=405, session=s)
    for name in ["torrents/SSLParameters","torrents/setSSLParameters"]:
        call(name, {}, 501, s)
    with ThreadPoolExecutor(6) as pool:
        assert all(x == "v5.3.1" for x in pool.map(lambda _:call("app/version",session=s), range(30)))
    prefs = call("app/preferences",session=s)
    (ROOT/"editable.json").write_text(json.dumps(prefs["biglybt_editable"],indent=2))
    original = prefs["refresh_interval"]
    changed = 1520 if original != 1520 else 1640
    call("app/setPreferences",{"json":json.dumps({"refresh_interval":changed})}, session=s)
    call("auth/logout",{},session=s)
    (ROOT/"cmd").write_text("reload")
    time.sleep(4)
    s = login()
    try:
        assert call("app/preferences",session=s)["refresh_interval"] == changed
    finally:
        call("app/setPreferences",{"json":json.dumps({"refresh_interval":original})},session=s)
        call("auth/logout",{},session=s)
    print("PASS",len(routes),"upstream actions,",len(posts),"POST-only, 2 explicit 501, concurrency and reload")
