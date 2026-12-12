"""Stage 5. Exercise advanced torrent routes in the isolated integration host."""
import argparse
import json
import os
from pathlib import Path
import socket
import socketserver
import struct
import sys
import threading
import time
import traceback

from test_torrents import Client, FixtureServer, Seed, ThreadingHTTPServer, fixture


def organization(c, tid, save, base, content):
    call = c.call
    cat, one, two = (f"{save.name}-{n}" for n in ("分类", "red", "blue"))
    before = call("sync/maindata", rid=0, get=True)
    assert before["full_update"] and tid in before["torrents"]
    try:
        call("createCategory", category=cat, savePath=save)
        call("createCategory", category=cat, savePath=save, expected=(409,))
        call("editCategory", category=cat, savePath=save, ratioLimit=5)
        assert call("categories", get=True)[cat]["ratio_limit"] == 5
        call("setCategory", hashes=tid, category=cat)
        assert c.info(tid)["category"] == cat
        call("createTags", tags=one + "," + two)
        assert {one, two} <= set(call("tags", get=True))
        call("addTags", hashes=tid, tags=one)
        assert one in c.info(tid)["tags"]
        call("setTags", hashes=tid, tags=two)
        assert c.info(tid)["tags"] == two, c.info(tid)["tags"]
        diff = call("sync/maindata", rid=before["rid"], get=True)
        assert diff["torrents"][tid]["category"] == cat and diff["torrents"][tid]["tags"] == two
        retry = call("sync/maindata", rid=before["rid"], get=True)
        assert retry["torrents"][tid]["tags"] == two
        call("removeTags", hashes=tid, tags=two)
        assert c.info(tid)["tags"] == ""
        call("setCategory", hashes=tid, category="")
        assert c.info(tid)["category"] == ""
    finally:
        call("deleteTags", tags=one + "," + two)
        call("removeCategories", categories=cat)
    assert not {one, two}.intersection(call("tags", get=True))
    assert cat not in call("categories", get=True)
    removed = call("sync/maindata", rid=retry["rid"], get=True)
    assert cat in removed["categories_removed"] and one in removed["tags_removed"]


def advanced(c, tid, save, base, content):
    call = c.call
    call("setShareLimits", hashes=tid, ratioLimit=2.75, seedingTimeLimit=150,
         inactiveSeedingTimeLimit=72, shareLimitAction="Stop", shareLimitsMode="MatchAll")
    row = c.info(tid)
    assert row["ratio_limit"] == 2.75 and row["seeding_time_limit"] == 150
    assert row["inactive_seeding_time_limit"] == 72 and row["share_limit_action"] == "Stop"
    assert row["share_limits_mode"] == "MatchAll"
    for method, field in (("toggleSequentialDownload", "seq_dl"), ("toggleFirstLastPiecePrio", "f_l_piece_prio")):
        call(method, hashes=tid)
        assert c.info(tid)[field], field
        call(method, hashes=tid)
        assert not c.info(tid)[field], field
    call("setSuperSeeding", hashes=tid, value="true")
    assert c.info(tid)["super_seeding"]
    call("setSuperSeeding", hashes=tid, value="false")
    assert not c.info(tid)["super_seeding"]
    call("setComment", hashes=tid, comment="说明 " + save.name)
    assert c.info(tid)["comment"] == "说明 " + save.name, c.info(tid)["comment"]
    call("setAutoManagement", hashes=tid, enable="true")
    assert c.info(tid)["auto_tmm"]
    call("setAutoManagement", hashes=tid, enable="false")
    assert not c.info(tid)["auto_tmm"]
    call("setSavePath", id=tid, path=save / "final")
    assert Path(c.info(tid)["save_path"]) == save / "final"
    call("setDownloadPath", id=tid, path=save / "temp")
    row = c.info(tid)
    assert Path(row["download_path"]) == save / "temp" and Path(row["save_path"]) == save / "final"
    assert Path(row["content_path"]).parent == save / "temp"
    call("setDownloadPath", id=tid, path="")
    assert Path(c.info(tid)["content_path"]).parent == save / "final"


def trackers(c, tid, save, base, content):
    call = c.call
    urls = lambda: {row["url"] for row in call("trackers", hash=tid, get=True) if row["tier"] >= 0}
    a, b, d = (base + "/" + x for x in "abd")
    call("addTrackers", hash=tid, urls=a + "\n" + b)
    assert {a, b} <= urls(), urls()
    call("editTracker", hash=tid, url=a, newUrl=d, tier=0)
    assert a not in urls() and d in urls(), urls()
    call("removeTrackers", hash=tid, urls=b + "|" + d)
    assert urls() == {base + "/announce"}, urls()


def webseeds(c, tid, save, base, content):
    call = c.call
    a, b, d = (base + "/" + x for x in "abd")
    seeds = lambda: {row["url"] for row in call("webseeds", hash=tid, get=True)}
    call("addWebSeeds", hash=tid, urls=a + "|" + b)
    assert seeds() == {a, b}, seeds()
    call("editWebSeed", hash=tid, origUrl=a, newUrl=d)
    assert seeds() == {b, d}, seeds()
    call("removeWebSeeds", hash=tid, urls=b + "|" + d)
    assert not seeds(), seeds()


def files(c, tid, save, base, content):
    call = c.call
    rows = call("files", hash=tid, get=True)
    old = rows[0]["name"]
    new = old.split("/")[0] + "/new.bin"
    call("downloadFile", hash=tid, file="0", get=True, expected=(409,))
    call("renameFile", hash=tid, oldPath=old, newPath="../outside.bin", expected=(409,))
    call("renameFile", hash=tid, oldPath=old, newPath=new)
    assert call("files", hash=tid, get=True)[0]["name"] == new
    newdir = save.name + "-renamed"
    call("renameFolder", hash=tid, oldPath=new.split("/")[0], newPath=newdir)
    updated = call("files", hash=tid, get=True)
    assert updated[0]["name"] == newdir + "/new.bin", updated


def peers(c, tid, save, base, content):
    call = c.call
    server = c.test_server
    with socketserver.ThreadingTCPServer(("127.0.0.1", 0), Seed) as seed:
        seed.daemon_threads = True
        seed.sent = 0
        seed.payload = content
        seed.tid = bytes.fromhex(tid)
        seed.ready = threading.Event()
        seed.release = threading.Event()
        server.peers = b"\x7f\x00\x00\x01" + struct.pack(">H", seed.server_address[1])
        threading.Thread(target=seed.serve_forever, daemon=True).start()
        try:
            call("setForceStart", hashes=tid, value="true")
            assert seed.ready.wait(20), c.info(tid)
            view = call("sync/torrentPeers", hash=tid, rid=0, get=True)
            assert view["full_update"] and any(p["ip"] == "127.0.0.1" for p in view["peers"].values()), view
            call("addPeers", hashes=tid, peers="invalid", expected=(400,))
            # Private downloads must refuse a manually injected peer.
            result = call("addPeers", hashes=tid, peers=f"127.0.0.1:{seed.server_address[1]}")
            assert result[tid] == {"added": 0, "failed": 1}, result
            seed.release.set()
            if c.completion_delay_ms is None:
                c.wait(tid, lambda row: row["progress"] == 1)
            else:
                # The piece count reaches 100% roughly one peer scheduler tick
                # before the host switches to seeding. Target that transition.
                end = time.monotonic() + 12
                while c.info(tid)["progress"] < 1:
                    if time.monotonic() >= end:
                        raise AssertionError("Local peer download did not complete")
                    time.sleep(.001)
                time.sleep(c.completion_delay_ms / 1000)
            call("stop", hashes=tid)
            c.wait(tid, lambda row: row["state"] == "stoppedUP")
            if c.completion_delay_ms is not None:
                time.sleep(.25)
                assert c.info(tid)["state"] == "stoppedUP", "Closed torrent resumed seeding"
            delta = call("sync/torrentPeers", hash=tid, rid=view["rid"], get=True)
            assert set(delta["peers_removed"]) == set(view["peers"]), delta
            file = call("files", hash=tid, get=True)[0]["name"]
            assert call("downloadFile", hash=tid, file=file, get=True) == content
            assert call("downloadFile", hash=tid, file=0, get=True) == content
        finally:
            seed.release.set()
            seed.shutdown()
            server.peers = b""
    # Reserve a dedicated local loopback address. Do not ban the address used by the host or browser.
    with socket.socket() as listener:
        listener.bind(("127.0.0.254", 0))
        call("transfer/banPeers", peers="127.0.0.254:" + str(listener.getsockname()[1]))
    saved = c.root / "profile" / "banips.config"
    for _ in range(20):
        if saved.is_file() and b"127.0.0.254" in saved.read_bytes():
            break
        time.sleep(.25)
    assert b"127.0.0.254" in saved.read_bytes(), "Loopback ban was not persisted"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path(".verification/primary"))
    parser.add_argument("--port", type=int, default=29832)
    parser.add_argument("--only", nargs="*")
    parser.add_argument("--completion-race", type=int, nargs="?", const=102, metavar="MS",
                        help="In the peers check, issue stop MS after the last piece (default 102)")
    args = parser.parse_args()
    if args.completion_race is not None and args.completion_race < 0:
        parser.error("--completion-race must be nonnegative")
    c = Client(args.root.resolve(), args.port)
    c.completion_delay_ms = args.completion_race
    failures = []
    with ThreadingHTTPServer(("127.0.0.1", 0), FixtureServer) as server:
        server.announced = threading.Event()
        c.test_server = server
        threading.Thread(target=server.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{server.server_port}"
        for check in (organization, advanced, trackers, webseeds, files, peers):
            if args.only and check.__name__ not in args.only:
                continue
            print("Running", check.__name__)
            token = "adv-" + os.urandom(6).hex()
            save = c.root / "downloads" / token
            save.mkdir()
            tid, torrent, payload = fixture(token + "-data", base, check is files)
            try:
                c.call("add", files={"fixture.torrent": torrent}, savepath=save, stopped="true")
                check(c, tid, save, base, payload)
                print("PASS", check.__name__)
            except Exception:
                failures.append(check.__name__)
                traceback.print_exc()
            finally:
                for row in c.call("info", hashes=tid, get=True):
                    if row["hash"] == tid and token in row["content_path"] and Path(row["content_path"]).resolve().is_relative_to(c.root / "downloads"):
                        c.call("delete", hashes=tid, deleteFiles="false")
        server.shutdown()
    c.call("auth/logout")
    summary = {"failures": failures, "routes": sorted({entry[0] for entry in c.trace}), "calls": c.trace}
    report = "advanced-subset.json" if args.only else "advanced.json"
    (c.root / report).write_text(json.dumps(summary, indent=2))
    print(len(summary["routes"]), "routes", len(c.trace), "requests", failures)
    return int(bool(failures))


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    raise SystemExit(main())
