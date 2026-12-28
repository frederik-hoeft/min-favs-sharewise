"""Packaging contracts for production images, CI, and local port ownership."""

from pathlib import Path
import json
import unittest


ROOT = Path(__file__).resolve().parents[2]
PRODUCTION = (
    ROOT / "src/backend/sharewise/hosts/modulith/src/main/resources/application-production.properties"
)


class ProductionPackagingTests(unittest.TestCase):
    def test_backend_production_properties_require_both_secret_files(self):
        properties = PRODUCTION.read_text()
        self.assertIn("spring.config.import=configtree:/run/secrets/", properties)
        self.assertIn("spring.datasource.password=${sharewise.database.app-password}", properties)
        self.assertIn("spring.flyway.password=${sharewise.database.migrator-password}", properties)
        self.assertNotIn("_dev", properties)
        self.assertIn(
            "ENV SPRING_PROFILES_ACTIVE=production",
            (ROOT / "src/backend/sharewise/Dockerfile").read_text(),
        )

    def test_frontend_and_ci_use_the_same_debian_nginx(self):
        image = "nginx:1.31.11-trixie"
        frontend = (ROOT / "src/frontend/Dockerfile").read_text()
        e2e = (ROOT / "src/frontend/Dockerfile.e2e").read_text()
        ci = (ROOT / ".gitlab-ci.yml").read_text()
        contract = ci.split("test-deployment-contract:", 1)[1].split("\nconstruct-version:", 1)[0]
        self.assertIn(f"FROM {image} AS static", frontend)
        self.assertIn("curl -fsS -o /dev/null http://127.0.0.1:8081/health", frontend)
        self.assertIn("FROM test-source AS e2e-runner", e2e)
        self.assertIn(f"image: {image}", contract)
        self.assertIn("apt-get install", contract)
        self.assertNotIn("apk add", contract)

    def test_local_k3d_ports_do_not_overlap_explicit_development_forwards(self):
        devcontainer = json.loads((ROOT / ".devcontainer/devcontainer.json").read_text())
        forwarded = set(devcontainer["forwardPorts"])
        self.assertEqual(forwarded, {3000, 8080})
        self.assertIs(
            devcontainer["customizations"]["vscode"]["settings"]["remote.autoForwardPorts"],
            False,
        )
        self.assertTrue(forwarded.isdisjoint({18180, 28443, 18181, 28445, 18182, 28447, 18183}))


if __name__ == "__main__":
    unittest.main()
