"""Packaging checks that remain after application Compose retirement."""

import os
from pathlib import Path
import json
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
PRODUCTION = (
    ROOT / "src/backend/sharewise/hosts/modulith/src/main/resources/application-production.properties"
)
BOOTSTRAP = ROOT / "deploy/postgres/10-create-roles.sh"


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
        self.assertNotIn("AS runtime", frontend)
        self.assertIn("curl -fsS -o /dev/null http://127.0.0.1:8081/health", frontend)
        self.assertNotIn("authorization-browser", e2e)
        self.assertNotIn("production.conf.template", e2e)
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
        self.assertTrue(forwarded.isdisjoint({18180, 28443, 18181, 28445, 18182, 28447}))

    def test_role_bootstrap_script_creates_application_roles(self):
        script = BOOTSTRAP.read_text()
        self.assertIn('--dbname "$POSTGRES_DB"', script)
        self.assertIn("CREATE ROLE sharewise_migrator", script)
        self.assertIn("CREATE ROLE sharewise_app", script)
        self.assertIn("GRANT CONNECT, CREATE", script)
        self.assertNotIn("_dev", script)
        self.assertIn("*[!0123456789abcdef]*", script)

    def test_role_bootstrap_rejects_invalid_secrets_without_calling_psql(self):
        with tempfile.TemporaryDirectory() as dirname:
            root = Path(dirname)
            secret_dir = root / "secrets"
            secret_dir.mkdir()
            script = root / "init.sh"
            script.write_text(BOOTSTRAP.read_text().replace("/run/secrets/", f"{secret_dir}/"))
            binary = root / "bin"
            binary.mkdir()
            called = root / "psql-called"
            psql = binary / "psql"
            psql.write_text("#!/bin/sh\nprintf invoked > \"$PSQL_CALLED\"\ncat >/dev/null\n")
            psql.chmod(0o755)
            env = dict(os.environ, PATH=f"{binary}:{os.environ.get('PATH', '')}",
                       POSTGRES_USER="postgres", POSTGRES_DB="sharewise", PSQL_CALLED=str(called))
            app = secret_dir / "sharewise.database.app-password"
            mig = secret_dir / "sharewise.database.migrator-password"

            def invoke():
                called.unlink(missing_ok=True)
                return subprocess.run(["sh", str(script)], env=env, capture_output=True, text=True)

            app.write_text("a" * 64)
            mig.write_text("b" * 64)
            completed = invoke()
            self.assertEqual(completed.returncode, 0, completed.stderr)
            self.assertEqual(completed.stdout, "")
            self.assertTrue(called.exists())

            for invalid in ("b" * 64 + "\n", "password", "a" * 64):
                mig.write_text(invalid)
                completed = invoke()
                self.assertNotEqual(completed.returncode, 0)
                self.assertFalse(called.exists())
                self.assertNotIn("a" * 64, completed.stderr)
                self.assertNotIn(invalid, completed.stderr)

    def test_application_compose_paths_are_removed(self):
        for relative in (
            "deploy/compose.yaml",
            "deploy/host/README.md",
            "deploy/iam-key-init/Dockerfile",
            "deploy/scripts/deploy.sh",
            "deploy/scripts/test-compose.sh",
            "src/frontend/nginx/production.conf.template",
            "src/frontend/nginx/15-configure-sharewise.envsh",
            "deploy/postgres/Dockerfile",
            "deploy/rehearsal/rehearsal.sh",
        ):
            self.assertFalse((ROOT / relative).exists(), relative)


if __name__ == "__main__":
    unittest.main()
