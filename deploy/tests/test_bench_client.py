"""Daemon-free curl transport tests."""

import importlib.util
import sys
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
    def test_nonzero_curl_exit_is_a_timeout_not_http_success(self):
        transport = client.CurlTransport("localhost", "18444", Path("/tmp"))
        completed = unittest.mock.Mock()
        completed.returncode = 28
        completed.stdout = '{"ok":true}\n200'
        with patch("client.subprocess.run", return_value=completed):
            response = transport.request("GET", "/api/system/v1/health")
        self.assertTrue(response.timed_out)
        self.assertEqual(response.status, 0)


if __name__ == "__main__":
    unittest.main()
