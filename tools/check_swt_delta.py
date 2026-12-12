"""Verify WebP incremental frames on the isolated SwtFixture (29836, Pillow).

Run from the repository root with the fixture ready. Both HTTP sessions
are read-only. Run separately from checks which change this fixture's UI.
"""

from contextlib import ExitStack
from dataclasses import dataclass
from hashlib import sha256
from io import BytesIO
import json
import os
from statistics import median
import time
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request

from PIL import Image

from check_swt_controls import wait_for
from check_swt_views import Client, ORIGIN, PORT, ROOT


@dataclass
class Frame:
    seq: int
    paint: int
    image: Image.Image
    bytes: int
    latency: float
    received: float


def fetch(client, action, expected, **params):
    url = ORIGIN + "/api/biglybt/v1/desktop/" + action + "?" + urlencode(params)
    request = Request(url, headers={"Origin": ORIGIN, "Referer": ORIGIN + "/"})
    start = time.perf_counter()
    try:
        response = client.opener.open(request, timeout=15)
    except HTTPError as exc:
        response = exc
    with response:
        data = response.read()
        end = time.perf_counter()
        assert response.status == expected, (action, response.status, expected, data[:90])
        return response.headers, data, round((end - start) * 1000, 2), end


def windows(client):
    rows = json.loads(fetch(client, "windows", 200)[1])
    main = next(row for row in rows if row["main"])
    assert main["title"] == "Isolated BiglyBT"
    child = next(row for row in rows if row["title"] == "Existing child")
    assert child["parent"] == main["id"]
    return main["id"], child["id"]


class Check:
    def __init__(self):
        self.output = ROOT / "delta-checks" / os.urandom(6).hex()
        self.output.mkdir(parents=True)
        self.report = {"frames": [], "passed": False}

    def frame(self, client, target, name, base=None, *, previous=None, idle=False):
        """base=None requests the legacy protocol. previous is supplied only for matching bases."""
        query = {"id": target, "repaint": "true"}
        if base is not None:
            query["base"] = base
        headers, data, latency, at = fetch(client, "frame", 204 if idle else 200, **query)
        seq, paint = int(headers["X-Frame"]), int(headers["X-Paint"])
        origin = int(headers["X-Base"]) if base is not None else int(headers.get("X-Base", "0"))
        row = {"name": name, "bytes": len(data), "ms": latency, "base": base, "responseBase": origin,
               "status": 204 if idle else 200, "frame": seq, "paint": paint}
        self.report["frames"].append(row)
        assert seq > 0 and paint > 0, row
        assert origin == (previous.seq if previous else 0), row
        if previous:
            assert seq > previous.seq and paint >= previous.paint, row
        if idle:
            assert previous and not data and paint == previous.paint, row
            return Frame(seq, paint, previous.image, 0, latency, at)

        assert headers.get_content_type() == "image/webp" and data[:4] == b"RIFF", row
        assert data[8:16] == b"WEBPVP8L", ("Expected a lossless WebP", row)
        (self.output / f"{name}.webp").write_bytes(data)
        size = (int(headers["X-Width"]), int(headers["X-Height"]))
        with Image.open(BytesIO(data)) as decoded:
            assert decoded.format == "WEBP"
            image = decoded.convert("RGBA")
        row.update({"viewport": size, "encoded": image.size})
        if previous is None:
            assert image.size == size, row
        else:
            assert paint > previous.paint, row
            left, top = int(headers["X-Left"]), int(headers["X-Top"])
            row["offset"] = [left, top]
            assert size == previous.image.size and image.size != size, row
            assert 0 <= left <= size[0] - image.width and 0 <= top <= size[1] - image.height, row
            assert left <= 322 < left + image.width and top <= 76 < top + image.height, row
            restored = previous.image.copy()
            # Replace the whole rectangle, including transparent pixels.
            restored.paste(image, (left, top))
            restored.save(self.output / f"{name}-reconstructed.png")
            image = restored
        row["sha256RGBA"] = sha256(image.tobytes()).hexdigest()
        return Frame(seq, paint, image, len(data), latency, at)

    def execute(self, a, b):
        main, child = windows(a)
        other, _ = windows(b)
        assert main != other
        # A target belongs to its issuing HTTP session even for the same SWT shell.
        fetch(a, "frame", 410, id=other, base=0)
        fetch(b, "frame", 410, id=main, base=0)
        current = self.frame(a, main, "initial", 0)
        peer = self.frame(b, other, "new-session", current.seq)
        assert current.image.tobytes() == peer.image.tobytes()
        smaller = self.frame(a, child, "new-target", current.seq)
        assert smaller.image.size != current.image.size
        print("PASS initial full frame, target and session isolation")

        # Use warm 204 responses so encoder warm-up does not skew the interval.
        idle, starts = [], []
        for step in range(7):
            starts.append(time.perf_counter())
            current = self.frame(a, main, f"idle-{step}", current.seq, previous=current, idle=True)
            idle.append(current.received)
        intervals = [round((y - x) * 1000, 2) for x, y in zip(idle, idle[1:])]
        self.report["idleIntervalsMs"] = intervals
        # A late delivery can compress successive response intervals. Every
        # capture lies between its request and receipt. Check the 200 ms bound
        # on every pair of capture windows, including the full seven-frame run.
        for i, start in enumerate(starts):
            for j in range(i + 1, len(idle)):
                assert idle[j] - start >= .200 * (j - i), (i, j, intervals)
        print("PASS no-change 204, per-target 5 fps limit, intervals (ms)", intervals)

        painted = ROOT / "painted"
        version = int(painted.read_text())
        patches, full = [], []
        for step in range(5):
            # Observe unthrottled end-to-end latency separately from rate limiting.
            time.sleep(.22)
            with (ROOT / "swt-cmd").open("x", encoding="utf-8") as command:
                command.write("repaint")
            version += 1
            wait_for(lambda: painted.read_text().strip() == str(version), "No real SWT repaint")
            prior = current
            current = self.frame(a, main, f"patch-{step}", prior.seq, previous=prior)
            reference = self.frame(b, other, f"legacy-{step}")
            color = (255, 0, 0, 255) if version & 1 else (0, 0, 255, 255)
            assert prior.image.getpixel((322, 76)) != color and current.image.getpixel((322, 76)) == color
            assert current.image.size == reference.image.size
            assert current.image.tobytes() == reference.image.tobytes(), ("RGBA mismatch", step)
            patches.append(current)
            full.append(reference)

        totals = {"patchBytes": sum(f.bytes for f in patches), "fullBytes": sum(f.bytes for f in full),
                  "patchMedianMs": median(f.latency for f in patches), "fullMedianMs": median(f.latency for f in full)}
        totals["savedPercent"] = round(100 * (1 - totals["patchBytes"] / totals["fullBytes"]), 2)
        self.report["repaint"] = totals
        assert totals["patchBytes"] < totals["fullBytes"], totals
        print("PASS five lossless repaints match independent legacy full frames", totals)

        recovered = self.frame(a, main, "stale", prior.seq)
        assert recovered.seq > current.seq and recovered.image.tobytes() == current.image.tobytes()
        self.frame(a, main, "after-recovery", recovered.seq, previous=recovered, idle=True)
        reset = self.frame(a, main, "force-full", 0)
        assert reset.image.tobytes() == recovered.image.tobytes()
        self.frame(a, child, "child-unchanged", smaller.seq, previous=smaller, idle=True)
        print("PASS stale reference recovery, forced full frame and unchanged child")
        self.report["passed"] = True


def main():
    assert ROOT.name == "swt" and PORT == 29836
    with ExitStack() as stack:
        clients = []
        for _ in range(2):
            client = Client(ROOT, PORT)
            stack.callback(client.call, "auth/logout")
            clients.append(client)
        test = Check()
        try:
            test.execute(*clients)
        finally:
            report = json.dumps(test.report, indent=2)
            (test.output / "report.json").write_text(report, encoding="utf-8")
            (ROOT / "delta-report.json").write_text(report, encoding="utf-8")
            print("Report", test.output)


if __name__ == "__main__":
    main()
