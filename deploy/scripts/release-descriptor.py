#!/usr/bin/env python3
"""Resolve, validate and query ShareWise release descriptors for the host tooling.

A release is named by its version: MAJOR.MINOR.<pipeline IID> for a protected main
pipeline, or MAJOR.MINOR.<pipeline IID>-<slug> for a protected dev-<slug> preview
tag. The descriptor is the release-images job artifact image-release/release.json.

Data from GitLab is trusted only after validation. The access token is read from
a file and sent only as a request header to the GitLab origin; it never appears
in arguments, messages or redirects to other hosts.

Commands:
  resolve --version V [--preview] --token-file F --output O
  validate --version V [--preview] --file F
  get --file F <version|commit|backend|frontend>
  check-compose --file F --env-file E      (Compose JSON on standard input)
"""

import argparse
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request

GITLAB_URL = os.environ.get("SHAREWISE_GITLAB_URL", "https://gitlab.gwdg.de").rstrip("/")
REGISTRY_HOST = os.environ.get("SHAREWISE_REGISTRY_HOST", "docker.gitlab.gwdg.de")
PROJECT_PATH = "min-favs/sharewise"
RELEASE_JOB = "release-images"
ARTIFACT_PATH = "image-release/release.json"
ROLES = ("backend", "frontend")

NUMBER = r"(?:0|[1-9][0-9]*)"
SLUG = r"[a-z0-9]+(?:-[a-z0-9]+)*"
VERSION = re.compile(rf"^{NUMBER}\.{NUMBER}\.([1-9][0-9]*)(?:-({SLUG}))?$")


class ReleaseError(Exception):
    """An expected failure with an operator-facing message."""


def parse_version(version: str, preview: bool) -> tuple[str, str | None]:
    """Return the pipeline IID and the preview slug, enforcing the release kind."""
    match = VERSION.match(version)
    if not match:
        raise ReleaseError(f"invalid release version: {version!r}")
    iid, slug = match.group(1), match.group(2)
    if slug is not None:
        if len(slug) > 63 or (slug.isdigit() and slug.startswith("0")):
            raise ReleaseError(f"invalid preview slug in version {version!r}")
        if not preview:
            raise ReleaseError(f"{version} is a preview release; pass --preview to deploy it")
    elif preview:
        raise ReleaseError(f"{version} is a main release, not a preview release; omit --preview")
    return iid, slug


def validate_descriptor(data: object, version: str, preview: bool) -> dict:
    iid, _ = parse_version(version, preview)
    if not isinstance(data, dict) or set(data) != {"version", "commit", "pipeline_id", "pipeline_iid", "images"}:
        raise ReleaseError("release descriptor has unexpected fields")
    if data["version"] != version:
        raise ReleaseError(f"release descriptor names version {data['version']!r}, not {version}")
    if data["pipeline_iid"] != iid:
        raise ReleaseError("release descriptor pipeline IID does not match the version")
    if not isinstance(data["pipeline_id"], str) or not re.fullmatch(r"[1-9][0-9]*", data["pipeline_id"]):
        raise ReleaseError("release descriptor has an invalid pipeline ID")
    if not isinstance(data["commit"], str) or not re.fullmatch(r"[0-9a-f]{40}", data["commit"]):
        raise ReleaseError("release descriptor has an invalid commit")
    images = data["images"]
    if not isinstance(images, dict) or set(images) != set(ROLES):
        raise ReleaseError("release descriptor must name exactly the backend and frontend images")
    for role in ROLES:
        image = images[role]
        if not isinstance(image, dict) or set(image) != {"ref"} or not isinstance(image["ref"], str):
            raise ReleaseError(f"release descriptor has a malformed {role} image")
        prefix = f"{REGISTRY_HOST}/{PROJECT_PATH}/{role}@sha256:"
        ref = image["ref"]
        if not (ref.startswith(prefix) and re.fullmatch(r"[0-9a-f]{64}", ref[len(prefix):])):
            raise ReleaseError(f"release descriptor {role} image is not a digest reference in {REGISTRY_HOST}/{PROJECT_PATH}")
    return data


class SameOriginRedirects(urllib.request.HTTPRedirectHandler):
    """Drop the token when GitLab redirects a download to another origin."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        new = super().redirect_request(req, fp, code, msg, headers, newurl)
        if new is not None and urllib.parse.urlsplit(newurl)[:2] != urllib.parse.urlsplit(req.full_url)[:2]:
            new.remove_header("Private-token")
        return new


class GitLab:
    def __init__(self, token: str):
        self._token = token
        self._opener = urllib.request.build_opener(SameOriginRedirects)
        self._api = f"{GITLAB_URL}/api/v4/projects/{urllib.parse.quote(PROJECT_PATH, safe='')}"

    def get(self, path: str, query: dict | None = None, missing: str = "not found") -> tuple[bytes, dict]:
        url = self._api + path + ("?" + urllib.parse.urlencode(query, doseq=True) if query else "")
        request = urllib.request.Request(url, headers={"PRIVATE-TOKEN": self._token})
        try:
            with self._opener.open(request, timeout=30) as response:
                return response.read(), dict(response.headers)
        except urllib.error.HTTPError as error:
            if error.code == 401:
                raise ReleaseError("GitLab rejected the token: it is invalid, expired or revoked") from None
            if error.code == 403:
                raise ReleaseError("the token lacks the read_api scope or project access") from None
            if error.code == 404:
                raise ReleaseError(missing) from None
            raise ReleaseError(f"unexpected GitLab response: HTTP {error.code}") from None
        except (urllib.error.URLError, TimeoutError, OSError):
            raise ReleaseError(f"no connection to {GITLAB_URL}") from None

    def get_json(self, path: str, query: dict | None = None, missing: str = "not found"):
        body, headers = self.get(path, query, missing)
        try:
            return json.loads(body), headers
        except ValueError:
            raise ReleaseError("GitLab returned malformed JSON") from None

    def paged(self, path: str, query: dict, missing: str):
        page = "1"
        while page:
            items, headers = self.get_json(path, {**query, "per_page": "100", "page": page}, missing)
            if not isinstance(items, list):
                raise ReleaseError("GitLab returned an unexpected listing")
            yield from items
            page = {key.lower(): value for key, value in headers.items()}.get("x-next-page", "")


def resolve(version: str, preview: bool, token: str) -> dict:
    iid, slug = parse_version(version, preview)
    ref = f"dev-{slug}" if slug else "main"
    gitlab = GitLab(token)
    pipeline = next((item for item in gitlab.paged(
        "/pipelines", {"ref": ref, "status": "success"}, "the project is not visible to the token")
        if isinstance(item, dict) and str(item.get("iid")) == iid), None)
    if pipeline is None:
        raise ReleaseError(f"no successful pipeline {iid} on {ref}; check the version")
    jobs = [job for job in gitlab.paged(
        f"/pipelines/{pipeline['id']}/jobs", {"scope[]": "success"}, "the release pipeline has no jobs")
        if isinstance(job, dict) and job.get("name") == RELEASE_JOB]
    if not jobs:
        raise ReleaseError(f"pipeline {iid} on {ref} has no successful {RELEASE_JOB} job")
    job = max(jobs, key=lambda item: int(item["id"]))
    body, _ = gitlab.get(f"/jobs/{job['id']}/artifacts/{ARTIFACT_PATH}",
                         missing=f"the {ARTIFACT_PATH} artifact of pipeline {iid} is missing or expired")
    try:
        data = json.loads(body)
    except ValueError:
        raise ReleaseError("the release descriptor is not valid JSON") from None
    descriptor = validate_descriptor(data, version, preview)
    if descriptor["pipeline_id"] != str(pipeline["id"]) or descriptor["commit"] != pipeline.get("sha"):
        raise ReleaseError("the release descriptor does not match its pipeline")
    return descriptor


def load(path: str) -> object:
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        raise ReleaseError(f"cannot read release descriptor {path}") from None


def read_env(path: str) -> dict:
    values = {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            values[key] = value
    return values


def check_compose(descriptor: dict, env: dict, compose: object) -> None:
    """The release's resolved Compose model must run exactly the described images."""
    if not isinstance(compose, dict) or not isinstance(compose.get("services"), dict):
        raise ReleaseError("the release's Compose configuration is unreadable")
    if compose.get("name") != env.get("COMPOSE_PROJECT_NAME"):
        raise ReleaseError("the release's Compose project name differs from the host configuration")
    services = compose["services"]
    for role in ROLES:
        if services.get(role, {}).get("image") != descriptor["images"][role]["ref"]:
            raise ReleaseError(f"the release's Compose file does not run the described {role} image")
    publishing = sorted(name for name, service in services.items() if service.get("ports"))
    if publishing != ["frontend"]:
        raise ReleaseError(f"only Nginx may publish ports; publishing services: {', '.join(publishing) or 'none'}")
    published = sorted((port.get("host_ip"), str(port.get("published")), port.get("target"))
                       for port in services["frontend"]["ports"])
    expected = sorted([(env.get("SHAREWISE_HTTP_BIND"), env.get("SHAREWISE_HTTP_PORT"), 80),
                       (env.get("SHAREWISE_HTTPS_BIND"), env.get("SHAREWISE_HTTPS_PORT"), 443)])
    if published != expected:
        raise ReleaseError("Nginx does not publish exactly the configured address and ports; "
                           "the release lacks production-capable Compose support")


def write_atomically(path: str, content: str) -> None:
    target = Path(path)
    descriptor, temporary = tempfile.mkstemp(dir=target.parent, prefix=f".{target.name}.")
    with os.fdopen(descriptor, "w", encoding="utf-8") as output:
        output.write(content)
    os.chmod(temporary, 0o644)
    os.replace(temporary, target)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    resolve_parser = commands.add_parser("resolve")
    resolve_parser.add_argument("--version", required=True)
    resolve_parser.add_argument("--preview", action="store_true")
    resolve_parser.add_argument("--token-file", required=True)
    resolve_parser.add_argument("--output", required=True)
    validate_parser = commands.add_parser("validate")
    validate_parser.add_argument("--version", required=True)
    validate_parser.add_argument("--preview", action="store_true")
    validate_parser.add_argument("--file", required=True)
    get_parser = commands.add_parser("get")
    get_parser.add_argument("--file", required=True)
    get_parser.add_argument("field", choices=("version", "commit", "backend", "frontend"))
    compose_parser = commands.add_parser("check-compose")
    compose_parser.add_argument("--file", required=True)
    compose_parser.add_argument("--env-file", required=True)
    args = parser.parse_args()
    try:
        if args.command == "resolve":
            try:
                token = Path(args.token_file).read_text(encoding="utf-8").strip()
            except OSError:
                raise ReleaseError(f"cannot read the token file {args.token_file}") from None
            descriptor = resolve(args.version, args.preview, token)
            write_atomically(args.output, json.dumps(descriptor, indent=2, sort_keys=True) + "\n")
        elif args.command == "validate":
            validate_descriptor(load(args.file), args.version, args.preview)
        elif args.command == "get":
            data = load(args.file)
            version = data.get("version", "") if isinstance(data, dict) else ""
            descriptor = validate_descriptor(data, version, "-" in version)
            print(descriptor["images"][args.field]["ref"] if args.field in ROLES else descriptor[args.field])
        else:
            data = load(args.file)
            version = data.get("version", "") if isinstance(data, dict) else ""
            descriptor = validate_descriptor(data, version, "-" in version)
            try:
                compose = json.load(sys.stdin)
            except ValueError:
                raise ReleaseError("the release's Compose configuration is not valid JSON") from None
            check_compose(descriptor, read_env(args.env_file), compose)
    except ReleaseError as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
