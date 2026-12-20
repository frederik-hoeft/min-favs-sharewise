"""Read the probe server marker through Kubernetes Service DNS."""

from __future__ import annotations

import sys
import time
import urllib.error
import urllib.request

SERVER = "http://probe-server.sharewise-probes.svc.cluster.local/marker"


def read_marker() -> str:
    with urllib.request.urlopen(SERVER, timeout=2) as response:
        return response.read().decode("utf-8").strip()


def main() -> None:
    while True:
        try:
            marker = read_marker()
            sys.stdout.write(marker + "\n")
            sys.stdout.flush()
        except (urllib.error.URLError, TimeoutError, OSError):
            pass
        time.sleep(2)


if __name__ == "__main__":
    main()
