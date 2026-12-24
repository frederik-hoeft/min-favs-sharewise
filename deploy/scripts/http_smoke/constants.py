"""Shared names and limits for the HTTPS API smoke."""

from __future__ import annotations

import re

REFRESH_COOKIE = "__Host-sharewise-refresh"
DISPOSABLE_PROJECT = re.compile(r"sharewise-local-smoke[a-z0-9_-]*|sharewise-rehearsal")
SMOKE_DISPLAY_NAME = "Smoke participant"
CLI_TIMEOUT = 30.0
INPUT_TRANSFER_INCOMPLETE = 97
RESULT_END = "#sharewise-exec-end"
COLLECTION_RESERVE = 5.0
