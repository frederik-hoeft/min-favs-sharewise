"""Records what the Finance Messaging Gateway and Finance say to each other, and loses chosen answers.

It terminates the gateway's TLS and forwards the path, body, credential and content headers of each
request over its own verified TLS connection. Every answered attempt becomes one JSON line on stdout.
Credentials are never written, only the fingerprint of the public certificate that signed them.
While the file ``LOSE_NEXT`` exists, the next successful answer is dropped after Finance committed.
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import http.client
import json
import os
import ssl
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

LOSE_NEXT = Path("/tmp/lose-next")
FORWARDED = ("Authorization", "Content-Type", "Accept")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 30
    target: str
    trust: ssl.SSLContext

    def do_POST(self) -> None:
        body = self.rfile.read(int(self.headers["Content-Length"]))
        upstream = urlsplit(self.target)
        connection = http.client.HTTPSConnection(upstream.hostname, upstream.port, context=self.trust, timeout=30)
        try:
            headers = {name: self.headers[name] for name in FORWARDED if self.headers[name]}
            connection.request("POST", self.path, body, headers)
            response = connection.getresponse()
            answer, status = response.read(), response.status
            content_type = response.getheader("Content-Type", "application/octet-stream")
        finally:
            connection.close()
        lost = status == 200 and _take(LOSE_NEXT)
        print(json.dumps({"path": self.path, "fact": body.decode("utf-8"), "status": status,
                          "outcome": json.loads(answer).get("outcome") if status == 200 else None,
                          "lost": lost, "at": time.time(),
                          "signer": signer(self.headers["Authorization"])}), flush=True)
        if lost:
            self.close_connection = True
            return
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(answer)))
        self.end_headers()
        self.wfile.write(answer)

    def log_message(self, *_: object) -> None:
        """Only the recorded attempts belong on stdout."""


def signer(authorization: str | None) -> str | None:
    """SHA-256 of the leaf certificate in a Service JWT's header; None if there is none."""
    encoded = (authorization or "").removeprefix("Bearer ").split(".")[0]
    try:
        header = json.loads(base64.urlsafe_b64decode(encoded + "=" * (-len(encoded) % 4)))
        return hashlib.sha256(base64.b64decode(header["x5c"][0])).hexdigest()
    except (binascii.Error, ValueError, KeyError, TypeError, IndexError):
        return None


def _take(marker: Path) -> bool:
    """Whether this request is the one that removed the marker."""
    try:
        os.unlink(marker)
        return True
    except FileNotFoundError:
        return False


def serve(target: str, certificate: str, key: str, trust: str, address: tuple[str, int]) -> ThreadingHTTPServer:
    handler = type("TargetHandler", (Handler,), {
        "target": target, "trust": ssl.create_default_context(cafile=trust)})
    server = ThreadingHTTPServer(address, handler)
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(certificate, key)
    # The handshake belongs to the connection's own thread, not to the accepting one.
    server.socket = tls.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    return server


if __name__ == "__main__":
    serve(sys.argv[1], "/run/tls/tls.crt", "/run/tls/tls.key", "/run/trust/ca.pem", ("", 8443)).serve_forever()
