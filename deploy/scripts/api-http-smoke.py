#!/usr/bin/env python3
"""Disposable IAM, Group and Finance smoke through the k3d HTTPS origin.

Requires Python stdlib and OpenSSL; never prints credentials, cookie values,
access JWTs, attestations or invitation tokens. Called by test-k3d.sh after the
disposable namespace is ready.
"""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))

from http_smoke.cli import main

if __name__ == "__main__":
    main()
