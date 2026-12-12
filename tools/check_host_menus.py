"""Exercise native menus on the isolated primary Host.java instance only."""
from contextlib import contextmanager
from copy import copy
import json
import os
from pathlib import Path
import socketserver
import struct
import sys
import threading
import traceback

from test_torrents import Client, FixtureServer, Seed, ThreadingHTTPServer, fixture


ROOT = Path(".verification/primary").resolve()
PORT = 29832


def menu_api(c):
    api = copy(c)
    api.base = c.base.removesuffix("v2/") + "biglybt/v1/"
    return api


def flatten(items):
    for item in items:
        yield item
        yield from flatten(item.get("children", []))


def listing(c, selection):
    items = menu_api(c).call("menus/list", get=True, **selection)["items"]
    ids = set()
    for item in flatten(items):
        assert item["type"] in ("action", "radio", "check", "separator", "submenu"), item
        assert isinstance(item["enabled"], bool) and isinstance(item["label"], str)
        assert item["id"] and item["id"] not in ids
        ids.add(item["id"])
        if item["type"] in ("radio", "check"):
            assert isinstance(item["checked"], bool)
        if not item["enabled"]:
            assert item.get("reason"), item
    return items


def select(items, *labels):
    found = [item for item in flatten(items) if item["label"] in labels]
    assert len(found) == 1, (labels, [item["label"] for item in flatten(items)])
    return found[0]


def invoke(c, selection, item, status=200, **args):
    result = menu_api(c).call("menus/invoke", id=item["id"], expected=(status,), **selection, **args)
    if status == 200:
        assert result["ok"], result


def main_menu(c):
    api = menu_api(c)
    scope = {"scope": "main"}
    api.call("menus/list", expected=(405,), **scope)
    api.call("menus/invoke", get=True, expected=(405,), **scope)
    api.call("menus/invoke", id="fixture.toggle", expected=(409,), **scope)
    for args in ({"scope": "download", "hashes": "all"}, {"scope": "file"},
                 {"scope": "main", "peers": "127.0.0.1:1"}, {"scope": "unknown"}):
        api.call("menus/list", get=True, expected=(400,), **args)
    items = listing(c, scope)
    clients = {i["client"]: i for i in flatten(items) if "client" in i}
    assert {"add", "addLink", "settings", "statistics", "preferences", "about"} <= clients.keys()
    invoke(c, scope, clients["settings"], 409)
    toggle = select(select(items, "Fixture tools")["children"], "Fixture toggle")
    assert toggle["type"] == "check" and toggle["enabled"] and toggle["confirm"]
    original = toggle["checked"]
    stale = select(listing(c, scope), "Fixture toggle")
    other = Client(ROOT, PORT)
    try:
        invoke(other, scope, toggle, 403, confirmed="true")
    finally:
        other.call("auth/logout")
    invoke(c, scope, toggle, 409)
    assert select(listing(c, scope), "Fixture toggle")["checked"] == original
    invoke(c, scope, toggle, confirmed="true")
    try:
        assert (ROOT / "menu-click").read_text() == str(not original).lower()
        assert select(listing(c, scope), "Fixture toggle")["checked"] != original
        invoke(c, scope, toggle, 409, confirmed="true")
        invoke(c, scope, stale, 409, confirmed="true")
    finally:
        current = select(listing(c, scope), "Fixture toggle")
        if current["checked"] != original:
            invoke(c, scope, current, confirmed="true")
    assert (ROOT / "menu-click").read_text() == str(original).lower()


@contextmanager
def torrent(c, server, multi=False):
    token = "menu-" + os.urandom(8).hex()
    save = ROOT / "downloads" / token
    save.mkdir()
    base = f"http://127.0.0.1:{server.server_port}"
    tid, data, payload = fixture(token + "-data", base, multi)
    assert not c.call("info", get=True, hashes=tid)
    try:
        c.call("add", files={"fixture.torrent": data}, savepath=save, stopped="true")
        assert Path(c.info(tid)["content_path"]).resolve().is_relative_to(save)
        yield tid, save, payload
    finally:
        for row in c.call("info", hashes=tid, get=True):
            if row["hash"] == tid and Path(row["content_path"]).resolve().is_relative_to(save):
                c.call("delete", hashes=tid, deleteFiles="false")


def download_menu(c, server):
    with torrent(c, server) as (tid, save, _):
        scope = {"scope": "download", "hashes": tid}
        api = menu_api(c)
        api.call("menus/list", get=True, scope="download", hashes=tid + "|" + tid, expected=(400,))
        items = listing(c, scope)
        rename = select(items, "Rename display name…", "更改显示名称…")
        assert rename["input"]["value"] == c.info(tid)["name"]
        stale = select(listing(c, scope), "Rename display name…", "更改显示名称…")
        invoke(c, {"scope": "main"}, rename, 409, value="wrong scope")
        invoke(c, scope, rename, value="Menu test " + tid[:8])
        assert c.info(tid)["name"] == "Menu test " + tid[:8]
        invoke(c, scope, stale, 409, value="unexpected")
        speed = select(items, "Upload limit…", "上传限速…")
        invoke(c, scope, speed, value="17")
        assert c.info(tid)["up_limit"] == 17 * 1024
        speed = select(listing(c, scope), "Upload limit…", "上传限速…")
        assert speed["input"]["value"] == "17"
        invoke(c, scope, speed, 400, value="-1")
        assert c.info(tid)["up_limit"] == 17 * 1024
        location = select(items, "Change save location…", "更改保存目录…")
        assert location["input"]["type"] == "directory" and location["confirm"]
        target = save / "moved"
        invoke(c, scope, location, 409, value=str(target))
        assert not target.exists()
        invoke(c, scope, location, 400, value="relative", confirmed="true")
        location = select(listing(c, scope), "Change save location…", "更改保存目录…")
        invoke(c, scope, location, value=str(target), confirmed="true")
        assert Path(c.info(tid)["save_path"]).resolve() == target
        remove = select(items, "Remove from library", "从库中移除")
        invoke(c, scope, remove, 409)
        assert c.info(tid)["hash"] == tid
    invoke(c, scope, remove, 404, confirmed="true")


def file_menu(c, server):
    with torrent(c, server, multi=True) as (tid, _, _):
        scope = {"scope": "file", "hashes": tid, "indexes": "1|0"}
        for value, status in (("1|1", 400), ("-1", 400), ("2", 404)):
            menu_api(c).call("menus/list", get=True, expected=(status,), **dict(scope, indexes=value))
        items = listing(c, scope)
        callback = select(items, "Fixture file")
        assert callback["enabled"] and callback["confirm"]
        invoke(c, dict(scope, indexes="0|1"), callback, 409, confirmed="true")
        invoke(c, scope, callback, confirmed="true")
        assert (ROOT / "file-click").read_text() == "1"
        rename = select(items, "Rename file…", "重命名文件…")
        assert not rename["enabled"]
        invoke(c, scope, rename, 409, value="name.dat", confirmed="true")
        single = dict(scope, indexes="0")
        items = listing(c, single)
        invoke(c, single, select(items, "Fixture file"), confirmed="true")
        assert (ROOT / "file-click").read_text() == "0"
        invoke(c, single, select(items, "High", "高"))
        assert [f["priority"] for f in c.call("files", get=True, hash=tid)] == [6, 1]
        items = listing(c, single)
        assert select(items, "High", "高")["checked"]
        invoke(c, single, select(items, "Numeric priority…", "数字优先级…"), value="-12")
        numeric = select(listing(c, single), "Numeric priority…", "数字优先级…")
        assert numeric["input"]["value"] == "-12"
        invoke(c, scope, select(listing(c, scope), "Prioritize in selection order", "按选择顺序设置优先级"))
        assert [f["priority"] for f in c.call("files", get=True, hash=tid)] == [1, 6]
        rename = select(items, "Rename file…", "重命名文件…")
        invoke(c, single, rename, 400, value="../outside.dat", confirmed="true")
        items = listing(c, single)
        invoke(c, single, select(items, "Rename file…", "重命名文件…"), value="renamed.dat", confirmed="true")
        assert c.call("files", hash=tid, get=True)[0]["name"].endswith("/renamed.dat")
        invoke(c, single, select(items, "Low", "低"), 409)


def peer_menu(c, server):
    with torrent(c, server) as (tid, _, payload), socketserver.ThreadingTCPServer(("127.0.0.1", 0), Seed) as seed:
        seed.daemon_threads = True
        seed.sent = 0
        seed.payload = payload
        seed.tid = bytes.fromhex(tid)
        seed.ready = threading.Event()
        seed.release = threading.Event()
        server.peers = b"\x7f\x00\x00\x01" + struct.pack(">H", seed.server_address[1])
        threading.Thread(target=seed.serve_forever, daemon=True).start()
        try:
            c.call("setForceStart", hashes=tid, value="true")
            assert seed.ready.wait(20), c.info(tid)
            peers = c.call("sync/torrentPeers", hash=tid, rid=0, get=True)["peers"]
            key = next(k for k, p in peers.items() if p.get("ip") == "127.0.0.1")
            scope = {"scope": "peer", "hashes": tid, "peers": key}
            items = listing(c, scope)
            speed = select(items, "Upload limit…", "上传限速…")
            invoke(c, scope, speed, value="19")
            assert select(listing(c, scope), "Upload limit…", "上传限速…")["input"]["value"] == "19"
            disconnect = select(items, "Disconnect", "断开连接")
            invoke(c, scope, disconnect, 409)
            priority = select(items, "Priority connection", "优先连接")
            invoke(c, scope, priority)
            assert select(listing(c, scope), "Priority connection", "优先连接")["checked"] != priority["checked"]
            assert select(items, "Ban IP addresses", "封禁 IP 地址")["confirm"]
            seed.release.set()
            c.wait(tid, lambda row: row["progress"] == 1)
            c.call("stop", hashes=tid)
            c.wait(tid, lambda row: row["state"] == "stoppedUP")
            invoke(c, scope, disconnect, 409, confirmed="true")
        finally:
            seed.release.set()
            seed.shutdown()
            server.peers = b""


def main():
    c = Client(ROOT, PORT)
    passed = []
    failures = []
    with ThreadingHTTPServer(("127.0.0.1", 0), FixtureServer) as server:
        server.announced = threading.Event()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            for check in (main_menu, download_menu, file_menu, peer_menu):
                try:
                    check(c) if check is main_menu else check(c, server)
                    print("PASS", check.__name__, flush=True)
                    passed.append(check.__name__)
                except Exception:
                    failures.append(check.__name__)
                    traceback.print_exc()
        finally:
            server.shutdown()
            c.call("auth/logout")
    summary = {"passed": passed, "failures": failures, "calls": c.trace}
    (ROOT / "host-menus.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(len(c.trace), "requests", failures)
    return int(bool(failures))


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    raise SystemExit(main())
