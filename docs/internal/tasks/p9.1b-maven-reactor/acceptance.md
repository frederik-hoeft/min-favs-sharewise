# P9.1b - Implementation acceptance (H2)

**Status:** H2 accepted by the maintainer on 2026-12-17; documentation reconciliation authorized. This record supplements the [specification](specification.md) and [implementation plan](plan.md). H3 independent review and final acceptance remain outstanding; merge is not authorized.

## Reproduce the reviewed tree

The supplied source ZIP identifies upstream revision 5e422f5ee5ee049c5f0c8064d22633cd1126fc9e. Its reconstructed tree is a25472c37ab066a2c4b4677ae730bbd930204ee6; the approved planning patch results in 93ab62b4dc815cbeb91c7faa39ba137bc68aae66. Apply either the A-F checkpoint patches in order or the aggregate implementation patch to the **approved planning tree**, not both. The separately published manifest records the SHA-256 and exact predecessor/resulting Git tree for each patch. Verify them before continuing.

```bash
git apply --check /path/to/implementation.patch
git apply --index /path/to/implementation.patch
git write-tree
git diff --cached --check
```

Compare the resulting tree to the manifest. Reconcile upstream changes independently. The reconstructed local commits are not upstream commit identities.

## H2 acceptance evidence

The maintainer reviewed the aggregate implementation changes and reported green CI, passing local Unit, Integration, E2E and smoke tests, and passing manual smoke/acceptance testing on a local deployment. On this basis the maintainer explicitly accepted H2 and authorized Phase G. These are maintainer-reported results, not tests executed in the agent workspace. Individual CI job logs, the exact upstream tested commit, test coverage of restart with pending publications and upgrade-path details were not supplied; retain those evidence gaps for H3. The absent pre-reactor performance comparison is not one of them. [P9.1a](../p9.1a-modulith-reference/specification.md) specifies a rerunnable workload for the post-reactor modulith instead. No separate acceptance of earlier tasks is implied.

## Local verification

The toolchain is Temurin 25.0.5.1+2, Maven 3.10.0, Node 24.23.0 and npm 11.21.3. The final clean reactor build used the original isolated Maven cache with strict offline resolution, no installed ShareWise artifacts and the original dependency versions. The executor requires an explicit Mockito agent argument because JVM self-attachment is unavailable; this is a local invocation adjustment, not a POM change.

| Boundary | Evidence |
| --- | --- |
| Unit | 939 passed, zero failed/skipped; baseline 925 passed. One IAM codec test is replaced by stronger shared-public-trust coverage; no other baseline case identity missing or duplicated. All 16 Integration and 61 E2E source files compile and retain their original bytes. |
| Restricted composition | IAM-only, Groups with IAM client, Finance with both clients start with explicitly selected public trust and test-only substitutes where needed. All other authority classes physically absent; exact HTTP/repository inventories and local vs substitute port selection checked. |
| Combined host | Real host imports and component scanning start with DB-free test infrastructure and server/database auto-configuration disabled; 39 mappings, 20 repositories, two security chains, both listeners and both local authority ports. |
| Artifacts | Six ordinary production JARs exactly once in Boot executable, no test-support or deployment fixture; all 89 external runtime JARs byte-identical to baseline. Clean source-only packaging succeeded using the Docker builder lifecycle; separate smoke fixture JAR assembled from the exact test-class path. Docker itself was not run. |
| State and contracts | 50 generated metadata sources, 15 migrations and six public event source files byte-identical to baseline. Listener IDs and business transaction boundaries unchanged. No production JPA entities added. |
| Build gates | 44 CI Python checks, 47 image-version cases, selective handoff orchestration, encoding, executable modes and diff checks pass. Empty Unit and missing Unit/Integration/E2E selectors fail; selected Finance execution succeeds with a guarded report check. Parent-only codegen profile validates offline; real generation not run. |
| Frontend | Unchanged source and dependency descriptors; offline restoration (448 packages), lint (four original warnings), both typechecks, normal build and static export pass. Vitest: 736/742, the same six pre-existing axe failures (five Finance lifecycle controls and one Group directory link). |
| Deployment static checks | 150 tests: 140 passed, eight skipped, two errors reproduced against the unchanged baseline (test_concatenated_pkcs8_blocks_are_rejected, test_tampered_public_key_is_rejected_without_replacement: unable to overwrite read-only temporary PEM files under the executor user). Live Compose, Docker image execution and frontend-client E2E not run. |

No real database behavior, codegen freshness, image build or deployment success is inferred from these local checks.

## Test selection and CI verification

From src/backend/sharewise, run the three suites separately against a disposable PostgreSQL 18 server where required. Keep CI parallelism and capture reports before the next clean build removes them. Configure SHAREWISE_TEST_DB_URL, SHAREWISE_TEST_DB_ADMIN_USER and SHAREWISE_TEST_DB_ADMIN_PASSWORD as described in the [backend test guide](../../../development/tests.md). The administrative endpoint must permit disposable database creation and removal.

```bash
./mvnw -B -ntp -Punit-tests -DtestParallelism=16 clean verify
./mvnw -B -ntp -Pintegration-tests -DtestParallelism=16 clean verify
./mvnw -B -ntp -Pe2e-tests -DtestParallelism=16 clean verify
```

Unit runs across all production modules; the fixture-only artifact is intentionally exempt from the empty-suite requirement. Integration and E2E are owned by the modulith. A missing specified class or an empty required suite fails by default, verified locally without contacting a database. For a selected module closure or a single shared test:

```bash
./mvnw -B -ntp -pl finance -am -Punit-tests clean verify
./mvnw -B -ntp -pl shared -Punit-tests -Dtest=ServiceScopeTests clean test
```

For a particular consuming-module test, dependency modules in the same reactor do not contain the selected class. Explicitly relax the empty/missing selector checks **only for this command** and guard the expected fresh report in the owning module. Do not apply these overrides to complete suites or CI.

```bash
./mvnw -B -ntp -pl finance -am -Punit-tests \
    -Dtest=FinanceCompositionTests -Dsurefire.failIfNoSpecifiedTests=false \
    -DrequireUnitTests=false clean verify &&
    test -s finance/target/surefire-reports/TEST-de.hsh.favs.sharewise.finance.composition.FinanceCompositionTests.xml
```

This guard succeeded for the existing class and failed for a missing class. Database class selections can use the normal root profile with -Dit.test=ClassName; only the host binds Failsafe. Do not relax Failsafe's missing-test checks.

## Regenerate and verify actual jOOQ metadata

Use a **fresh disposable database and clean disposable checkout**, not the active development database or local worktree. CI's verify-backend-jooq-codegen job remains mandatory. Apply the same bootstrap scripts and Flyway migrations as the existing application; generation belongs to the non-recursive parent POM only, so neither the authority JARs nor their local snapshots need to exist before regeneration.

From src/backend/sharewise, set the administrative PostgreSQL environment and JOOQ_CODEGEN_PASSWORD for the established migration role. For the disposable database, run:

```bash
PGPASSWORD="$POSTGRES_PASSWORD" psql -X -v ON_ERROR_STOP=1 \
    -h "$POSTGRES_HOST" -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
    -f test-support/src/main/resources/db/bootstrap/01-create-roles.sql \
    -f test-support/src/main/resources/db/bootstrap/02-grant-database-access.sql

../../../scripts/ci/verify-jooq-metadata.sh prepare
./mvnw -B -ntp -N -Pjooq-codegen \
    -Djooq.codegen.jdbc.url="jdbc:postgresql://$POSTGRES_HOST:5432/$POSTGRES_DB" \
    -Djooq.codegen.jdbc.user=sharewise_migrator \
    org.flywaydb:flyway-maven-plugin:migrate generate-sources
../../../scripts/ci/verify-jooq-metadata.sh check
```

The check must return zero and leave the backend tree unchanged. The generator writes identity, groups and finance to their respective iam, groups and finance module source trees, preserving their private generated packages. The freshness gate removes tracked generated files before invocation and detects missing, changed, added and relocated output, including in additional module source roots. The prepare step refuses a dirty backend checkout. Do not hand-edit generated files to make the check pass.

P91B-T07 requires unchanged migration checksums, public event FQCNs and listener IDs, plus same-version publication recovery on a fresh PostgreSQL 18 database. It does not require booting this binary against pending `messaging.event_publication` rows written by the pre-reactor JAR. Verify outstanding publications written by this revision are delivered after restart, with no duplicate financial effects. Runtime equivalence does not depend on a P9.1a latency comparison. The pre-reactor workload was not supplied, and P9.1a does not recreate it.

## Refresh the Maven-only offline handoff

The original bundle supports the actual offline build, but its original dependency-descriptor manifest is **not** valid for the reactor. On the integrated revision, generate and verify a Maven-only handoff using the updated script. Keep the verified original toolchain archives if possible. From the repository root:

```bash
scripts/create-offline-handoff.sh pack --deps maven \
    --jdk /path/to/OpenJDK25U-jdk_x64_linux_hotspot_25.0.5.1_2.tar.gz \
    --maven /path/to/apache-maven-3.10.0-bin.zip \
    --output /path/to/sharewise-offline-deps-maven-linux-x64.tar.gz
```

The pack command requires a network-enabled preparation environment. Check the dependency and toolchain sidecars, unpack the archive and run the bundled verifier with the integrated checkout and original toolchain archives. Confirm the full clean Unit lifecycle and package assembly from a fresh isolated offline cache without installed reactor artifacts. The descriptor manifest must cover the exact nine POMs and wrapper descriptor below. The npm-only dependency descriptors remain unchanged; the refreshed npm bundle uses a new Node archive. Code generation has separate dependencies and is deliberately excluded from the ordinary handoff.

Originally supplied toolchain archive SHA-256:

```text
760f91b22c3efc9bd1b64ff950598231be82928cc807e30691a0e7a2995a62c0  OpenJDK25U-jdk_x64_linux_hotspot_25.0.5.1_2.tar.gz
1f6d9909266510f039f59aa0e13dcd2c66da85f043e56276e41f2918f8bddaff  apache-maven-3.10.0-bin.zip
2fc22187ff0f84142061112bb34fa8e1f5161172f0735b8aa98ba45917fa2369  node-v24.23.0-linux-x64.tar.xz
```

Final Maven descriptors (relative to repository root):

```text
270df0db5818a99359541a9044a6da58f905aa3f1714efd62587bcee8c2cc4d7  src/backend/sharewise/finance/pom.xml
0f6663364a6e43ace00df4c34a28c236692eccb5ee28fcc866717db7b08131eb  src/backend/sharewise/groups-client/pom.xml
753cb33f14fba98fc8de06736e5ba40dff4a23ab800bc5c223b3cd9a0c61b026  src/backend/sharewise/groups/pom.xml
b32b7aafaa1667f2589adc0826fb4c3100cf672edd6b2f52a7bd45bf91f1b39d  src/backend/sharewise/hosts/modulith/pom.xml
886125428d74db873ec9360d729227f3d015224b00b8ae48138d4f4c50211da2  src/backend/sharewise/iam-client/pom.xml
221bf228a9f158177834186983d78ec63810b617f84f3132e674a6df5fb27434  src/backend/sharewise/iam/pom.xml
0d7d7bedd2055ff0d0ec80d6acee3d1bafe3e6dc3739f42542d07912e81336c2  src/backend/sharewise/pom.xml
93c367da0899fbe0466128b426ba30ad4e2976e23ae4e7784372003c2548db3f  src/backend/sharewise/shared/pom.xml
daf87d8535d312e14a221532990eddb22ba9321dd9f09f417e50e8a62c5167c8  src/backend/sharewise/test-support/pom.xml
e475c49e0cb54793fef372f979672f56bfe7d272b981ad6f5ebd5e50e08ee1dd  src/backend/sharewise/.mvn/wrapper/maven-wrapper.properties
```

## Refreshed offline handoff (H2)

The supplied Maven-only and npm-only bundles were unpacked into fresh isolated caches on 2026-12-17. Both archive sidecar hashes, all ten Maven descriptors (nine POMs and wrapper properties), both npm descriptors and the required vendor archive hashes match their manifests and the integrated A-F tree. The JDK and Maven archives are unchanged; the supplied Node archive is now 24.24.0.

```text
29555042410fc6e6c691276e177f007040593b178ce625c56c267e7b33743843  sharewise-offline-deps-maven-linux-x64.tar.gz
24228692181e0bae72b5b0fd9b6196b9cdbd73fdeb5c7f05a4f281c3a8b19ebc  sharewise-offline-deps-node-linux-x64.tar.gz
e18f625c59096773a08eabc889e41a9b44a265478ca3ad36441b66f8216dde17  node-v24.24.0-linux-x64.tar.xz
```

The refreshed Maven cache supports the clean strict-offline Unit reactor at 16 JUnit workers with the executor's explicit Mockito agent argument: 939 tests passed, zero failures, errors or skips; the executable was repackaged. The bundled Maven verifier then passed the same 939 tests and repackaging from a clean source copy with the executor's explicit Mockito agent supplied through `MAVEN_ARGS`; the bundled npm verifier passed offline restoration, lint and build from its clean source copy. The refreshed npm cache restored 448 packages with `npm ci --offline`; `npm run test -- --run` on Node 24.24.0/npm 11.21.3 still produced the same six accessibility failures (736/742). The maintainer reports the frontend checks pass in CI/local testing. Their cause remains unestablished; no frontend code or dependency changes were made to suppress them.

## Production assembly and manual acceptance

Run the disposable smoke from the repository root on a Docker/Compose-capable host:

```bash
cd deploy
./scripts/test-compose.sh
```

Use the [deployment readme](../../../../deploy/README.md) for browser/retained-stack options and the [production Compose guide](../../../development/production-compose.md) for configuration. Validate startup and health, IAM login and refresh, Group creation and membership projection, the Finance membership challenge and authorized retry, read and mutation workflows, settlement and archive with denial paths, and recovery across a restart. Confirm the ordinary image contains neither test-support nor the deployment fixture and that the separate smoke image uses the actual production app JAR. Keep the existing public routing and paired-image release behavior. Record actual observed results for the tested integrated revision.

The original six accessibility failures reproduced against both the baseline and A-F in the agent environment and remain present with the refreshed npm handoff; the two deployment tooling errors likewise reproduced against the baseline. The maintainer’s green CI, local tests and deployment acceptance were accepted at H2. Do not infer the frontend failure mechanism or independent environment-specific remediation. Actual PostgreSQL, code generation and deployment were not run in the agent workspace. H3 must independently review the integrated revision and retain any outstanding evidence and justified limitations other than a pre-reactor performance comparison.
