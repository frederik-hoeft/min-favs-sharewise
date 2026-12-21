"""Serve a persistent marker and the image build identity over HTTP."""

from __future__ import annotations

from http.server import BaseHTTPRequestHandler, HTTPServer
import os
from pathlib import Path
import uuid

DATA = Path("/data")
MARKER = DATA / "marker"
BUILD_ID = os.environ.get("BUILD_ID", "unknown")


def marker_text() -> str:
    DATA.mkdir(parents=True, exist_ok=True)
    if not MARKER.exists():
        MARKER.write_text(str(uuid.uuid4()), encoding="utf-8")
    return MARKER.read_text(encoding="utf-8").strip()


class Handler(BaseHTTPRequestHandler):
    def do_GET(self) -> None:
        if self.path in ("/", "/marker"):
            body = marker_text().encode("utf-8")
        elif self.path == "/build":
            body = BUILD_ID.encode("utf-8")
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format: str, *args: object) -> None:
        return


def main() -> None:
    marker_text()
    HTTPServer(("0.0.0.0", 8080), Handler).serve_forever()


if __name__ == "__main__":
    main()
