"""Public ingress rules and the smoke check that keep private API routes private (P93C-T15)."""

from __future__ import annotations

import base64
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[2]
K3D = ROOT / "deploy" / "k3d"
sys.path[:0] = [str(K3D), str(ROOT / "deploy" / "scripts")]

import infra  # noqa: E402
import private_ingress  # noqa: E402
from http_smoke.credentials import der_integer  # noqa: E402
from launch import LaunchError  # noqa: E402

GROUP = "018f8706-7b6e-7acc-9061-c3e78a1be410"
ROUTE = re.compile(r"^\s*- match: (?P<match>.+)$(?P<rest>(?:\n(?!\s*- match: |\s*tls:|---).*)*)", re.MULTILINE)
EXCLUSION = re.compile(r" && !PathRegexp\(`(?P<path>[^`]+)`\)$")


def backend_matches(manifest: str) -> list[str]:
    """Rules of every route in the manifest that forwards to anything but the static frontend."""
    return [route["match"] for route in ROUTE.finditer(manifest)
            if re.findall(r"- name: (\S+)\n\s+port:", route["rest"]) != ["frontend"]]


def exclusion(match: str) -> str:
    found = EXCLUSION.search(match)
    if found is None:
        raise AssertionError(f"Backend route does not exclude private paths: {match}")
    return found["path"]


class IngressRuleTests(unittest.TestCase):
    def origin_exclusions(self) -> set[str]:
        excluded = set()
        for name in ("ingress.yaml", "fixture-ingress.yaml"):
            matches = backend_matches((K3D / "origin" / name).read_text(encoding="utf-8"))
            self.assertEqual(len(matches), 1, name)
            excluded.add(exclusion(matches[0]))
        return excluded

    def test_every_disposable_backend_route_excludes_private_paths(self) -> None:
        self.assertEqual(len(self.origin_exclusions()), 1)

    def test_exclusion_covers_private_spellings_and_spares_public_routes(self) -> None:
        pattern = re.compile(next(iter(self.origin_exclusions())))
        for template in (*private_ingress.CANONICAL_PATHS, *private_ingress.AMBIGUOUS_PATHS):
            # Traefik decodes unreserved characters before it matches; it keeps %2F, %25 and %3B encoded.
            path = template.replace("{group}", GROUP).replace("%69", "i")
            self.assertRegex(path, pattern)
        self.assertRegex(f"/api/finance/v1/groups/{GROUP}\\internal/events", pattern)
        for path in (f"/api/finance/v1/groups/{GROUP}/balances", f"/api/finance/v1/groups/{GROUP}/expenses/{GROUP}",
                     "/api/groups/v1/groups", "/api/iam/v1/auth/login", "/api/x/internals", "/api/x/internal-notes"):
            self.assertNotRegex(path, pattern)

    def test_infrastructure_overlays_use_the_same_exclusion(self) -> None:
        try:
            cluster = infra.cluster_dir(ROOT)
        except LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        for overlay in ("local", "staging", "production"):
            rendered = subprocess.run(["kubectl", "kustomize", str(cluster / "overlays" / overlay)],
                                      check=True, capture_output=True, text=True).stdout
            rules = re.findall(r"^\s+match: (.*PathPrefix\(`/api`\).*)$", rendered, re.MULTILINE)
            self.assertEqual({exclusion(rule) for rule in rules}, self.origin_exclusions(), overlay)


class ServiceTokenTests(unittest.TestCase):
    def test_token_is_signed_by_the_certified_leaf(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            scratch = Path(temp)
            key, leaf = scratch / "key.pem", scratch / "leaf.pem"
            subprocess.run(
                ["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:P-256", "-nodes",
                 "-keyout", str(key), "-out", str(leaf), "-subj", "/CN=gateway", "-days", "1"],
                check=True, capture_output=True)
            public = scratch / "public.pem"
            public.write_bytes(subprocess.run(["openssl", "x509", "-in", str(leaf), "-noout", "-pubkey"],
                                              check=True, capture_output=True).stdout)
            # Enough tokens that short r or s values, which DER shortens, occur.
            for _ in range(40):
                token = private_ingress.service_token(leaf.read_text(), key.read_text(), "urn:sharewise:api:finance")
                header, claims, signature = (base64.urlsafe_b64decode(part + "=" * (-len(part) % 4))
                                             for part in token.split("."))
                self.assertEqual(len(signature), 64)
                der = der_integer(signature[:32]) + der_integer(signature[32:])
                (scratch / "signature").write_bytes(b"\x30" + bytes([len(der)]) + der)
                subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(public), "-signature",
                                str(scratch / "signature")], input=token.rpartition(".")[0].encode(),
                               check=True, capture_output=True)
        self.assertEqual(json.loads(header)["typ"], "sw-service+jwt")
        self.assertEqual(json.loads(claims)["aud"], ["urn:sharewise:api:finance"])


class ExerciseTests(unittest.TestCase):
    """The check must notice each way in which the edge could leak, against a simulated origin."""

    def run_origin(self, *, forwards=lambda path: False, edge_status: int = 404, logs: bool = True) -> None:
        log: list[str] = []
        committed: set[str] = set()

        def backend(path: str, bearer: str | None) -> tuple[int, dict[str, object]]:
            if logs:
                log.append(path)
            if bearer != private_ingress.FINANCE_AUDIENCE:
                return 401, {}
            if "%" in path or ";" in path:
                return 400, {}
            route = urlsplit(path).path.rpartition("/")[2]
            outcome = "NO_OP" if route in committed else "COMMITTED"
            committed.add(route)
            return 200, {"outcome": outcome}

        def edge(_method, path, bearer, _fact):
            if "nternal" not in path.lower():
                return backend(path, bearer)[0]
            if forwards(path):
                backend(path, bearer)
            return edge_status

        def direct(path, bearer, fact):
            status, body = backend(path, bearer)
            if status == 200:
                body = {"eventId": fact["eventId"], "groupId": fact["groupId"], **body}
            return status, body

        private_ingress.exercise(edge, direct, lambda: "\n".join(log), lambda audience: audience)

    def test_private_origin_passes(self) -> None:
        self.run_origin()

    def test_forwarded_fact_is_detected_even_when_the_edge_hides_it(self) -> None:
        with self.assertRaisesRegex(private_ingress.ClusterError, "was not committed"):
            self.run_origin(forwards=lambda path: "/internal/events/member-added" in path)

    def test_forwarded_variant_is_detected_in_the_access_log(self) -> None:
        with self.assertRaisesRegex(private_ingress.ClusterError, "forwarded private paths.*%5Cinternal"):
            self.run_origin(forwards=lambda path: "%5Cinternal" in path)

    def test_backend_status_at_the_edge_fails(self) -> None:
        for status in (200, 400, 401, 403, 503):
            with self.subTest(status=status), self.assertRaisesRegex(private_ingress.ClusterError, "instead of 404"):
                self.run_origin(edge_status=status)

    def test_missing_access_log_is_not_evidence(self) -> None:
        with self.assertRaisesRegex(private_ingress.ClusterError, "proves nothing"):
            self.run_origin(logs=False)


if __name__ == "__main__":
    unittest.main()
