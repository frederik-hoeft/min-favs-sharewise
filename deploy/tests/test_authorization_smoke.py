"""Disposable frontend E2E packaging/selection contract (not deployed test evidence)."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]


def logical_dockerfile_lines(dockerfile):
    logical = []
    buf = []
    continuing = False
    for raw in dockerfile.splitlines():
        stripped = raw.strip()
        if stripped.startswith('#') or not stripped:
            continue
        if stripped.endswith('\\'):
            buf.append(stripped[:-1].rstrip())
            continuing = True
            continue
        buf.append(stripped)
        logical.append(' '.join(buf))
        buf = []
        continuing = False
    if continuing and buf:
        logical.append(' '.join(buf))
    return logical


def uncommented_from_stages(dockerfile):
    stages = []
    from_line = None
    body = []
    for instruction in logical_dockerfile_lines(dockerfile):
        if instruction.upper().startswith('FROM '):
            if from_line is not None:
                stages.append((from_line, body))
            from_line = instruction
            body = []
        elif from_line is not None:
            body.append(instruction)
    if from_line is not None:
        stages.append((from_line, body))
    return stages


def stage_named(stages, name):
    suffix = f' AS {name}'
    matches = [(frm, body) for frm, body in stages if frm.endswith(suffix)]
    if len(matches) != 1:
        raise AssertionError(f'expected one stage named {name!r}, found {len(matches)}')
    return matches[0]


class AuthorizationSmokeContractTests(unittest.TestCase):
    def test_commented_from_is_not_a_stage(self):
        stages = uncommented_from_stages(
            'FROM runtime AS authorization-smoke\n'
            '# FROM runtime AS production\n'
        )
        self.assertEqual([frm for frm, _ in stages], ['FROM runtime AS authorization-smoke'])

    def test_continued_line_does_not_create_a_from_stage(self):
        stages = uncommented_from_stages(
            'FROM runtime AS authorization-smoke\n'
            'RUN true \\\n'
            'FROM runtime AS production\n'
        )
        self.assertEqual([frm for frm, _ in stages], ['FROM runtime AS authorization-smoke'])
        self.assertEqual(stages[0][1], ['RUN true FROM runtime AS production'])

    def test_comment_between_continuation_does_not_create_a_from_stage(self):
        stages = uncommented_from_stages(
            'FROM runtime AS authorization-smoke\n'
            'RUN echo smoke \\\n'
            '# leftover after commenting a continued line\n'
            'FROM runtime AS production\n'
        )
        self.assertEqual([frm for frm, _ in stages], ['FROM runtime AS authorization-smoke'])

    def test_fixture_artifact_is_separate_and_default_backend_stays_production(self):
        dockerfile = (ROOT / 'src/backend/sharewise/Dockerfile').read_text()
        stages = uncommented_from_stages(dockerfile)
        self.assertEqual(stages[-1][0], 'FROM runtime AS production')
        self.assertEqual(stages[-1][1], [])

        runtime_from, runtime = stage_named(stages, 'runtime')
        self.assertTrue(runtime_from.startswith('FROM debian:'))
        self.assertEqual(
            [line for line in runtime if line.startswith('COPY ')],
            ['COPY --from=builder --chown=10001:10001 /build/app.jar /app/app.jar'],
        )
        self.assertEqual(
            [line for line in runtime if line.startswith('ENTRYPOINT ')],
            ['ENTRYPOINT ["java", "-Djdk.httpclient.disableRetryConnect=true", "-Djdk.httpclient.enableAllMethodRetry=false", "-jar", "/app/app.jar"]'],
        )
        self.assertTrue(not any('authorization-smoke' in line or '/app/bc' in line for line in runtime))

        fixture_from, fixture = stage_named(stages, 'authorization-smoke-fixture')
        self.assertEqual(fixture_from, 'FROM builder AS authorization-smoke-fixture')
        self.assertEqual(
            fixture,
            [
                'RUN mkdir -p /build/smoke-classes /build/bc '
                '&& cp -a hosts/modulith/target/test-classes/sharewise /build/smoke-classes/ '
                '&& cp -a test-support/target/classes/de /build/smoke-classes/ '
                '&& jar --create --file /build/authorization-smoke.jar -C /build/smoke-classes . '
                '&& for artifact in bcpkix-jdk18on bcprov-jdk18on bcutil-jdk18on; do '
                'mvn -B -ntp org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy '
                '-Dartifact=org.bouncycastle:${artifact}:1.80 '
                '-DoutputDirectory=/build/bc; '
                'done '
                "&& test \"$(find /build/bc -name '*.jar' | wc -l)\" -ge 3 "
                '&& jar tf /build/app.jar > /tmp/production-entries '
                "&& ! grep -q '^BOOT-INF/classes/sharewise/deploymentfixture/' /tmp/production-entries",
            ],
        )

        smoke_from, smoke = stage_named(stages, 'authorization-smoke')
        self.assertEqual(smoke_from, 'FROM runtime AS authorization-smoke')
        self.assertEqual(
            smoke,
            [
                'COPY --from=authorization-smoke-fixture --chown=10001:10001 /build/authorization-smoke.jar /app/authorization-smoke.jar',
                'COPY --from=authorization-smoke-fixture --chown=10001:10001 /build/bc/ /app/bc/',
                'ENTRYPOINT ["java", "-Djdk.httpclient.disableRetryConnect=true", "-Djdk.httpclient.enableAllMethodRetry=false", "-Dloader.path=/app/authorization-smoke.jar,/app/bc", "-Dloader.main=sharewise.deploymentfixture.AuthorizationSmokeApplication", "-cp", "/app/app.jar", "org.springframework.boot.loader.launch.PropertiesLauncher"]',
            ],
        )

        self.assertNotIn('authorization-smoke', (ROOT / 'deploy/compose.yaml').read_text())
        self.assertIn('sharewise-local-smoke', (ROOT / 'src/backend/sharewise/hosts/modulith/src/test/java/sharewise/deploymentfixture/AuthorizationSmokeApplication.java').read_text())

    def test_runner_uses_actual_test_sources_but_production_build_excludes_them(self):
        frontend = ROOT / 'src/frontend'
        self.assertIn('tests', (frontend / '.dockerignore').read_text().splitlines())
        self.assertNotIn('tests', (frontend / 'Dockerfile.e2e.dockerignore').read_text().splitlines())
        runner = (frontend / 'Dockerfile.e2e').read_text()
        for required in ('npm ci', 'COPY . .', 'USER node', 'test:e2e', 'numPassedTests < 1'):
            self.assertIn(required, runner)
        self.assertIn('tests/deployed/**/*.e2e.ts', (frontend / 'tests/vitest.e2e.config.mts').read_text())
        self.assertIn('tests/**/*.test.{ts,tsx}', (frontend / 'tests/vitest.config.mts').read_text())

    def test_runner_has_only_edge_and_public_ca_input(self):
        override = (ROOT / 'deploy/compose.authorization-smoke.yaml').read_text()
        runner = override.split('  frontend-e2e:', 1)[1]
        self.assertIn('ports: !reset []', override)
        self.assertIn('target: authorization-smoke', override)
        self.assertIn('networks: [edge]', runner)
        for forbidden in ('volumes:', 'secrets:', 'docker.sock', 'networks: [data]', 'privileged: true', 'ports:'):
            self.assertNotIn(forbidden, runner)
        self.assertIn('read_only: true', runner)
        transport = (ROOT / 'src/frontend/tests/deployed/https-transport.ts').read_text()
        self.assertIn('rejectUnauthorized: true', transport)
        self.assertIn('checkServerIdentity(url.hostname, certificate)', transport)
        self.assertNotIn('NODE_TLS_REJECT_UNAUTHORIZED', transport)

    def test_vitest_token_location_is_ephemeral_and_writable(self):
        dockerfile = (ROOT / 'src/frontend/Dockerfile.e2e').read_text()
        runner = dockerfile.split('FROM test-source AS e2e-runner', 1)[1]
        self.assertIn('ENV XDG_DATA_HOME=/tmp/sharewise-e2e-data', runner)
        override = (ROOT / 'deploy/compose.authorization-smoke.yaml').read_text()
        self.assertIn('target: e2e-runner', override)
        config = (ROOT / 'src/frontend/tests/vitest.e2e.config.mts').read_text()
        self.assertIn('cache: false', config)
        self.assertIn('fsModuleCache: false', config)
        self.assertIn('/tmp:rw,nosuid,nodev,size=32m,mode=1777', override)
        self.assertIn('read_only: true', override)

    def test_browser_fixture_is_opt_in_and_uses_actual_frontend(self):
        frontend = ROOT / 'src/frontend'
        browser = (ROOT / 'deploy/compose.authorization-browser.yaml').read_text()
        self.assertIn('target: authorization-browser', browser)
        self.assertIn('127.0.0.1:${SHAREWISE_HTTPS_PORT:', browser)
        self.assertNotIn('authorization-browser', (ROOT / 'deploy/compose.yaml').read_text())
        self.assertNotIn('authorization-browser', (frontend / 'Dockerfile').read_text())
        dockerfile = (frontend / 'Dockerfile.e2e').read_text()
        self.assertIn("cp tests/deployed/browser/page.tsx 'app/(app)/app/authorization-smoke/page.tsx'", dockerfile)
        self.assertIn('SHAREWISE_AUTHORIZATION_DEBUG=1 npm run build:static', dockerfile)
        self.assertNotIn('SHAREWISE_AUTHORIZATION_DEBUG', (frontend / 'Dockerfile').read_text())
        self.assertIn('useAuthenticatedApis()', (frontend / 'tests/deployed/browser/page.tsx').read_text())
        self.assertFalse((frontend / 'app/(app)/app/authorization-smoke').exists())
