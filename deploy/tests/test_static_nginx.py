"""Checks for the cluster static Nginx export using a disposable HTTP listener.

Requires local nginx; no Docker or Node needed. TLS and /api belong to Traefik.
"""

import http.client
import shutil
import socket
import subprocess
import tempfile
import time
import unittest
from contextlib import ExitStack
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
NGINX_STATIC = ROOT / "src/frontend/nginx/static.conf"


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


@unittest.skipUnless(shutil.which("nginx"), "Nginx is not available locally")
class StaticNginxTests(unittest.TestCase):
    def setUp(self):
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        self.directory = Path(self.stack.enter_context(tempfile.TemporaryDirectory(prefix="sharewise-static-nginx-")))
        self.directory.chmod(0o755)
        self.http_port = free_port()
        self.health_port = free_port()
        self._prepare_static_site()
        self._prepare_nginx()
        self.process = subprocess.Popen(
            ["nginx", "-c", str(self.directory / "nginx.conf"), "-g", "daemon off;"],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.PIPE,
        )
        self.stack.callback(self._stop_nginx)
        for _ in range(50):
            if self.process.poll() is not None:
                self.fail(f"Nginx exited: {self.process.stderr.read().decode()}")
            try:
                status, _, body = self.request("/")
                if status == 200 and body == b"Landing":
                    break
            except OSError:
                time.sleep(0.1)
        else:
            self.fail("Nginx did not start")

    def _prepare_static_site(self):
        self.site = self.directory / "site"
        (self.site / "app").mkdir(parents=True)
        (self.site / "_next/static").mkdir(parents=True)
        (self.site / "index.html").write_text("Landing")
        (self.site / "app.html").write_text("Workspace")
        (self.site / "_next/static/example.js").write_text("const page = 1;")
        (self.site / ".env").write_text("hidden")

    def _prepare_nginx(self):
        config = NGINX_STATIC.read_text()
        config = (config
            .replace("listen 80 default_server;", f"listen 127.0.0.1:{self.http_port} default_server;")
            .replace("listen 127.0.0.1:8081;", f"listen 127.0.0.1:{self.health_port};")
            .replace("/usr/share/nginx/html", str(self.site)))
        (self.directory / "static.conf").write_text(config)
        (self.directory / "nginx.conf").write_text(
            f"worker_processes 1;\npid {self.directory / 'nginx.pid'};\n"
            f"error_log {self.directory / 'error.log'} info;\n"
            "events { worker_connections 128; }\n"
            f"http {{ include /etc/nginx/mime.types; include {self.directory / 'static.conf'}; }}\n"
        )
        subprocess.run(["nginx", "-t", "-c", str(self.directory / "nginx.conf")],
                       capture_output=True, check=True)

    def _stop_nginx(self):
        if self.process.poll() is None:
            self.process.terminate()
        try:
            self.process.communicate(timeout=5)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.communicate()

    def request(self, path):
        connection = http.client.HTTPConnection("127.0.0.1", self.http_port, timeout=3)
        try:
            connection.request("GET", path)
            response = connection.getresponse()
            return response.status, dict(response.getheaders()), response.read()
        finally:
            connection.close()

    def test_static_routes_cache_and_dotfiles(self):
        status, headers, body = self.request("/")
        self.assertEqual(status, 200)
        self.assertEqual(body, b"Landing")
        self.assertIn("no-store", headers.get("Cache-Control", "").lower())
        status, headers, body = self.request("/_next/static/example.js")
        self.assertEqual(status, 200)
        self.assertIn("max-age=31536000", headers.get("Cache-Control", ""))
        status, _, _ = self.request("/.env")
        self.assertEqual(status, 404)

    def test_api_is_not_proxied(self):
        status, _, _ = self.request("/api/system/v1/health")
        self.assertEqual(status, 404)

    def test_public_health_is_not_on_port_80(self):
        status, _, _ = self.request("/health")
        self.assertEqual(status, 404)

    def test_health_is_loopback_only(self):
        connection = http.client.HTTPConnection("127.0.0.1", self.health_port, timeout=3)
        try:
            connection.request("GET", "/health")
            response = connection.getresponse()
            self.assertEqual(response.status, 200)
        finally:
            connection.close()


if __name__ == "__main__":
    unittest.main()
