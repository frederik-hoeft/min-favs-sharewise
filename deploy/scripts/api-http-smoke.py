#!/usr/bin/env python3
"""Disposable IAM, Group and Finance smoke through the real HTTPS Compose edge.

Requires Python stdlib, OpenSSL and Docker/Compose; never prints credentials,
cookie values, access JWTs, attestations or invitation tokens. Called by test-compose.sh after the stack
is ready, and run by hand in the rehearsal (deploy/host/README.md).
"""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))

from http_smoke.cli import main

if __name__ == "__main__":
    main()
