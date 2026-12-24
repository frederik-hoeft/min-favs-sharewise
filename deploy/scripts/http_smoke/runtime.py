"""Host and container execution for the HTTPS API smoke."""

from __future__ import annotations

import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time

from .constants import CLI_TIMEOUT, COLLECTION_RESERVE, INPUT_TRANSFER_INCOMPLETE, RESULT_END

_service_containers: dict[str, str] = {}
class CliTimeout(RuntimeError):
    """A Docker CLI invocation exceeded its bound; whatever it started may still be running."""


def bounded_run(argv: list[str], timeout: float, input_body: str | None = None):
    try:
        return subprocess.run(argv, input=input_body,
                              stdin=None if input_body is not None else subprocess.DEVNULL,
                              text=True, capture_output=True, check=False, timeout=max(timeout, 0.1))
    except subprocess.TimeoutExpired:
        # The message names no argument: argv and the body may carry secrets.
        raise CliTimeout("Docker CLI did not answer in time") from None


def service_container(cli: str, service: str) -> str:
    if service not in _service_containers:
        try:
            found = bounded_run([cli, "compose", "ps", "-q", service], CLI_TIMEOUT)
        except CliTimeout:
            raise RuntimeError(f"No running Compose container for {service} (Docker CLI timed out)") from None
        container = found.stdout.strip()
        if found.returncode != 0 or not re.fullmatch(r"\S+", container):
            raise RuntimeError(f"No running Compose container for {service}")
        _service_containers[service] = container
    return _service_containers[service]


# Runs a command inside the service container and leaves its exit status and stdout in private
# files. "$1.out" always exists before "$1.status", which is published atomically and only once
# the command has finished. A staged body ("$1.in") must have the expected byte count ("$2");
# -1 means no body. An incomplete body never reaches the command and yields status 97.
RUN_TO_FILES = (
    'p="$1"; n="$2"; shift 2; umask 077; '
    'if [ "$n" -ge 0 ]; then '
    'c=$(wc -c 2>/dev/null < "$p.in") || c=-1; '
    'if [ "$((c))" -eq "$n" ]; then "$@" < "$p.in" > "$p.out" 2>/dev/null; s=$?; '
    'else : > "$p.out"; s=%d; fi; rm -f "$p.in"; '
    'else "$@" < /dev/null > "$p.out" 2>/dev/null; s=$?; fi; '
    'echo "$s" > "$p.status.tmp" && mv "$p.status.tmp" "$p.status"' % INPUT_TRANSFER_INCOMPLETE
)
READ_RESULT = 'test -f "$1.status" || exit 3; cat "$1.status" "$1.out" && printf %%s "%s"' % RESULT_END


def container_run(cli: str, container: str, *args: str, input_body: str | None = None,
                  timeout: float = CLI_TIMEOUT):
    return bounded_run([cli, "exec", *(["-i"] if input_body is not None else []), container, *args],
                       min(timeout, CLI_TIMEOUT), input_body)


def compose_exec(*args: str, input_body: str | None = None, service: str = "backend",
                 timeout: float = 45.0) -> str:
    if os.environ.get("SHAREWISE_SMOKE_TRANSPORT") == "host":
        return host_exec(*args, input_body=input_body, service=service, timeout=timeout)
    # With Docker Desktop in a dev container, `compose exec -T` and `exec` intermittently returned
    # an empty stdout, reliably so for slower commands such as a registration. The command's
    # result therefore never travels on its own exec stream: it runs exactly once and leaves its
    # exit status and stdout in private files in the container, which a separate, idempotent
    # read collects (retried until complete) before a last exec removes them. A body is staged
    # into such a file first. Secrets stay out of argv. Every CLI call is bounded and the whole
    # operation ends by its deadline; a launch whose CLI timed out is never repeated, because
    # the command may already be running in the container.
    cli = os.environ.get("CONTAINER_CLI", "docker")
    container = service_container(cli, service)
    prefix = f"/tmp/sharewise-exec-{secrets.token_hex(12)}"
    deadline = time.monotonic() + timeout
    try:
        output = run_and_collect(cli, container, service, prefix, deadline, args, input_body)
    except BaseException:
        try:
            remove_exec_files(cli, container, prefix)  # best effort; the original failure wins
        except BaseException:
            pass
        raise
    if not remove_exec_files(cli, container, prefix):
        raise RuntimeError(f"Compose smoke could not remove its temporary files in {service}")
    # A CLI that timed out may leave a container-side process running that writes these files
    # after removal; the smoke has failed in that case, and the disposable stack is discarded.
    return output


def remaining(deadline: float) -> float:
    return deadline - time.monotonic()


def run_and_collect(cli: str, container: str, service: str, prefix: str, deadline: float,
                    args: tuple[str, ...], input_body: str | None) -> str:
    expected = -1
    if input_body is not None:
        try:
            stage = container_run(cli, container, "sh", "-c", 'umask 077; cat > "$1"', "sh", prefix + ".in",
                                  input_body=input_body, timeout=remaining(deadline))
        except CliTimeout:
            raise RuntimeError(f"Compose smoke could not stage input in {service} (Docker CLI timed out)") from None
        if stage.returncode != 0:
            raise RuntimeError(f"Compose smoke could not stage input in {service}")
        expected = len(input_body.encode())
    # Launched exactly once. Neither its output nor its exit code is relied upon, and a timed-out
    # launch is not retried: the result files decide whether the command ran. A few seconds of the
    # deadline stay reserved for collecting the result of a launch whose CLI stalled afterwards.
    try:
        container_run(cli, container, "sh", "-c", RUN_TO_FILES, "sh", prefix, str(expected), *args,
                      timeout=remaining(deadline) - COLLECTION_RESERVE)
    except CliTimeout:
        pass
    while True:
        try:
            read = container_run(cli, container, "sh", "-c", READ_RESULT, "sh", prefix, timeout=remaining(deadline))
            if read.returncode == 0 and read.stdout.endswith(RESULT_END):
                break
        except CliTimeout:
            pass
        if remaining(deadline) <= 0:
            raise RuntimeError(f"Compose smoke could not collect a command result in {service}")
        time.sleep(min(0.5, max(remaining(deadline), 0)))
    status, _, output = read.stdout[:-len(RESULT_END)].partition("\n")
    if status == str(INPUT_TRANSFER_INCOMPLETE) and input_body is not None:
        raise RuntimeError(f"Compose smoke input transfer to {service} was incomplete")
    if status != "0":
        # Do not propagate curl/HTTP debug output: it may contain secrets.
        raise RuntimeError(f"Compose smoke command failed in {service}")
    return output


def remove_exec_files(cli: str, container: str, prefix: str) -> bool:
    """Removes the private files, which may hold credentials; True only if removal is confirmed."""
    names = [prefix + suffix for suffix in (".in", ".out", ".status", ".status.tmp")]
    try:
        removed = container_run(cli, container, "sh", "-c", 'rm -f "$@"; for f; do [ ! -e "$f" ] || exit 1; done',
                                "sh", *names)
    except CliTimeout:
        return False
    return removed.returncode == 0


def smoke_mktemp(prefix: str) -> str:
    directory = os.environ.get("SHAREWISE_SMOKE_TMPDIR")
    template = f"{directory}/{prefix}.XXXXXXXX" if directory else f"/tmp/{prefix}.XXXXXXXX"
    return compose_exec("mktemp", template).strip()


def open_workspace() -> str:
    if os.environ.get("SHAREWISE_SMOKE_TRANSPORT") == "host":
        path = tempfile.mkdtemp(prefix="sharewise-smoke-")
        os.chmod(path, 0o700)
        os.environ["SHAREWISE_SMOKE_TMPDIR"] = path
        return path
    path = compose_exec("sh", "-c", "umask 077; mktemp -d /tmp/sharewise-smoke.XXXXXXXX").strip()
    os.environ["SHAREWISE_SMOKE_TMPDIR"] = path
    return path


def close_workspace(path: str) -> None:
    os.environ.pop("SHAREWISE_SMOKE_TMPDIR", None)
    pending = sys.exc_info()[1] is not None
    if os.environ.get("SHAREWISE_SMOKE_TRANSPORT") == "host":
        shutil.rmtree(path, ignore_errors=True)
        return
    try:
        compose_exec("rm", "-rf", path)
    except Exception:
        if not pending:
            raise RuntimeError("Compose smoke could not remove its workspace") from None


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
        raise RuntimeError("Compose smoke could not remove a cookie jar")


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


