"""Send a generated 16-second audio file to the installed simulator app, then verify its report."""

import http.server
import io
import math
import os
import pathlib
import re
import struct
import subprocess
import sys
import threading
import time
import wave

device = sys.argv[1]
bundle = "dev.ytlisten"
audio = io.BytesIO()
with wave.open(audio, "wb") as wav:
    wav.setparams((2, 2, 44100, 0, "NONE", "not compressed"))
    second = b"".join(struct.pack("<hh", *([int(1200 * math.sin(i * 440 * math.tau / 44100))] * 2))
                      for i in range(44100))
    wav.writeframes(second * 16)
data = audio.getvalue()
ranges = []


class Recording(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        match = re.fullmatch(r"bytes=(\d+)-(\d+)", self.headers.get("Range", ""))
        if self.path not in ("/expired", "/recording") or not match:
            self.send_error(400)
            return
        start, end = map(int, match.groups())
        end = min(end, len(data) - 1)
        ranges.append((self.path, start, end))
        if self.path == "/expired" and start > 0:
            self.send_error(403)
            return
        self.send_response(206)
        self.send_header("Content-Type", "audio/wav")
        self.send_header("Content-Length", str(end - start + 1))
        self.send_header("Content-Range", f"bytes {start}-{end}/{len(data)}")
        self.end_headers()
        self.wfile.write(data[start:end + 1])


def simctl(*args):
    return subprocess.check_output(["xcrun", "simctl", *args], text=True).strip()


with http.server.HTTPServer(("127.0.0.1", 0), Recording) as server:
    threading.Thread(target=server.serve_forever, daemon=True).start()
    root = pathlib.Path(simctl("get_app_container", device, bundle, "data"))
    folder = root / "Library/Application Support/Listen"
    report = folder / "download-check.txt"
    os.environ["SIMCTL_CHILD_LISTEN_VERIFY_DOWNLOAD"] = str(server.server_port)
    simctl("launch", device, bundle)
    for _ in range(70):
        if report.is_file():
            break
        time.sleep(0.5)
    else:
        sys.exit("Simulator produced no download report")
    result = report.read_text()
    print(result)
    if not result.startswith("PASS"):
        sys.exit("Simulator download failed")
    rejected = [start for path, start, _ in ranges if path == "/expired"]
    recovered = [start for path, start, _ in ranges if path == "/recording"]
    if len(rejected) < 2 or len(recovered) < 2 or rejected[0] != 0 or rejected[1] <= 0 or recovered[0] != 0:
        sys.exit(f"Expected a mid-transfer rejection and a clean restart, got {ranges}")
    if (folder / "Audio/testaudio01.wav").read_bytes() != data:
        sys.exit("Saved audio differs from the served recording")
    simctl("terminate", device, bundle)
    server.shutdown()
