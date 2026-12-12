"""Read-only SWT views against the isolated .verification/swt Host (requires Pillow).

Run from the repository root with the host already listening on 127.0.0.1:29836.
This run creates/removes its own private torrents and view bindings. The active
fixture transfers 32 KiB through a loopback-only tracker and seed. No desktop
control lease is acquired.
"""

import argparse
from contextlib import contextmanager
from hashlib import sha256
from http.server import ThreadingHTTPServer
from io import BytesIO
import json
import os
from pathlib import Path
import re
import socketserver
import struct
import threading
import time
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request

from PIL import Image
from test_torrents import Client, FixtureServer, Seed, fixture


ROOT = Path(".verification/swt").resolve()
PORT = 29836
ORIGIN = f"http://127.0.0.1:{PORT}"
SIZE = (980, 520)
DOWNLOAD = (
    "GeneralView", "FilesView", "TaggingView", "TorrentOptionsView", "TrackerView",
    "PeersView", "PeersGraphicView", "PiecesView", "PieceMapView", "PieceBlocksView",
    "DownloadActivityView", "TorrentInfoView", "PrivacyView", "ConsoleView",
    "DownloadXferStatsView",
)
STATS = ("SpeedView", "TransferStatsView", "CacheView", "TrackerActivityView",
         "TagStatsView", "XferStatsView")
REQUIRED = {"download": DOWNLOAD, "file": ("FileInfoView",), "global": STATS,
            "log": ("ConsoleView",), "peer": ("PeerPieceMapView",
            "RemotePieceDistributionView", "PeerFilesView", "LoggerView"),
            "tracker": ("ScrapeInfoView",)}


class Views:
    def __init__(self, client, only):
        self.client = client
        self.only = only
        self.run = "swt-view-" + os.urandom(6).hex()
        self.output = ROOT / "view-checks" / self.run
        self.output.mkdir(parents=True)
        self.added = set()
        self.report = {"run": self.run, "inventory": {}, "results": [], "errors": []}
        self.registry = {}

    def save(self):
        text = json.dumps(self.report, indent=2, ensure_ascii=False)
        (self.output / "report.json").write_text(text, encoding="utf-8")
        (ROOT / "views-report.json").write_text(text, encoding="utf-8")

    def desktop(self, route, expected=200, **params):
        url = ORIGIN + "/api/biglybt/v1/desktop/" + route
        data = urlencode(params)
        if route in ("open", "close"):
            body = data.encode()
        else:
            body = None
            url += "?" + data
        headers = {"Origin": ORIGIN, "Referer": ORIGIN + "/"}
        try:
            response = self.client.opener.open(Request(url, data=body, headers=headers), timeout=25)
        except HTTPError as e:
            response = e
        with response:
            raw = response.read()
            assert response.status in (expected if isinstance(expected, tuple) else (expected,)), (
                route, response.status, raw[:220])
            if response.status != 200:
                return None
            if route == "frame":
                assert response.headers.get_content_type() == "image/webp", response.headers
                return response.headers, raw
            return json.loads(raw)

    def add(self, suffix, multi):
        name = self.run + "-" + suffix
        tid, data, _ = fixture(name, "http://127.0.0.1:1", multi=multi)
        assert not self.client.call("info", get=True, hashes=tid)
        result = self.client.call("add", files={name + ".torrent": data},
                                  stopped="true", savepath=ROOT / "downloads")
        assert result["added_torrent_ids"] == [tid], result
        self.added.add(tid)
        self.client.wait(tid, lambda row: row["state"].startswith("stopped"))
        return tid

    def delete(self, tid):
        assert tid in self.added
        self.client.call("delete", hashes=tid, deleteFiles="false")
        for _ in range(40):
            if not self.client.call("info", get=True, hashes=tid):
                self.added.remove(tid)
                return
            time.sleep(.1)
        raise AssertionError("Fixture was not removed")

    def inventory(self, scope, tid):
        selector = {"scope": scope}
        if scope in ("download", "file", "peer", "tracker"):
            selector["hash"] = tid
        rows = self.desktop("views", **selector)
        assert isinstance(rows, list)
        self.report["inventory"][scope] = rows
        assert len({row["id"] for row in rows}) == len(rows)
        assert all(row["id"] and row["viewId"] and row["label"] for row in rows)
        index = {row["viewId"]: row for row in rows}
        self.registry[scope] = index
        missing = set(REQUIRED[scope]) - index.keys()
        if missing:
            self.report["errors"].append(f"{scope} missing {sorted(missing)}")
        if scope == "download" and "PieceBlocksView" in index:
            self.report["blocksHidden"] = index["PieceBlocksView"].get("hidden", False)
        again = self.desktop("views", **selector)
        now = {row["viewId"]: row["id"] for row in again}
        assert all(now.get(name) == index[name]["id"] for name in REQUIRED[scope] if name in index)
        return index

    @contextmanager
    def opened(self, scope, name, tid=None, index=0, expires=False, **params):
        row = self.registry[scope][name]
        assert not row.get("disabled"), row.get("reason", "View disabled")
        selector = {"scope": scope, "id": row["id"], "width": SIZE[0], "height": SIZE[1]}
        if tid is not None:
            selector["hash"] = tid
        if scope == "file":
            selector["index"] = index
        selector.update(params)
        target = self.desktop("open", **selector)["id"]
        assert target and target != row["id"]
        try:
            yield target
        finally:
            self.desktop("close", expected=(200, 410) if expires else 200, id=target)
            self.desktop("frame", expected=410, id=target)

    def frame(self, target, sequence, prefix):
        headers, raw = self.desktop("frame", id=target)
        seq = int(headers["X-Frame"])
        assert seq == sequence, (seq, sequence)
        assert (int(headers["X-Width"]), int(headers["X-Height"])) == SIZE
        assert raw[:4] == b"RIFF" and raw[8:12] == b"WEBP"
        with Image.open(BytesIO(raw)) as image:
            assert image.format == "WEBP" and image.size == SIZE
            rgba = image.convert("RGBA")
            alpha = rgba.getchannel("A").histogram()
            colors = rgba.getcolors(maxcolors=65536)
            count = len(colors) if colors is not None else 65537
            digest = sha256(rgba.tobytes()).hexdigest()
            # Sample the table body beneath PeerFilesView's header. Even an
            # empty model paints alternate row backgrounds and a sort glyph.
            rows = len({rgba.getpixel((x, y)) for x in range(14, 210, 2) for y in range(36, 78, 2)})
        filename = re.sub("[^A-Za-z0-9._-]", "_", prefix) + f"-{seq}.webp"
        (self.output / filename).write_bytes(raw)
        return {"file": filename, "bytes": len(raw), "frame": seq, "colors": count,
                "transparent": alpha[0], "opaque": alpha[255], "pixelHash": digest, "rowColors": rows}

    def check(self, scope, name, tid, *, active=False, **params):
        record = {"scope": scope, "viewId": name, "active": active, "opened": False, "closed": False, "frames": []}
        self.report["results"].append(record)
        try:
            with self.opened(scope, name, None if scope in ("global", "log") else tid, **params) as target:
                record["opened"] = True
                for seq in (1, 2, 3):
                    if seq > 1:
                        time.sleep(.20 if seq == 2 else 1.05)
                    frame = self.frame(target, seq, ("active-" if active else "") + scope + "-" + name)
                    record["frames"].append(frame)
                    if (seq >= 2 and frame["colors"] > 2 and frame["opaque"] > 0
                            and (name != "PeerFilesView" or frame["rowColors"] > 5)):
                        break
            record["closed"] = True
            record["content"] = frame["colors"] > 1 and frame["opaque"] > 0
            if name == "PeerFilesView":
                assert frame["rowColors"] > 5, "No file text in the peer table body"
            if not record["content"]:
                # A stopped private torrent has no live peers or blocks.
                # Separate a uniform canvas from a failure to open/decode.
                if active or name not in ("PeersGraphicView", "PieceBlocksView", "PiecesView"):
                    raise AssertionError("Uniform or fully transparent WebP")
                record["note"] = "No peer/block activity. Uniform WebP, needs active-fixture review."
            print(scope, name, "colors", frame["colors"], "bytes", frame["bytes"], flush=True)
        except Exception as e:
            record["error"] = repr(e)
            self.report["errors"].append(f"{scope}/{name}: {e!r}")
            print(scope, name, "FAIL", repr(e), flush=True)
        self.save()

    def switching(self, first):
        other = self.add("second.bin", False)
        view = self.registry["download"]["GeneralView"]["id"]
        self.desktop("open", expected=410, scope="download", hash=first, id=view + "-invalid")
        self.desktop("open", expected=404, scope="file", hash=first, index=999,
                     id=self.registry["file"]["FileInfoView"]["id"])
        with self.opened("download", "GeneralView", first, expires=True) as a, \
                self.opened("download", "GeneralView", other) as b, \
                self.opened("file", "FileInfoView", first, index=1, expires=True) as file:
            assert len({a, b, file}) == 3
            frames = [self.frame(a, 1, "first"), self.frame(b, 1, "second"),
                      self.frame(file, 1, "second-file")]
            self.report["switching"] = frames
            assert frames[0]["pixelHash"] != frames[1]["pixelHash"], "Same pixels for different torrents"
            self.delete(first)
            self.desktop("frame", expected=410, id=a)
            self.desktop("frame", expected=410, id=file)
            self.desktop("open", expected=404, scope="download", hash=first, id=view)
            frames.append(self.frame(b, 2, "second"))
            self.report["removedTargetsRejected"] = True

    def active(self):
        with ThreadingHTTPServer(("127.0.0.1", 0), FixtureServer) as tracker, \
                socketserver.ThreadingTCPServer(("127.0.0.1", 0), Seed) as seed:
            local = f"http://127.0.0.1:{tracker.server_port}"
            name = self.run + "-live.bin"
            tid, torrent, content = fixture(name, local)
            seed.daemon_threads = True
            seed.sent, seed.payload, seed.tid = 0, content, bytes.fromhex(tid)
            seed.ready, seed.release = threading.Event(), threading.Event()
            tracker.announced = threading.Event()
            tracker.peers = b"\x7f\x00\x00\x01" + struct.pack(">H", seed.server_address[1])
            for server in (tracker, seed):
                threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                call = self.client.call
                assert not call("info", get=True, hashes=tid)
                result = call("add", files={"active.torrent": torrent}, stopped="true",
                              savepath=ROOT / "downloads")
                assert result["added_torrent_ids"] == [tid], result
                self.added.add(tid)
                assert self.client.info(tid)["private"]
                for scope in ("download", "file", "peer", "tracker"):
                    self.inventory(scope, tid)
                call("setForceStart", hashes=tid, value="true")
                assert tracker.announced.wait(12) and seed.ready.wait(16), self.client.info(tid)
                peer = f"127.0.0.1:{seed.server_address[1]}"
                url = local + "/announce"
                snapshot = call("sync/torrentPeers", hash=tid, rid=0, get=True)
                assert set(snapshot["peers"]) == {peer}, snapshot
                assert any(row["url"] == url for row in call("trackers", hash=tid, get=True))
                self.report["active"] = {"peer": peer, "tracker": url}
                for scope, names, params in [
                    ("peer", REQUIRED["peer"], {"peer": peer}),
                    ("tracker", REQUIRED["tracker"], {"tracker": url}),
                    ("file", REQUIRED["file"], {"index": 0}),
                    ("download", ("PeersGraphicView", "PieceMapView", "PieceBlocksView"), {}),
                ]:
                    for view in names:
                        self.check(scope, view, tid, active=True, **params)
                with self.opened("peer", "PeerPieceMapView", tid, peer=peer, expires=True) as peer_target:
                    self.frame(peer_target, 1, "before-disconnect")
                    seed.release.set()
                    self.client.wait(tid, lambda row: row["progress"] == 1)
                    call("stop", hashes=tid)
                    self.client.wait(tid, lambda row: row["state"] == "stoppedUP")
                    assert (ROOT / "downloads" / name).read_bytes() == content
                    self.desktop("frame", expected=410, id=peer_target)
                    self.desktop("open", expected=410, scope="peer", hash=tid, peer=peer,
                                 id=self.registry["peer"]["PeerPieceMapView"]["id"])
                    self.report["active"].update({"disconnectedPeerRejected": True, "received": len(content)})
                self.delete(tid)
            finally:
                seed.release.set()
                seed.shutdown()
                tracker.shutdown()

    def execute(self):
        try:
            status = self.desktop("status")
            assert status["available"] and status["view"], status.get("reason")
            self.report["background"] = status["background"]
            tid = self.add("first", True) if self.only != "active" else None
            for scope in ("download", "file", "global", "log"):
                if self.only and scope != self.only:
                    continue
                try:
                    index = self.inventory(scope, tid)
                except Exception as e:
                    self.report["errors"].append(f"{scope}/inventory: {e!r}")
                    print(scope, "inventory FAIL", repr(e), flush=True)
                    continue
                for name in index:
                    if scope == "global" and name not in STATS and not name.startswith(("DHT", "Vivaldi")):
                        continue
                    self.check(scope, name, tid)
            if not self.only and "download" in self.registry and "file" in self.registry:
                self.switching(tid)
            if not self.only or self.only == "active":
                self.active()
        except Exception as e:
            self.report["errors"].append(f"fixture/switching: {e!r}")
        finally:
            for tid in list(self.added):
                try:
                    self.delete(tid)
                except Exception as e:
                    self.report["errors"].append(f"cleanup: {e!r}")
            self.save()
        print("Reports:", self.output, ROOT / "views-report.json")
        print("Checked", len(self.report["results"]), "views")
        if self.report["errors"]:
            raise SystemExit("\n".join(self.report["errors"]))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--only", choices=("download", "file", "global", "log", "active"))
    args = parser.parse_args()
    if ROOT.name != "swt" or ROOT.parent != Path(".verification").resolve():
        raise SystemExit("Expected .verification/swt")
    Views(Client(ROOT, PORT), args.only).execute()
