"""A local fake of the GitLab API endpoints that release resolution uses.

Pipelines are paginated two per page, so callers must follow X-Next-Page. Every
request is recorded with its path and token header.
"""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib
import json
import threading
import urllib.parse

PROJECT = "/api/v4/projects/min-favs%2Fsharewise"
TOKEN = "glpat-TESTtokenAAAA0123456789"
REGISTRY = "registry.test"


def digest(seed: str) -> str:
    return hashlib.sha256(seed.encode()).hexdigest()


def commit_for(version: str) -> str:
    return hashlib.sha1(version.encode()).hexdigest()


IMAGE_TARGETS = {"backend": "production", "frontend": "static"}


def descriptor(version: str, pipeline_id: int) -> dict:
    iid = version.split(".")[2].split("-")[0]
    return {
        "version": version,
        "commit": commit_for(version),
        "pipeline_id": str(pipeline_id),
        "pipeline_iid": iid,
        "images": {
            role: {
                "ref": f"{REGISTRY}/min-favs/sharewise/{role}@sha256:{digest(version + role)}",
                "target": IMAGE_TARGETS[role],
            }
            for role in ("backend", "frontend")
        },
    }


class FakeGitLab:
    def __init__(self):
        self.pipelines = {}      # ref -> list of pipeline objects
        self.jobs = {}           # pipeline id -> list of job objects
        self.artifacts = {}      # job id -> bytes, or ("redirect", url)
        self.status = {}         # path prefix -> forced HTTP status
        self.requests = []
        self._next_id = 1000
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                fake.requests.append({"path": self.path, "token": self.headers.get("PRIVATE-TOKEN")})
                fake.handle(self)

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()

    def add_release(self, version: str, ref: str = "main", body: object = None, extra_jobs: int = 0) -> dict:
        """Publish a successful pipeline whose release-images job holds a descriptor."""
        self._next_id += 1
        pipeline_id = self._next_id
        iid = int(version.split(".")[2].split("-")[0])
        data = descriptor(version, pipeline_id)
        self.pipelines.setdefault(ref, []).insert(0, {"id": pipeline_id, "iid": iid, "sha": data["commit"]})
        jobs = []
        for index in range(extra_jobs + 1):
            job_id = pipeline_id * 10 + index
            jobs.append({"id": job_id, "name": "release-images"})
            self.artifacts[job_id] = b"{}" if index < extra_jobs else json.dumps(
                data if body is None else body).encode()
        jobs.append({"id": pipeline_id * 10 + 9, "name": "publish-backend"})
        self.jobs[pipeline_id] = jobs
        return data

    def handle(self, handler):
        split = urllib.parse.urlsplit(handler.path)
        query = urllib.parse.parse_qs(split.query)
        path = split.path
        for prefix, status in self.status.items():
            if path.startswith(prefix):
                return self.reply(handler, status, b"{}")
        if handler.headers.get("PRIVATE-TOKEN") != TOKEN:
            return self.reply(handler, 401, b'{"message":"401 Unauthorized"}')
        if not path.startswith(PROJECT):
            return self.reply(handler, 404, b"{}")
        rest = path[len(PROJECT):]
        if rest == "/pipelines":
            items = [item for item in self.pipelines.get(query["ref"][0], [])]
            page = int(query.get("page", ["1"])[0])
            chunk = items[(page - 1) * 2:page * 2]
            more = len(items) > page * 2
            return self.reply(handler, 200, json.dumps(chunk).encode(),
                              {"X-Next-Page": str(page + 1) if more else ""})
        parts = rest.strip("/").split("/")
        if len(parts) == 3 and parts[0] == "pipelines" and parts[2] == "jobs":
            jobs = self.jobs.get(int(parts[1]))
            if jobs is None:
                return self.reply(handler, 404, b"{}")
            return self.reply(handler, 200, json.dumps(jobs).encode(), {"X-Next-Page": ""})
        if len(parts) >= 3 and parts[0] == "jobs" and parts[2] == "artifacts":
            artifact = self.artifacts.get(int(parts[1]))
            if artifact is None:
                return self.reply(handler, 404, b"{}")
            if isinstance(artifact, tuple):
                handler.send_response(302)
                handler.send_header("Location", artifact[1])
                handler.end_headers()
                return None
            return self.reply(handler, 200, artifact)
        return self.reply(handler, 404, b"{}")

    @staticmethod
    def reply(handler, status, body, headers=None):
        handler.send_response(status)
        handler.send_header("Content-Type", "application/json")
        handler.send_header("Content-Length", str(len(body)))
        for key, value in (headers or {}).items():
            handler.send_header(key, value)
        handler.end_headers()
        handler.wfile.write(body)
