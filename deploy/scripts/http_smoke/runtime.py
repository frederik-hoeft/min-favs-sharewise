"""Host execution for the HTTPS API smoke on disposable k3d."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from .constants import CLI_TIMEOUT


class CliTimeout(RuntimeError):
    """A CLI invocation exceeded its bound; whatever it started may still be running."""


def bounded_run(argv: list[str], timeout: float, input_body: str | None = None):
    try:
        return subprocess.run(argv, input=input_body,
                              stdin=None if input_body is not None else subprocess.DEVNULL,
                              text=True, capture_output=True, check=False, timeout=max(timeout, 0.1))
    except subprocess.TimeoutExpired:
        # The message names no argument: argv and the body may carry secrets.
        raise CliTimeout("command did not answer in time") from None


def compose_exec(*args: str, input_body: str | None = None, service: str = "backend",
                 timeout: float = 45.0) -> str:
    """Run a smoke helper on the k3d host transport (name kept for existing callers)."""
    return host_exec(*args, input_body=input_body, service=service, timeout=timeout)


def smoke_mktemp(prefix: str) -> str:
    directory = os.environ.get("SHAREWISE_SMOKE_TMPDIR")
    template = f"{directory}/{prefix}.XXXXXXXX" if directory else f"/tmp/{prefix}.XXXXXXXX"
    return compose_exec("mktemp", template).strip()


def open_workspace() -> str:
    path = tempfile.mkdtemp(prefix="sharewise-smoke-")
    os.chmod(path, 0o700)
    os.environ["SHAREWISE_SMOKE_TMPDIR"] = path
    return path


def close_workspace(path: str) -> None:
    os.environ.pop("SHAREWISE_SMOKE_TMPDIR", None)
    shutil.rmtree(path, ignore_errors=True)


def remove_cookie_jars(*cookie_files: str | None) -> None:
    """Removes every credential-bearing cookie jar; a pending failure wins over a removal failure."""
    pending = sys.exc_info()[1] is not None
    failed = False
    for cookie_file in cookie_files:
        if cookie_file is None:
            continue
        try:
            compose_exec("rm", "-f", cookie_file)
        except Exception:
            failed = True
    if failed and not pending:
        raise RuntimeError("Smoke could not remove a cookie jar")


def host_exec(*args: str, input_body: str | None = None, service: str = "backend",
              timeout: float = 45.0) -> str:
    if service == "postgres":
        kubeconfig = os.environ.get("KUBECONFIG")
        namespace = os.environ.get("SHAREWISE_K3D_SMOKE_NAMESPACE")
        kubectl = os.environ.get("KUBECTL_BIN") or "kubectl"
        if not kubeconfig or not namespace:
            raise RuntimeError("k3d API smoke is missing kubeconfig or disposable namespace")
        command = [
            kubectl, "--kubeconfig", kubeconfig, "exec", "-i", "statefulset/postgres",
            "-n", namespace, "--", *args,
        ]
        try:
            completed = bounded_run(command, timeout, input_body)
        except CliTimeout:
            raise RuntimeError("k3d smoke SQL helper did not finish in time") from None
        if completed.returncode != 0:
            raise RuntimeError("k3d smoke command failed in postgres")
        return completed.stdout
    if args[:1] == ("mktemp",):
        directory = os.environ.get("SHAREWISE_SMOKE_TMPDIR")
        handle, path = tempfile.mkstemp(prefix="sharewise-smoke-", dir=directory or None)
        os.close(handle)
        return path + "\n"
    if args[:1] == ("cp",) and len(args) == 3:
        Path(args[2]).write_bytes(Path(args[1]).read_bytes())
        return ""
    if args[:1] == ("cat",) and len(args) == 2:
        return Path(args[1]).read_text(encoding="utf-8")
    if args[:2] == ("rm", "-f") and len(args) == 3:
        Path(args[2]).unlink(missing_ok=True)
        return ""
    if args[:1] == ("curl",):
        try:
            completed = bounded_run(list(args), timeout, input_body)
        except CliTimeout:
            raise RuntimeError("k3d smoke curl did not finish in time") from None
        if completed.returncode != 0:
            raise RuntimeError("k3d smoke command failed in backend")
        return completed.stdout
    raise RuntimeError("Unsupported k3d smoke host command")
