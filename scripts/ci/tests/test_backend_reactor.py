"""Reactor build contracts and disposable code-generation freshness checks."""

from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[3]
BACKEND = ROOT / "src/backend/sharewise"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def pom(path):
    return ET.parse(path).getroot()


class BackendReactorTests(unittest.TestCase):
    def test_artifacts_have_only_intended_internal_dependency_edges(self):
        expected = {
            "shared": set(),
            "test-support": {"shared"},
            "iam-client": {"shared"},
            "iam": {"shared", "iam-client"},
            "groups-client": {"shared", "iam-client"},
            "groups": {"shared", "iam-client", "groups-client"},
            "finance": {"shared", "iam-client", "groups-client"},
            "hosts/modulith": {"shared", "iam-client", "iam", "groups-client", "groups", "finance"},
            "hosts/finance-routing-gateway": set(),
            "hosts/finance-messaging-gateway": {"shared"},
        }
        parent = pom(BACKEND / "pom.xml")
        launched = {}
        self.assertEqual(set(expected), {node.text for node in parent.findall("m:modules/m:module", NS)})
        for module, dependencies in expected.items():
            with self.subTest(module=module):
                descriptor = pom(BACKEND / module / "pom.xml")
                self.assertEqual("sharewise-parent", descriptor.findtext("m:parent/m:artifactId", namespaces=NS))
                actual = set()
                for dep in descriptor.findall("m:dependencies/m:dependency", NS):
                    if dep.findtext("m:groupId", namespaces=NS) != "de.hsh.favs":
                        continue
                    artifact = dep.findtext("m:artifactId", namespaces=NS)
                    if artifact == "sharewise-test-support":
                        self.assertEqual("test", dep.findtext("m:scope", namespaces=NS))
                    elif dep.findtext("m:type", namespaces=NS) == "pom":
                        # Reactor order for a test that launches the packaged host; nothing joins the classpath.
                        launched[module] = artifact
                        self.assertEqual("test", dep.findtext("m:scope", namespaces=NS))
                        self.assertEqual("*", dep.findtext("m:exclusions/m:exclusion/m:artifactId", namespaces=NS))
                    else:
                        self.assertEqual("compile", dep.findtext("m:scope", default="compile", namespaces=NS))
                        actual.add(artifact.removeprefix("sharewise-"))
                self.assertEqual(dependencies, actual)
                plugins = {p.findtext("m:artifactId", namespaces=NS)
                           for p in descriptor.findall("m:build/m:plugins/m:plugin", NS)}
                self.assertEqual(module.startswith("hosts/"), "spring-boot-maven-plugin" in plugins)
                self.assertEqual(module == "hosts/modulith", "maven-failsafe-plugin" in plugins)
        self.assertEqual({"hosts/modulith": "sharewise-finance-messaging-gateway",
                          "hosts/finance-messaging-gateway": "sharewise-finance-routing-gateway"}, launched)

    def test_full_test_suites_fail_closed_except_the_fixture_only_module(self):
        parent = pom(BACKEND / "pom.xml")
        self.assertEqual("true", parent.findtext("m:properties/m:requireUnitTests", namespaces=NS))
        managed = {p.findtext("m:artifactId", namespaces=NS): p for p in
                   parent.findall("m:build/m:pluginManagement/m:plugins/m:plugin", NS)}
        self.assertEqual("${requireUnitTests}", managed["maven-surefire-plugin"].findtext(
            "m:configuration/m:failIfNoTests", namespaces=NS))
        self.assertEqual("true", managed["maven-failsafe-plugin"].findtext(
            "m:configuration/m:failIfNoTests", namespaces=NS))
        for module in (node.text for node in parent.findall("m:modules/m:module", NS)):
            override = pom(BACKEND / module / "pom.xml").findtext("m:properties/m:requireUnitTests", namespaces=NS)
            self.assertEqual("false" if module == "test-support" else None, override)

    def test_generator_is_parent_only_with_owned_output_paths(self):
        parent = pom(BACKEND / "pom.xml")
        profile = next(p for p in parent.findall("m:profiles/m:profile", NS)
                       if p.findtext("m:id", namespaces=NS) == "jooq-codegen")
        plugins = {p.findtext("m:artifactId", namespaces=NS): p
                   for p in profile.findall("m:build/m:plugins/m:plugin", NS)}
        self.assertEqual({"flyway-maven-plugin", "jooq-codegen-maven"}, set(plugins))
        for plugin in plugins.values():
            self.assertEqual("false", plugin.findtext("m:inherited", namespaces=NS))
        migration = plugins["flyway-maven-plugin"].findtext("m:configuration/m:locations/m:location", namespaces=NS)
        self.assertEqual("filesystem:${project.basedir}/hosts/modulith/src/main/resources/db/migration", migration)
        self.assertTrue((BACKEND / migration.split("${project.basedir}/", 1)[1]).is_dir())
        generator = plugins["jooq-codegen-maven"]
        self.assertEqual("FAIL", generator.findtext("m:configuration/m:onMetadataProblem", namespaces=NS))
        executions = {e.findtext("m:id", namespaces=NS): e
                      for e in generator.findall("m:executions/m:execution", NS)}
        self.assertEqual({"identity", "groups", "finance"}, set(executions))
        for schema, owner in {"identity": "iam", "groups": "groups", "finance": "finance"}.items():
            execution = executions[schema]
            self.assertEqual(schema, execution.findtext("m:configuration/m:generator/m:database/m:inputSchema", namespaces=NS))
            target = execution.find("m:configuration/m:generator/m:target", NS)
            directory = target.findtext("m:directory", namespaces=NS)
            package = target.findtext("m:packageName", namespaces=NS)
            self.assertEqual(f"${{project.basedir}}/{owner}/src/main/java", directory)
            self.assertTrue((BACKEND / owner / "src/main/java" / package.replace(".", "/")).is_dir())


class CodegenFreshnessTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.backend = self.root / "src/backend/sharewise"
        self.script = self.root / "scripts/ci/verify-jooq-metadata.sh"
        self.script.parent.mkdir(parents=True)
        shutil.copy2(ROOT / "scripts/ci/verify-jooq-metadata.sh", self.script)
        self.files = [
            self.backend / module / "src/main/java/example/persistence/generated/Table.java"
            for module in ("iam", "groups", "finance", "hosts/modulith", "future-module")
        ]
        for file in self.files:
            file.parent.mkdir(parents=True)
            file.write_text("original\n", encoding="utf-8")
        self.keep = self.backend / "finance/src/main/java/example/persistence/Adapter.java"
        self.keep.write_text("adapter\n", encoding="utf-8")
        self.git("init", "-q")
        self.git("add", ".")
        self.git("-c", "user.name=Test", "-c", "user.email=test@example.test", "commit", "-qm", "fixture")

    def git(self, *args):
        return subprocess.run(["git", "-C", str(self.root), *args], check=True, capture_output=True)

    def run_script(self, action):
        return subprocess.run(["bash", str(self.script), action], capture_output=True, text=True)

    def test_missing_modified_extra_and_relocated_metadata_are_detected(self):
        self.assertEqual(0, self.run_script("prepare").returncode)
        self.assertTrue(all(not path.exists() for path in self.files))
        self.assertTrue(self.keep.exists())
        self.assertNotEqual(0, self.run_script("check").returncode)
        for file in self.files:
            file.write_text("original\n", encoding="utf-8")
        self.assertEqual(0, self.run_script("check").returncode)
        self.files[0].write_text("modified\n", encoding="utf-8")
        self.assertNotEqual(0, self.run_script("check").returncode)
        self.files[0].write_text("original\n", encoding="utf-8")
        extra = self.files[1].with_name("Extra.java")
        extra.write_text("new table\n", encoding="utf-8")
        self.assertNotEqual(0, self.run_script("check").returncode)
        extra.unlink()
        self.files[2].rename(self.files[2].with_name("Relocated.java"))
        self.assertNotEqual(0, self.run_script("check").returncode)

    def test_prepare_does_not_remove_dirty_checkout_files(self):
        self.files[0].write_text("local edits\n", encoding="utf-8")
        self.assertNotEqual(0, self.run_script("prepare").returncode)
        self.assertEqual("local edits\n", self.files[0].read_text(encoding="utf-8"))
        self.assertTrue(all(path.exists() for path in self.files))


if __name__ == "__main__":
    unittest.main()
