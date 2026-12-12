"""Primary torrent integration checks for a running, isolated tools/Host.java instance."""
import argparse
import hashlib
import http.cookiejar
import json
import os
from pathlib import Path
import socketserver
import struct
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, build_opener, HTTPCookieProcessor, ProxyHandler


def bencode(value):
    if isinstance(value, str):
        return bencode(value.encode())
    if isinstance(value, bytes):
        return str(len(value)).encode() + b":" + value
    if isinstance(value, int):
        return b"i%d" % value + b"e"
    if isinstance(value, dict):
        return b"d" + b"".join(bencode(key) + bencode(value[key]) for key in sorted(value)) + b"e"
    return b"l" + b"".join(map(bencode, value)) + b"e"


class FixtureServer(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/announce"):
            peers = getattr(self.server, "peers", b"")
            data = bencode({"interval": 120, "peers": peers})
            self.server.announced.set()
        elif self.path == "/test.torrent":
            data = self.server.torrent
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Content-Type", "application/x-bittorrent")
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


class Seed(socketserver.StreamRequestHandler):
    """A loopback-only seeder for the two 16 KiB pieces in fixture()."""

    def handle(self):
        self.connection.settimeout(15)
        header = self.rfile.read(68)
        if header[:20] != b"\x13BitTorrent protocol" or header[28:48] != self.server.tid:
            return
        self.wfile.write(header[:20] + bytes(8) + self.server.tid + b"-TT0001-012345678901")
        self.wfile.write(struct.pack(">IBBIB", 2, 5, 0xc0, 1, 1))
        while length := self.rfile.read(4):
            size = struct.unpack(">I", length)[0]
            if size > 65535:
                return
            msg = self.rfile.read(size)
            if size != 13 or msg[0] != 6:
                continue
            index, offset, count = struct.unpack(">III", msg[1:])
            if index > 1 or offset + count > 16384:
                return
            start = index * 16384 + offset
            if hasattr(self.server, "release"):
                self.server.ready.set()
                self.server.release.wait(15)
            self.wfile.write(struct.pack(">IBII", 9 + count, 7, index, offset) + self.server.payload[start:start + count])
            self.server.sent += count


class Client:
    def __init__(self, root, port):
        if not __debug__:
            raise RuntimeError("Integration checks require Python assertions")
        if (not (root / "isolated").is_file() or root.parent != Path(".verification").resolve()
                or (root / "downloads").resolve().parent != root):
            raise RuntimeError("Use a dedicated Host.java profile under .verification")
        self.root = root
        self.base = f"http://127.0.0.1:{port}/api/v2/"
        self.opener = build_opener(ProxyHandler({}), HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.trace = []
        self.call("auth/login", username="admin", password=(root / "pass").read_text(encoding="utf-8-sig").strip())
        configured = Path(self.call("app/defaultSavePath", get=True)).resolve()
        if configured != (root / "downloads").resolve():
            raise RuntimeError(f"Unexpected WebUI download path: {configured}")

    def call(self, route, *, files=None, get=False, expected=(200, 204), **params):
        route = route if "/" in route else "torrents/" + route
        url = self.base + route
        headers = {}
        data = None
        if files:
            boundary = "----TestTorrent" + os.urandom(8).hex()
            headers["Content-Type"] = "multipart/form-data; boundary=" + boundary
            parts = []
            for k, v in params.items():
                parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n').encode())
            for k, v in files.items():
                parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{k}"\r\n'
                              'Content-Type: application/x-bittorrent\r\n\r\n').encode() + v + b"\r\n")
            data = b"".join(parts) + f"--{boundary}--\r\n".encode()
        elif get:
            url += "?" + urlencode(params)
        else:
            data = urlencode(params).encode()
        try:
            result = self.opener.open(Request(url, data=data, headers=headers), timeout=20)
        except HTTPError as exc:
            result = exc
        with result:
            raw = result.read()
            content_type = result.headers.get_content_type()
            status = result.status
        self.trace.append([route, status])
        assert status in expected, (route, status, raw[:200])
        if content_type == "application/json":
            return json.loads(raw)
        if content_type in ("application/x-bittorrent", "application/octet-stream"):
            return raw
        return raw.decode()

    def info(self, tid):
        return self.call("info", hashes=tid, get=True)[0]

    def wait(self, tid, check, timeout=12):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            row = self.info(tid)
            if check(row):
                return row
            time.sleep(.25)
        raise AssertionError(row)


def fixture(name, base, multi=False):
    payload = bytes(range(256)) * 128
    info = {"name": name, "piece length": 16384, "private": 1,
            "pieces": hashlib.sha1(payload[:16384]).digest() * 2}
    if multi:
        info["files"] = [{"path": [file], "length": 16384} for file in ("one.dat", "目录二.dat")]
    else:
        info["length"] = len(payload)
    data = bencode({"announce": base + "/announce", "info": info,
                    "comment": "qbt-test", "created by": "integration test"})
    return hashlib.sha1(bencode(info)).hexdigest(), data, payload


def modern_torrents(client, base, save):
    call = client.call
    for hybrid in (False, True):
        name = f"{save.name}-{'hybrid' if hybrid else 'v2'}.bin"
        payload = bytes(range(256)) * 64
        root = hashlib.sha256(payload).digest()
        info = {"meta version": 2, "name": name, "piece length": 16384, "private": 1,
                "file tree": {name: {"": {"length": len(payload), "pieces root": root}}}}
        if hybrid:
            info.update({"length": len(payload), "pieces": hashlib.sha1(payload).digest()})
        v2 = hashlib.sha256(bencode(info)).hexdigest()
        v1 = hashlib.sha1(bencode(info)).hexdigest() if hybrid else ""
        tid = v1 or v2[:40]
        torrent = bencode({"announce": base + "/announce", "info": info, "piece layers": {}})
        preview = call("parseMetadata", files={"new.torrent": torrent})[0]
        assert preview["hash"] == tid and preview["infohash_v1"] == v1 and preview["infohash_v2"] == v2, preview
        assert call("fetchMetadata", source=v2)["hash"] == tid
        assert call("saveMetadata", source=v2, get=True)
        added = call("add", urls=v2, savepath=save, stopped="true")["added_torrent_ids"]
        try:
            assert added == [tid], added
            state = client.info(tid)
            assert state["infohash_v1"] == v1 and state["infohash_v2"] == v2, state
            exported = call("export", hash=tid, get=True)
            assert call("parseMetadata", files={"copy": exported})[0]["infohash_v2"] == v2
        finally:
            if tid in added:
                call("delete", hashes=tid, deleteFiles="false")
        print("Verified", name, tid)


def peer_download(client, server):
    prefix = "peer-" + os.urandom(6).hex()
    save = client.root / "downloads" / prefix
    save.mkdir()
    name = prefix + ".bin"
    tid, torrent, payload = fixture(name, f"http://127.0.0.1:{server.server_port}")
    with socketserver.ThreadingTCPServer(("127.0.0.1", 0), Seed) as seed:
        seed.daemon_threads = True
        seed.sent = 0
        seed.payload = payload
        seed.tid = bytes.fromhex(tid)
        server.peers = b"\x7f\x00\x00\x01" + struct.pack(">H", seed.server_address[1])
        threading.Thread(target=seed.serve_forever, daemon=True).start()
        server.announced.clear()
        try:
            client.call("add", files={"test.torrent": torrent}, savepath=save, forced="true", stopped="false")
            assert server.announced.wait(10)
            row = client.wait(tid, lambda item: item["progress"] == 1, timeout=24)
            assert seed.sent >= len(payload), (seed.sent, row)
            client.call("stop", hashes=tid)
            client.wait(tid, lambda item: item["state"] == "stoppedUP")
            assert (save / name).read_bytes() == payload
            print("Verified transfer from local peer", seed.sent, "bytes")
        finally:
            for row in client.call("info", hashes=tid, get=True):
                if row["hash"] == tid and Path(row["content_path"]).resolve() == save / name:
                    client.call("delete", hashes=tid, deleteFiles="false")
            seed.shutdown()


def exercise(client, server):
    call = client.call
    local = "http://127.0.0.1:" + str(server.server_port)
    prefix = "fixture-" + os.urandom(5).hex()
    save = client.root / "downloads" / prefix
    save.mkdir()
    a, multi, _ = fixture(prefix + "-多文件", local, True)
    b, single, _ = fixture(prefix + "-single.bin", local)
    name = prefix + "-existing.bin"
    keep, existing, payload = fixture(name, local)
    (save / name).write_bytes(payload)
    server.torrent = existing
    ids = (a, b, keep)
    initial = client.call("info", get=True)
    assert not any(row["hash"] in ids for row in initial)
    try:
        print("Checking preview, cache and multipart")
        call("parseMetadata", files={"bad": b"invalid"}, expected=(415,))
        call("parseMetadata", expected=(400,))
        parsed = call("parseMetadata", files={"0": multi, "1": single})
        assert {r["hash"] for r in parsed} == {a, b}, parsed
        raw = call("fetchMetadata", source=a)
        assert raw["info"]["files"][1]["path"].endswith("目录二.dat"), raw
        assert call("saveMetadata", source=b, get=True) == single
        call("saveMetadata", source="d" * 40, get=True, expected=(409,))
        assert call("info", hashes=a + "|" + b, get=True) == []
        url = local + "/test.torrent"
        call("fetchMetadata", source=url, expected=(202,))
        for _ in range(40):
            time.sleep(.25)
            meta = call("fetchMetadata", source=url, expected=(200, 202))
            if meta:
                break
        assert meta["hash"] == keep, meta
        print("Adding three torrents", ids)
        assert call("add", urls=a, savepath=save, stopped="true", filePriorities="1,6")["added_torrent_ids"] == [a]
        assert call("add", files={"b.torrent": single}, savepath=save, stopped="true")["added_torrent_ids"] == [b]
        assert call("add", urls=url, savepath=save, stopped="true")["added_torrent_ids"] == [keep]
        call("add", urls=a, savepath=save, stopped="true", expected=(409,))
        assert int(call("count", get=True)) >= 3
        row = client.info(a)
        assert row["state"] == "stoppedDL" and row["private"] and row["size"] == len(payload), row
        exported = call("export", hash=b, get=True)
        # BiglyBT may add UTF-8 encoding to the root, preserving the info dictionary.
        assert exported == single or exported.replace(b"8:encoding5:UTF-8", b"", 1) == single
        assert call("parseMetadata", files={"copy": exported})[0]["hash"] == b
        files = call("files", hash=a, get=True)
        assert [f["priority"] for f in files] == [1, 6], files
        assert len(call("pieceHashes", hash=a, get=True)) == 2
        assert len(call("pieceStates", hash=a, get=True)) == 2
        assert isinstance(call("pieceAvailability", hash=a, get=True), list)
        assert call("webseeds", hash=a, get=True) == []
        assert any(t["url"] == local + "/announce" for t in call("trackers", hash=a, get=True))
        assert call("properties", hash=a, get=True)["comment"] == "qbt-test"
        print("Checking priorities, rename and limits")
        call("filePrio", hash=a, id="0|1", priority=7)
        assert [f["priority"] for f in call("files", hash=a, get=True)] == [7, 7]
        call("filePrio", hash=a, id=1, priority=0)
        assert call("files", hash=a, get=True)[1]["priority"] == 0
        call("filePrio", hash=a, id=1, priority=1)
        call("filePrio", hash=a, id="0|8", priority=6, expected=(409,))
        call("filePrio", hash=a, id="0", priority=4, expected=(400,))
        alias = "重命名 " + prefix
        call("rename", hash=a, name=alias)
        assert client.info(a)["name"] == alias
        call("rename", hash=a, name=" ", expected=(409,))
        for key in ("Upload", "Download"):
            call("set" + key + "Limit", hashes=a + "|" + b, limit=131072)
            assert call(key.lower() + "Limit", hashes=a + "|" + b, get=True) == {a: 131072, b: 131072}
        for method, delta in (("topPrio", -1), ("decreasePrio", 1), ("increasePrio", -1), ("bottomPrio", 1)):
            before = client.info(b)["priority"]
            call(method, hashes=b)
            after = client.info(b)["priority"]
            print(method, before, after)
            assert after == 1 if method == "topPrio" else (after - before) * delta > 0
        print("Checking start, stop, local tracker, recheck, moving data")
        call("start", hashes=keep)
        complete = client.wait(keep, lambda item: item["progress"] == 1 and item["state"].endswith("UP"))
        assert Path(complete["content_path"]) == save / name, complete
        call("setForceStart", hashes=keep, value="true")
        client.wait(keep, lambda row: row["force_start"])
        call("reannounce", hashes=keep)
        assert server.announced.wait(10), "Local tracker did not receive announce"
        call("setForceStart", hashes=keep, value="false")
        client.wait(keep, lambda row: not row["force_start"])
        call("stop", hashes=keep)
        client.wait(keep, lambda row: row["state"].startswith("stopped"))
        call("recheck", hashes=keep)
        client.wait(keep, lambda row: row["state"] == "stoppedUP")
        moved = save / "moved"
        call("setLocation", hashes=keep, location=moved)
        client.wait(keep, lambda row: Path(row["content_path"]) == moved / name)
        assert (moved / name).read_bytes() == payload and not (save / name).exists()
        print("Checking both deletion modes")
        call("delete", hashes=keep, deleteFiles="false")
        assert (moved / name).read_bytes() == payload and not call("info", hashes=keep, get=True)
        assert call("add", urls=keep, savepath=moved, stopped="true")["added_torrent_ids"] == [keep]
        call("delete", hashes=keep, deleteFiles="true")
        assert not call("info", hashes=keep, get=True)
        for _ in range(40):
            if not (moved / name).exists():
                break
            time.sleep(.25)
        assert not (moved / name).exists()
    finally:
        for row in call("info", hashes="|".join(ids), get=True):
            if row["hash"] in ids and Path(row["content_path"]).resolve().is_relative_to(save):
                call("delete", hashes=row["hash"], deleteFiles="false")
    modern_torrents(client, local, save)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path(".verification/primary"))
    parser.add_argument("--port", type=int, default=29832)
    parser.add_argument("--peer-only", action="store_true")
    args = parser.parse_args()
    client = Client(args.root.resolve(), args.port)
    passed = False
    try:
        with ThreadingHTTPServer(("127.0.0.1", 0), FixtureServer) as server:
            server.announced = threading.Event()
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                if args.peer_only:
                    peer_download(client, server)
                else:
                    exercise(client, server)
                passed = True
            finally:
                server.shutdown()
    finally:
        client.call("auth/logout")
        summary = {"passed": passed, "routes": sorted({entry[0] for entry in client.trace}), "calls": client.trace}
        name = "torrent-peer.json" if args.peer_only else "torrent-api.json"
        (client.root / name).write_text(json.dumps(summary, indent=2))
        print("Passed" if passed else "Failed", len(summary["routes"]), "routes exercised", len(client.trace), "requests")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
