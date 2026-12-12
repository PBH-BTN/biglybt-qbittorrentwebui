"""Integration checks for the 32 RSS, search, and torrent creator routes in Host.java."""
from hashlib import sha1
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread
from urllib.parse import urlencode
from uuid import uuid4
import json
import time
import traceback

from test_torrents import bencode

ROOT = Path(".verification/host").resolve()
WORK = ROOT / "extfiles"
cookie = ""
passed = set()


def api(path, data=None, status=200, upload=None):
    global cookie
    headers = {"Cookie": cookie} if cookie else {}
    body = None
    if upload is not None:
        headers["Content-Type"] = "multipart/form-data; boundary=EXTRA"
        body = (b'--EXTRA\r\nContent-Disposition: form-data; name="file"; filename="test.json"\r\n'
                b'Content-Type: application/json\r\n\r\n' + upload + b"\r\n--EXTRA--\r\n")
    elif data is not None:
        headers["Content-Type"] = "application/x-www-form-urlencoded"
        body = urlencode(data).encode()
    conn = HTTPConnection("127.0.0.1", 29831, timeout=12)
    try:
        conn.request("GET" if body is None else "POST", "/api/v2/" + path, body, headers)
        resp = conn.getresponse()
        raw = resp.read()
        if resp.getheader("Set-Cookie"):
            cookie = resp.getheader("Set-Cookie").split(";")[0]
        if resp.status != status:
            raise AssertionError((path, resp.status, status, raw[:150]))
        if path.startswith(("rss/", "search/", "torrentcreator/")) and status < 400 and path not in passed:
            print("OK", status, path, flush=True)
            passed.add(path)
        return json.loads(raw) if "application/json" in resp.getheader("Content-Type", "") else raw
    finally:
        conn.close()


def until(read, ready):
    for _ in range(100):
        result = read()
        if ready(result):
            return result
        time.sleep(.1)
    raise AssertionError(("timeout", str(result)[:350]))


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/feed"):
            if "q=slow" in self.path:
                time.sleep(.5)
            mime = "application/rss+xml"
            data = f"""<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0"><channel><title>Local</title><description>Fixture</description>
<link>{base}/</link><item><guid>{key}</guid><title>Testing S02E03</title><link>{base}/details</link>
<pubDate>Sat, 12 Dec 2026 10:00:00 GMT</pubDate>
<enclosure url="{base}/item.torrent" length="8192" type="application/x-bittorrent"/>
</item></channel></rss>""".encode()
        elif self.path == "/item.torrent":
            data, mime = torrent, "application/x-bittorrent"
        elif self.path == "/opensearch.xml":
            data = f"""<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/">
<ShortName>{key}</ShortName><Url type="application/rss+xml" template="{base}/feed?q={{searchTerms}}"/>
</OpenSearchDescription>""".encode()
            mime = "application/opensearchdescription+xml"
        else:
            data, mime = bencode({"interval": 120, "peers": b""}), "text/plain"
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except (ConnectionResetError, BrokenPipeError):
            pass  # Search cancellation.

    def log_message(self, *args):
        pass


def cleanup_item():
    jobs = api("torrents/info", {"hashes": digest})
    if jobs:
        assert len(jobs) == 1 and jobs[0]["name"] == key and jobs[0]["hash"] == digest
        assert Path(jobs[0]["save_path"]).resolve() in (ROOT / "downloads", folder)
        api("torrents/delete", {"hashes": digest, "deleteFiles": "true"})
        until(lambda: api("torrents/info", {"hashes": digest}), lambda rows: not rows)


def rss():
    folder, name, url = key, key + "\\one", base + "/feed"
    moved = key + "\\two"
    api("rss/addFolder", {"path": folder})
    try:
        api("rss/addFeed", {"path": name, "url": url})
        api("rss/addFeed", {"path": name, "url": url}, 409)
        api("rss/setFeedURL", {"path": name, "url": url + "2"})
        api("rss/setFeedRefreshInterval", {"path": name, "refreshInterval": 123}, 204)
        api("rss/setFeedRefreshInterval", {"path": name, "refreshInterval": -1}, 400)
        api("rss/moveItem", {"itemPath": name, "destPath": moved})
        assert api("rss/items")[folder]["two"]["refreshInterval"] == 123
        api("rss/refreshItem", {"itemPath": moved})

        def feed():
            return api("rss/items", {"withData": "true"})[folder]["two"]

        row = until(feed, lambda f: not f["isLoading"])
        assert not row["hasError"] and row["articles"][0]["torrentURL"] == base + "/item.torrent", row
        api("rss/markAsRead", {"itemPath": moved, "articleId": key})
        assert feed()["articles"][0]["isRead"]
        rule = {"affectedFeeds": [url + "2"], "mustContain": "Test* S02", "episodeFilter": "2x1-5;", "enabled": False}
        api("rss/setRule", {"ruleName": key, "ruleDef": json.dumps(rule)})
        assert api("rss/rules")[key]["mustContain"] == rule["mustContain"]
        assert api("rss/matchingArticles", {"ruleName": key}) == {"two": ["Testing S02E03"]}
        api("rss/cloneRule", {"sourceName": key, "cloneName": key + "A"})
        api("rss/renameRule", {"ruleName": key + "A", "newRuleName": key + "B"})
        data = api("rss/exportRules")
        assert data[key + "B"] == data[key]
        api("rss/removeRule", {"ruleName": key})
        api("rss/importRules", status=204, upload=json.dumps({key: data[key]}).encode())
        assert api("rss/rules")[key] == data[key]
    finally:
        for k in (key, key + "A", key + "B"):
            if k in api("rss/rules"):
                api("rss/removeRule", {"ruleName": k})
        api("rss/removeItem", {"path": folder})
        assert folder not in api("rss/items")


def auto_add():
    assert not api("rss/items") and not api("rss/rules"), "Auto-add needs an empty isolated library"
    url = base + "/feed-auto"
    pref = "rss_auto_downloading_enabled"
    old = api("app/preferences")[pref]
    try:
        api("app/setPreferences", {"json": json.dumps({pref: True})})
        rule = {"affectedFeeds": [url], "mustContain": "^Testing", "useRegex": True,
                "torrentParams": {"save_path": str(folder), "use_auto_tmm": False, "stopped": True}}
        api("rss/setRule", {"ruleName": key, "ruleDef": json.dumps(rule)})
        api("rss/addFeed", {"path": key, "url": url})
        api("rss/refreshItem", {"itemPath": key})
        rows = until(lambda: api("torrents/info", {"hashes": digest}), bool)
        assert rows[0]["state"].startswith("stopped") and Path(rows[0]["save_path"]).resolve() == folder, rows
        assert api("rss/items", {"withData": "true"})[key]["articles"][0]["isRead"]
        assert api("rss/rules")[key]["lastMatch"]
        cleanup_item()
        api("rss/refreshItem", {"itemPath": key})
        until(lambda: api("rss/items", {"withData": "true"})[key], lambda feed: not feed["isLoading"])
        time.sleep(.5)
        assert not api("torrents/info", {"hashes": digest})
        print("OK RSS auto-add and duplicate suppression", flush=True)
    finally:
        api("app/setPreferences", {"json": json.dumps({pref: old})})
        if key in api("rss/items"):
            api("rss/removeItem", {"path": key})
        api("rss/removeRule", {"ruleName": key})
        cleanup_item()


def search():
    api("search/installPlugin", {"sources": base + "/opensearch.xml"})
    engine = next(p["name"] for p in api("search/plugins") if p["fullName"] == key)
    try:
        api("search/updatePlugins", {})
        for flag in (False, True):
            api("search/enablePlugin", {"names": engine, "enable": str(flag).lower()})
            assert next(p for p in api("search/plugins") if p["name"] == engine)["enabled"] == flag
        job = api("search/start", {"plugins": engine, "category": "all", "pattern": "testing"})
        try:
            status = until(lambda: api("search/status", job)[0], lambda j: j["status"] == "Stopped")
            assert status["total"] == 1, status
            row = api("search/results", dict(job, offset=-1, limit=1))["results"][0]
            assert row["engineName"] == engine and row["fileSize"] == 8192 and row["fileName"] == "Testing S02E03"
            api("search/results", dict(job, offset=2), 409)
            api("search/stop", job)
            api("search/downloadTorrent", {"torrentUrl": row["fileUrl"], "pluginName": engine})
            until(lambda: api("torrents/info", {"hashes": digest}), bool)
        finally:
            api("search/delete", job)
            api("search/status", job, 404)
            cleanup_item()
        slow = api("search/start", {"plugins": engine, "category": "all", "pattern": "slow"})
        try:
            assert api("search/status", slow)[0]["status"] == "Running"
            api("search/stop", slow)
            time.sleep(.7)
            assert api("search/results", slow) == {"status": "Stopped", "results": [], "total": 0}
            print("OK in-flight search cancellation", flush=True)
        finally:
            api("search/delete", slow)
    finally:
        api("search/uninstallPlugin", {"names": engine})
        assert all(p["name"] != engine for p in api("search/plugins"))


def creator(folder, fmt):
    source = folder / fmt
    source.mkdir()
    (source / "part.txt").write_bytes(b"hello" * 6000)
    if fmt != "v1":
        (source / ".secret").write_text("hidden")
    filepath = folder / (fmt + ".torrent")
    job = api("torrentcreator/addTask", {"sourcePath": source, "torrentFilePath": filepath,
              "format": fmt, "private": "true", "trackers": base + "/announce", "startSeeding": "false",
              "source": "Fixture", "pieceSize": 0 if fmt == "v1" else 16384})
    try:
        row = until(lambda: api("torrentcreator/status", job)[0], lambda s: s["status"] in ("Finished", "Failed"))
        assert row["status"] == "Finished", row
        raw = api("torrentcreator/torrentFile", job)
        assert filepath.read_bytes() == raw and b"part.txt" in raw and b".secret" not in raw
        assert b"7:privatei1e" in raw and b"6:source7:Fixture" in raw
        assert (b"12:meta versioni2e" in raw) == (fmt != "v1")
        assert (b"6:pieces" in raw) == (fmt != "v2")
        if fmt != "v2":
            data = (source / "part.txt").read_bytes()
            size = row["pieceSize"]
            pieces = b"".join(sha1(data[i:i + size]).digest() for i in range(0, len(data), size))
            assert bencode(pieces) in raw
        print("OK", fmt, len(raw), "bytes", flush=True)
    finally:
        api("torrentcreator/deleteTask", job)
        api("torrentcreator/status", job, 404)


def creator_extra():
    f = folder / "trackerless.txt"
    f.write_bytes(b"test")
    job = api("torrentcreator/addTask", {"sourcePath": f, "startSeeding": "false"})
    try:
        row = until(lambda: api("torrentcreator/status", job)[0], lambda s: s["status"] in ("Finished", "Failed"))
        assert row["status"] == "Finished", row
        raw = api("torrentcreator/torrentFile", job)
        assert b"8:announce" not in raw and b"trackerless.txt" in raw
    finally:
        api("torrentcreator/deleteTask", job)
    job = api("torrentcreator/addTask", {"sourcePath": folder / "does-not-exist", "startSeeding": "false"})
    try:
        row = until(lambda: api("torrentcreator/status", job)[0], lambda s: s["status"] in ("Finished", "Failed"))
        assert row["status"] == "Failed" and row["errorMessage"]
        api("torrentcreator/torrentFile", job, 409)
        print("OK trackerless creation and invalid source handling", flush=True)
    finally:
        api("torrentcreator/deleteTask", job)


def creator_seed():
    f = folder / (key + "-seed.bin")
    content = b"seed check" * 800
    f.write_bytes(content)
    job = api("torrentcreator/addTask", {"sourcePath": f, "format": "v1", "trackers": base + "/announce",
              "private": "true", "startSeeding": "true"})
    try:
        result = until(lambda: api("torrentcreator/status", job)[0], lambda s: s["status"] in ("Finished", "Failed"))
        assert result["status"] == "Finished", result
        rows = until(lambda: [r for r in api("torrents/info") if r["name"] == f.name], bool)
        assert len(rows) == 1 and Path(rows[0]["save_path"]).resolve() == folder
        row = until(lambda: api("torrents/info", {"hashes": rows[0]["hash"]})[0], lambda r: r["progress"] == 1)
        assert f.read_bytes() == content and row["size"] == len(content)
        print("OK creator startSeeding", row["state"], flush=True)
    finally:
        api("torrentcreator/deleteTask", job)
        for row in api("torrents/info"):
            if row["name"] == f.name and Path(row["save_path"]).resolve() == folder:
                api("torrents/delete", {"hashes": row["hash"], "deleteFiles": "false"})
                until(lambda: api("torrents/info", {"hashes": row["hash"]}), lambda entries: not entries)


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    assert (ROOT / "isolated").is_file()
    api("auth/login", {"username": "admin", "password": (ROOT / "pass").read_text().strip()}, 204)
    assert Path(api("app/defaultSavePath").decode()).resolve() == ROOT / "downloads"
    WORK.mkdir(exist_ok=True)
    key = "extra-" + uuid4().hex[:10]
    failures = []
    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server, TemporaryDirectory(dir=WORK) as d:
        folder = Path(d)
        base = "http://127.0.0.1:%d" % server.server_port
        info = {"length": 8192, "name": key, "piece length": 16384, "pieces": sha1(b"A" * 8192).digest(), "private": 1}
        digest = sha1(bencode(info)).hexdigest()
        torrent = bencode({"announce": base + "/announce", "info": info})
        Thread(target=server.serve_forever, daemon=True).start()
        try:
            for check in (rss, auto_add, search, "v1", "v2", "hybrid", creator_extra, creator_seed):
                try:
                    if callable(check):
                        check()
                    else:
                        creator(Path(d), check)
                except Exception:
                    traceback.print_exc()
                    failures.append(str(check))
        finally:
            server.shutdown()
    print("Routes exercised:", len(passed), "Failures:", failures)
    assert len(passed) == 32 and not failures
