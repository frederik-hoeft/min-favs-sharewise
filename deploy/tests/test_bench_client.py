"""Daemon-free curl transport tests."""

import importlib.util
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


BENCH = Path(__file__).resolve().parents[1] / "bench"
for name in ("summary", "workload", "client"):
    spec = importlib.util.spec_from_file_location(name, BENCH / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)

client = sys.modules["client"]


class CurlTransportTests(unittest.TestCase):
    def setUp(self) -> None:
        self.ca_dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.ca_dir.cleanup)
        self.ca = Path(self.ca_dir.name) / "ca.pem"
        self.ca.write_text("-----BEGIN CERTIFICATE-----\nM\n-----END CERTIFICATE-----\n")
        self.ca_env = patch.dict(os.environ, {"SHAREWISE_BENCH_CA": str(self.ca)}, clear=False)
        self.ca_env.start()
        self.addCleanup(self.ca_env.stop)

    def _transport(self, host="localhost", port="28445"):
        return client.CurlTransport(
            host, port, Path("/tmp"),
            connect_host="traefik.kube-system.svc.cluster.local",
            connect_port="9443",
        )

    def _response(self, returncode):
        transport = self._transport()
        completed = unittest.mock.Mock()
        completed.returncode = returncode
        completed.stdout = '{"ok":true}\n200'
        with patch("client.subprocess.run", return_value=completed):
            return transport.request("GET", "/api/system/v1/health")

    def test_curl_timeout_exit_is_timed_out(self):
        response = self._response(28)
        self.assertTrue(response.timed_out)
        self.assertEqual(response.status, 0)

    def test_other_curl_failures_are_errors_not_timeouts(self):
        response = self._response(6)
        self.assertFalse(response.timed_out)
        self.assertEqual(response.status, 0)

    def test_main_requires_explicit_connect_host_and_port(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            report = Path(temp) / "result.json"
            env = {
                "SHAREWISE_PUBLIC_HOST": "localhost",
                "SHAREWISE_BENCH_REPORT": str(report),
                "SHAREWISE_BENCH_LAUNCHER": "k3d",
                "SHAREWISE_INFRA_REVISION": "abc123",
            }
            with patch.dict("os.environ", env, clear=True):
                with self.assertRaises(RuntimeError) as raised:
                    client.main()
        self.assertIn("SHAREWISE_BENCH_CONNECT_HOST", str(raised.exception))

    def test_k3d_connect_to_uses_traefik_service(self):
        transport = client.CurlTransport(
            "localhost", "28445", Path("/tmp"),
            connect_host="traefik.kube-system.svc.cluster.local",
            connect_port="9443",
        )
        completed = unittest.mock.Mock()
        completed.returncode = 0
        completed.stdout = '{"ok":true}\n200'
        with patch("client.subprocess.run", return_value=completed) as run:
            transport.request("GET", "/api/system/v1/health")
        argv = run.call_args.args[0]
        self.assertIn(
            "localhost:28445:traefik.kube-system.svc.cluster.local:9443",
            argv,
        )
        self.assertIn("--cacert", argv)
        self.assertNotIn("--insecure", argv)

    def test_missing_ca_fails_before_a_request(self) -> None:
        transport = self._transport()
        with patch.dict(os.environ, {"SHAREWISE_BENCH_CA": ""}, clear=False):
            with self.assertRaisesRegex(RuntimeError, "SHAREWISE_BENCH_CA"):
                transport.request("GET", "/api/system/v1/health")

    def test_k3d_launcher_uses_cacert(self) -> None:
        transport = self._transport()
        completed = unittest.mock.Mock()
        completed.returncode = 0
        completed.stdout = '{"ok":true}\n200'
        with tempfile.TemporaryDirectory() as temp:
            ca = Path(temp) / "ca.pem"
            ca.write_text("-----BEGIN CERTIFICATE-----\nM\n-----END CERTIFICATE-----\n")
            with patch.dict(
                "os.environ",
                {"SHAREWISE_BENCH_LAUNCHER": "k3d", "SHAREWISE_BENCH_CA": str(ca)},
                clear=False,
            ):
                with patch("client.subprocess.run", return_value=completed) as run:
                    transport.request("GET", "/api/system/v1/health")
        argv = run.call_args.args[0]
        self.assertIn("--cacert", argv)
        self.assertIn(str(ca), argv)
        self.assertNotIn("--insecure", argv)

    def test_k3d_launcher_requires_infra_revision(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            report = Path(temp) / "result.json"
            env = {
                key: value
                for key, value in os.environ.items()
                if key != "SHAREWISE_INFRA_REVISION"
            }
            env.update(
                {
                    "SHAREWISE_PUBLIC_HOST": "localhost",
                    "SHAREWISE_BENCH_REPORT": str(report),
                    "SHAREWISE_BENCH_LAUNCHER": "k3d",
                }
            )
            with patch.dict("os.environ", env, clear=True):
                with self.assertRaises(RuntimeError) as raised:
                    client.main()
        self.assertIn("SHAREWISE_INFRA_REVISION", str(raised.exception))

    def test_ca_file_is_used_even_without_k3d_launcher_env(self) -> None:
        transport = self._transport()
        completed = unittest.mock.Mock()
        completed.returncode = 0
        completed.stdout = '{"ok":true}\n200'
        with patch.dict("os.environ", {"SHAREWISE_BENCH_LAUNCHER": ""}, clear=False):
            with patch("client.subprocess.run", return_value=completed) as run:
                transport.request("GET", "/api/system/v1/health")
        self.assertIn("--cacert", run.call_args.args[0])
        self.assertNotIn("--insecure", run.call_args.args[0])


if __name__ == "__main__":
    unittest.main()
