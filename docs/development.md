# Development environment

**Status:** Development setup for the implemented platform foundations, IAM authentication/session lifecycle and account updates, and the authenticated frontend workspace. Architecture documents also describe features that are not yet implemented. For how the technologies fit together, start with the [technical stack overview](stack/overview.md).

## VS Code Dev Containers

A [Dev Container](https://code.visualstudio.com/docs/devcontainers/containers) is a repository-defined Docker development environment to which VS Code attaches. ShareWise's [`.devcontainer/`](../.devcontainer/devcontainer.json) configuration uses Docker Compose to provide a shared Linux environment with Java 25, Maven, Node.js 24, Grok Build, pinned k3d, kubectl, sops, age, flux, helm and cmctl clients, and project-relevant VS Code extensions. The repository is mounted at `/workspace`. Named Docker volumes keep the Maven and npm caches, Zsh history, Grok Build home, GitHub CLI config and PostgreSQL data across container rebuilds. This avoids requiring each developer to install and align language toolchains on the host.

[`deploy/k3d/versions.env`](../deploy/k3d/versions.env) records the Kubernetes client, K3s node, sops, age, Flux, Helm and cmctl versions. The image installs those binaries on `PATH` so this container can drive a local cluster through the host Docker daemon, encrypt environment Secrets and install Helm charts from the infrastructure checkout. The [deployment topology](architecture/deployment.md) explains the profiles; the [deployment guide](../deploy/README.md#local-k3d-cluster) covers `k3d.sh` create/start, status, logs, host ports and how to follow workload output. `k3d.sh up` needs `SHAREWISE_INFRA_CHECKOUT` pointing at a gitignored nested checkout of `git@gitlab.gwdg.de:min-favs/infrastructure.git`. The Dev Container Compose service sets that variable to `/workspace/deploy/.infra/infrastructure`. Isolated local staging, which rehearses a CI-released image pair on a second k3d cluster at `https://sharewise-staging.hoeft.foo`, is documented under [Local staging k3d](../deploy/README.md#local-staging-k3d). Browser access for developer and staging origins, including Grafana with and without Cloudflare, is in [Browser access for local and staging clusters](development/browser-access.md).

To get started:

1. Install **Docker** and **VS Code** with Microsoft's **Dev Containers** extension, and start Docker.
2. Open the repository root in VS Code. From the Command Palette (`Ctrl+Shift+P`), select **Dev Containers: Reopen in Container**. VS Code builds and starts the configured container and runs its initialization steps; the initial setup requires network access to obtain images and dependencies.
3. Use VS Code's terminal inside the container to run the commands below. The backend and frontend ports (`8080` and `3000`) are explicitly forwarded to the host; automatic forwarding of other detected ports is disabled. After changing `.devcontainer/` configuration, run **Dev Containers: Rebuild Container**.

The source checkout remains on the host and survives container rebuilds. Tools or files that exist only in a container's writable layer should not be treated as persistent project state.

### Named volumes

Named volumes in `.devcontainer/docker-compose.yml` survive a rebuild: Docker mounts them onto the new container after the image is built, so a Dockerfile change does not replace an already-initialized volume. An empty volume is seeded once from the image directory at the mount point.

| Volume | Mount | Reset |
| --- | --- | --- |
| `maven-cache` | `/home/vscode/.m2` | `docker volume rm <folder>_devcontainer_maven-cache` |
| `npm-cache` | `/home/vscode/.npm` | `docker volume rm <folder>_devcontainer_npm-cache` |
| `zsh-history` | `/home/vscode/.local/share/zsh-history` | `docker volume rm <folder>_devcontainer_zsh-history` |
| `grok-home` | `/home/vscode/.grok` | `docker volume rm <folder>_devcontainer_grok-home` |
| `gh-config` | `/home/vscode/.config/gh` | `docker volume rm <folder>_devcontainer_gh-config` |
| `postgres-data` | `/var/lib/postgresql` | `docker volume rm <folder>_devcontainer_postgres-data` |

`<folder>` is the name of the checkout folder (`docker volume ls` shows the exact names). Docker refuses `docker volume rm` while any container still references the volume, including a stopped container. Closing or stopping the Dev Container leaves the Compose services in place (`shutdownAction` is `stopCompose`). From the host repository root, remove those containers without deleting volumes, remove only the intended volume, then rebuild:

```bash
docker compose -p <folder>_devcontainer -f .devcontainer/docker-compose.yml down
docker volume rm <folder>_devcontainer_grok-home
```

Then run **Dev Containers: Rebuild Container**. Do not pass `-v` to `docker compose down`; that deletes every named volume, including `postgres-data`.

`grok-home` holds Grok Build credentials, sessions, memory, settings and the installed CLI; the image install seeds an empty volume. Deleting that volume returns to the image-installed CLI and a signed-out home. `gh-config` holds GitHub CLI tokens and settings (`hosts.yml`, `config.yml`); `gh` itself stays in the image. Deleting that volume signs GitHub CLI out. The first rebuild that creates either volume is seeded from the image, so a login that lived only in a previous container's writable layer is not carried over.

Git identity stays in `~/.gitconfig`, which VS Code copies from the host on each create. When GitHub CLI is already authenticated on `gh-config`, container setup configures `git` to use that token for HTTPS access to GitHub.

Git stores executable permissions independently of host/mount permissions. Windows/NTFS-mounted files may appear executable inside a devcontainer even when Git records mode `100644`, which breaks fresh Linux CI checkouts. Keep executable shebang scripts at Git mode `100755` (`git update-index --chmod=+x path/to/script`) and run `python3 scripts/ci/check-script-modes.py` before pushing; the `pre-build` CI gate runs the same check. Source-only shell fragments should not have a shebang.

## Current toolchain

The backend is a **Java 25 / Spring Boot 4.2.0 Maven reactor** under `src/backend/sharewise/`. The Maven wrapper requests Maven **3.10.0** and is configured as a script-only wrapper (it does not bundle Maven). The parent POM manages common dependency and build versions; the libraries declare their own dependencies and the modulith host packages the executable. Spring MVC, JPA/Hibernate, jOOQ, PostgreSQL, Flyway, operation-scoped DI and transaction management, and Spring Modulith 2.2.0 supply the application infrastructure, including durable event publication. See [application modules](#application-modules) for composition and architecture verification.

The frontend under `src/frontend/` uses **Next.js 16.4.6**, React **19.3.1**, TypeScript, npm, and a checked-in `package-lock.json`. **Mantine 9.8** supplies standard UI components and theme management; Sass/SCSS Modules supply component-local styles. The homepage uses the selected [Quiet clarity](design/sharewise-design-foundation.md) visual direction with static illustrative financial previews, not implemented financial workflows. Ordinary Next.js development/build commands produce the standalone-server output; the frontend production image builds a static export. Local development serves that export behind Traefik on k3d. See the [deployment guide](../deploy/README.md) for local k3d startup and the [modulith performance benchmark](development/benchmark.md) for public-ingress load.

## Database

The application uses **PostgreSQL 18**. The [persistence architecture](architecture/persistence.md) defines schema ownership, migration authority and adapter boundaries; this section covers local setup and commands. The dev container starts a `postgres` service next to the `dev` service (host `postgres`, port `5432`, database `sharewise`); it is reachable from the dev container and other compose services, not published on the host. On first start with an empty `postgres-data` volume, the scripts in `src/backend/sharewise/test-support/src/main/resources/db/bootstrap/` create two roles:

| Role | Used by | Permissions |
| --- | --- | --- |
| `sharewise_migrator` | Flyway at application startup | Owns the context schemas; creates and changes tables (DDL) |
| `sharewise_app` | Application runtime connection | Reads and writes data in the context schemas (DML); no DDL, no access to the Flyway history |

Flyway applies the migrations in `hosts/modulith/src/main/resources/db/migration/` (relative to the reactor root) at startup. Each bounded context owns one schema (`identity`, `groups`, `finance`, `files`, `notifications`); the Flyway history lives in schema `flyway`. Hibernate only validates its mappings (`spring.jpa.hibernate.ddl-auto=validate`). Migration files follow `db/migration/<context>/V<yyyyMMddHHmm>__<context>_<description>.sql` (cross-cutting migrations such as the schema baseline use `db/migration/platform/`) and are immutable once committed and pushed; local work-in-progress migrations may be edited after resetting the local database.

Persistence adapters use committed jOOQ schema classes generated against **migrated PostgreSQL**, not handwritten table definitions. The opt-in `jooq-codegen` Maven profile declares one execution per context schema, each writing into its owning module's private `…persistence.generated` package. Generation belongs only to the non-recursive parent POM (`-N`); no child JARs need to be installed. After a Flyway schema change, regenerate from the development container with the database running and migrated:

```bash
cd src/backend/sharewise
./mvnw -N -Pjooq-codegen \
  -Djooq.codegen.jdbc.url=jdbc:postgresql://postgres:5432/sharewise \
  -Djooq.codegen.jdbc.user=sharewise_migrator \
  generate-sources
```

To regenerate a single context, replace `generate-sources` with `org.jooq:jooq-codegen-maven:generate@<execution-id>`, for example `generate@finance`. The executions and their generated package directories, relative to the reactor root, are:

| Execution | Generated package directory |
| --- | --- |
| `identity` | `iam/src/main/java/de/hsh/favs/sharewise/identity/internal/auth/persistence/generated/` |
| `groups` | `groups/src/main/java/de/hsh/favs/sharewise/groups/internal/persistence/generated/` |
| `finance` | `finance/src/main/java/de/hsh/favs/sharewise/finance/internal/persistence/generated/` |

The development container supplies the development-only `JOOQ_CODEGEN_PASSWORD`; outside it, set that environment variable explicitly for the migration role and adjust the JDBC URL for the migrated database. Review the generated diff and commit it alongside the migration. The profile fails on jOOQ metadata problems, so a database that lacks a context schema stops the run with `No schemata were loaded` before any file is written or removed. Flyway normally migrates the development database at application startup. For an already bootstrapped database, the opt-in generation profile also exposes an explicit `org.flywaydb:flyway-maven-plugin:migrate` goal using the same JDBC connection and migration role. Run that goal with `-N -Pjooq-codegen` before `generate-sources` (in the same Maven invocation if desired) to migrate without compiling or starting the application. It uses the same migration files and `flyway` history schema, with out-of-order execution disabled. Run `./mvnw -Punit-tests clean verify` to check compilation and module boundaries, and the applicable PostgreSQL suites to verify schema and adapter behavior. Ordinary Maven builds use the checked-in sources and do not contact PostgreSQL for code generation. The generator profile is opt-in and requires its plugin artifacts, which are not included in the Maven-only offline handoff.

The mandatory GitLab job `verify-backend-jooq-codegen` bootstraps its own PostgreSQL 18 service using the existing role and database grants, applies Flyway migrations, removes tracked generated metadata in its disposable checkout, and invokes the actual Maven generation profile. It fails on any modification, deletion or untracked source in the backend tree, including stale files from an omitted generator execution. The job has a separate Maven cache; normal Unit, Integration and E2E builds do not resolve the generation or migration-tool plugins. See [CI and diagnostics](development/tests.md#ci-and-diagnostics).

`application.properties` contains dev-only defaults for the Dev Container database. The production image uses the `production` profile and required password files via the [deployment guide](../deploy/README.md). Other non-production environments may override the dev values with `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `SPRING_FLYWAY_USER` and `SPRING_FLYWAY_PASSWORD`. To inspect the Dev Container database, use the PostgreSQL extension (server `postgres`) or `docker exec <folder>_devcontainer-postgres-1 psql -U postgres -d sharewise`, where `<folder>` is the name of your checkout folder (`docker ps --filter name=postgres` shows the exact name). Rebuilding the Dev Container keeps this volume, so the database and its Flyway history survive a rebuild. To reset it, use the [named-volume reset](#named-volumes) for `postgres-data`; the roles are recreated on the next start. The deployed k3d PostgreSQL is a separate instance; inspect it from the [local k3d cluster](../deploy/README.md#local-k3d-cluster) notes.

The backend has independent **Unit**, **Integration** and **E2E** test gates. Unit tests run offline; Integration and E2E tests require PostgreSQL 18. The [test architecture](architecture/tests.md) explains their isolation and evidence boundaries; [Backend testing](development/tests.md) documents local configuration, fixture APIs, CI and diagnostics. The separate [disposable k3d smoke](../deploy/README.md#disposable-end-to-end-acceptance) exercises deployment and frontend authorization interoperability locally; no automated deployed GitLab gate is configured.

## IAM authentication and session lifecycle

Production IAM password encoding and access-token signing are enabled only with explicitly provisioned settings. Without `sharewise.iam.auth.enabled=true`, the production authentication services and signing codec are **not** registered; the existing bearer ingress remains fail-closed. The `/api/iam/v1/auth/{register,login}` and `/api/iam/v1/auth/csrf` HTTP routes are enabled by the same flag. Without configured trust and valid signing material, the API rejects bearer and credential-entry requests rather than falling back to test credentials.

The production password encoder uses Spring Security's `Pbkdf2PasswordEncoder` and the JDK's PBKDF2-HMAC-SHA256 provider, with **600,000 iterations, a random 16-byte (128-bit) salt, and a 32-byte (256-bit) subkey**. Its fixed, unversioned stored format is 96 lowercase hex characters (`salt || subkey`); unknown/malformed formats fail verification. Registration accepts **8–256 UTF-16 code units**, consistent with Java `String.length()` and JavaScript `string.length`; login allows shorter previously issued passwords but enforces the same maximum. Passwords are neither trimmed nor normalized, and no bcrypt-style UTF-8 byte limit or truncation applies. Unpaired UTF-16 surrogates are rejected. Hash upgrading and alternate stored profiles are outside this WIP branch.

Registration also requires a valid `displayName`; login does not. The registration form suggests a valid email local part until the user edits the name, and checks password confirmation locally without sending it to the API. Account editing requires a nonempty name. See the [IAM profile visibility and API contracts](stack/security.md#user-profile-visibility) and [frontend guide](development/frontend.md#resolving-user-profiles). For existing deployments, follow the [required-profile migration runbook](../deploy/README.md#upgrading-existing-account-profiles).

The demo does not provision a common-password blocklist or implement an in-process hashing semaphore. PBKDF2 requires CPU time per verification, not Argon2-style working memory; benchmark concurrency before public exposure. Source/edge throttling or rate limiting can be supplied by a reverse proxy/WAF; account lockout remains implemented by IAM. Do not silently lower the configured PBKDF2 work factor to address load.

Local k3d provisions **certificate-backed JWT material** as ordinary PEM files: a Credential Signing CA trust anchor (`ca.pem`), a signing leaf (`leaf.pem`) and an unencrypted PKCS#8 private key (`active.pem`). cert-manager issues those files into Secrets and ConfigMaps. The application reads `sharewise.iam.auth.trust-anchor-file`, `signing-certificate-file` and `signing-key-file` (and the matching `sharewise.groups.attestation.*` paths). Verifiers mount only the public CA. The signer never generates production keys implicitly at application startup. See [the deployment credential runbook](../deploy/README.md#credential-pki-and-jwt-signing-material).

The configured IAM issuer and audience must be the same trusted values used by bearer verification. The signed primary profile has `typ=sw-iam-access+jwt`, a default five-minute access lifetime (configurable below), 30-second JWT clock skew and an 8192-character HTTP compact limit. The JWT profile maximum lifetime follows the configured access lifetime. Both issuance and verification use the same named `iamPrimaryJwtCredentialCodec`; a valid signature alone does not prove the current session is still eligible. No JWT signing key or fake credential fallback is bundled in the application image. The default IAM audience is `sw-api-v1`. Group attestation trust and signing use independent settings under `sharewise.groups.attestation` (enabled, issuer, audience, trusted-primary-issuer, trust-anchor-file and, on the authority, signing-certificate-file and signing-key-file). IAM and Groups share one Credential Signing CA and use distinct purpose-specific leaves. See [distributed authorization](architecture/distributed-authorization.md), the [HTTP header budgets](stack/security.md#http-header-budgets) and the [Group credential runbook](../deploy/README.md#group-attestation-signing-keys). Never log keys, raw credentials or hashes.

Session and lockout settings are bound from `sharewise.iam.auth` and validated at startup. Defaults are `session.access-lifetime=5m`, `session.minimum-access-lifetime=1m`, `session.idle-lifetime=7d`, `session.absolute-lifetime=30d`, `lockout.threshold=5` and `lockout.duration=15m`. The minimum access lifetime may be configured but cannot fall below the two-second JWT timestamp-precision safety floor; `access-lifetime` must meet that minimum and cannot exceed one hour. The idle deadline must be at least the access lifetime and no longer than 90 days; the absolute deadline must be at least the idle lifetime and no longer than 365 days. The lockout threshold must be 1–100 and its duration greater than zero and at most one day. Invalid configuration prevents startup.

**Browser credential entry.** `GET /api/iam/v1/auth/csrf` returns a masked request token with `Cache-Control: no-store` and a host-only `__Host-sharewise-csrf` cookie (`Secure`, `HttpOnly`, `SameSite=Strict`, `Path=/`). Registration and login POSTs require the matching `X-XSRF-TOKEN` request header, CSRF cookie, and an exact same-origin `Origin` header. The Spring Security CSRF and Origin filters reject missing/invalid proof before the IAM operation is dispatched. Accepted registration returns `201` and login `200`, with a short-lived bearer JWT in JSON and a distinct `__Host-sharewise-refresh` cookie, also `Secure`, `HttpOnly`, `SameSite=Strict`, host-only, and `Path=/`. The refresh cookie expires no later than the committed session's idle/absolute deadline; its value is never sent in JSON. Successful authentication clears the CSRF cookie; the browser obtains a new token before any later mutation. Rejected credentials, invalid requests, and duplicate registrations never issue refresh cookies.

Local HTTP test clients may inspect the `Secure` cookies, but actual browser cookie storage and sending must be verified through a real **HTTPS** origin. The public ingress forwards the external origin through its trusted proxy network; Spring's production profile interprets only those proxy-provided forwarded headers. Do not enable forwarded-header trust for arbitrary untrusted client traffic. The same CSRF and Origin boundary protects `/api/iam/v1/auth/refresh` and `/api/iam/v1/auth/logout`. A valid refresh rotates its verifier generation and returns a new access JWT and cookie; logout revokes the session and clears refresh/CSRF cookies. Both operations accept a nullable `expectedSessionId` to bind subsequent mutations to the tab's known session; an unbound refresh is used only when restoring an unknown cookie context. Invalid/missing refresh credentials cannot renew, while a valid cookie belonging to another session returns `409 session_context_changed` without cookie mutation. Refresh/logout require no access bearer and never authenticate other API operations through cookies alone. See [the security architecture](stack/security.md#api-boundaries-and-client-behavior). Before public exposure, configure edge-level request size/rate limits and benchmark PBKDF2 load.

## Provision local Group users

Group Management maintains its local `groups.users` registry automatically: registration publishes `UserRegisteredV1`, and the Group listener provisions the user asynchronously. Accounts that existed before this integration are copied by bootstrap migration `V202611281010`. Group creation and invitation redemption also resolve a missing caller reference through authoritative IAM verification and idempotent provisioning, then retry the transaction once. No manual provisioning or waiting for the registration event is required. Membership-protected operations evaluate current Group membership; listing an account with no memberships returns an empty list. A failed authority check returns `403 group_identity_ineligible` or `503 group_identity_unavailable` rather than a registration-lag response. See [Group persistence](architecture/persistence.md#missing-caller-projection-reconciliation) for the transaction and recovery contract.

To exercise membership administration and invitation acceptance, register two accounts (for example in separate browser profiles), create a group as one, issue an invitation from its group information panel and open the link as the other. Confirm the displayed group name and explicitly join, then use the administrator’s member controls to promote, demote or remove that membership.

### Inspect the Finance projection of groups

Finance mirrors every group and its members automatically: each group creation, join, leave and removal publishes an event, and Finance's listeners update `finance.groups` and `finance.actors` asynchronously, usually within milliseconds. Role changes do not affect Finance. To inspect the projection, connect as `sharewise_app` and compare it with Group's membership:

```sql
SELECT g.id, g.membership_revision, f.state, f.current_revision
FROM groups.groups g LEFT JOIN finance.groups f ON f.id = g.id;

SELECT group_id, user_id, deleted, upstream_revision, updated_at
FROM finance.actors
ORDER BY group_id, user_id;
```

Each actor's `upstream_revision` is the group's membership revision of that user's last join or departure; a departed member stays as a row with `deleted = true`. Groups that existed before this integration are initialized by the migration `V202611281110` on the next start. Stop the running backend before starting the upgraded one, because Flyway migrates during startup and no Group write may happen between the initialization and the start of the new listeners. Locally, `./deploy/scripts/k3d.sh up` rebuilds and rolls the backend in this order.

### Inspect and resubmit event publications

Pending and failed deliveries are visible in the registry. Completed publications are deleted, so an empty table means everything was delivered. Connect as `sharewise_app` (password `sharewise_app_dev`) to database `sharewise` and run:

```sql
SELECT listener_id, event_type, status, completion_attempts, publication_date, last_resubmission_date
FROM messaging.event_publication
ORDER BY publication_date;
```

`FAILED` rows are resubmitted automatically by `FailedPublicationResubmitter` with exponential backoff (see [recovery](architecture/messaging.md#recovery)). To retry sooner, restart the backend: outstanding publications are republished on startup. Rows already in status `RESUBMITTED` are not republished; they become `FAILED` after the 10-minute staleness period and are then retried. Do not delete rows by hand unless the publication is deliberately resolved, as described for renamed or removed listeners and for a contradicting membership fact below.

### Resolve a contradicting membership fact

A `ConflictingMembershipFactException` in the backend log names the group, user and revision of two Group facts that disagree. Read the [contradiction contract](architecture/messaging.md#group-to-finance-membership-projection) first. Correct the Group producer defect and deploy the correction, then run [`resolve_membership_contradiction.sql`](../src/backend/sharewise/hosts/modulith/src/main/resources/db/recovery/resolve_membership_contradiction.sql) with `psql` as `sharewise_migrator`, passing the values from the exception:

```sh
psql -X -h <host> -U sharewise_migrator -d sharewise \
  -v group_id=<group> -v user_id=<user> -v revision=<revision> \
  -f src/backend/sharewise/hosts/modulith/src/main/resources/db/recovery/resolve_membership_contradiction.sql
```

If `psql` is available only in the PostgreSQL container, run it there with `docker exec -i`, omit `-h` and `-f`, and redirect the script to standard input.

The script is one transaction that blocks membership changes and Finance writes of the group until it commits. Run it unmodified and as a whole. Do not replace it with a separate read and update: a membership event processed between them could be overwritten.

After taking the locks, the script prints `contradiction_outstanding`. It is `false` if no outstanding publication contradicts the actor at this revision; the script then changes nothing and can be repeated safely. The results of `UPDATE` and `DELETE` show what happened; record them with the decision:

| Actor updated | Publications deleted | Meaning |
| --- | --- | --- |
| yes | at least one | Finance retained the wrong state; it is corrected and the pair is settled. |
| no | at least one | Finance already agreed with Group; only the pair's publications are removed. |
| no | none | `contradiction_outstanding` is `false`: a newer fact superseded the pair, and its redelivery completes the publication, or the pair is already resolved. If the log still reports the contradiction, check the values. A remaining publication that agrees with the actor completes by itself or through redelivery. |

Any reported error rolls the transaction back, so no actor or publication has changed. After a lock timeout, run the script again.

`Group root … does not exist` or `Finance root … does not exist` means that the script could not lock both roots. Do not retry, create the missing root or edit the actor and publications by hand. Check the group ID against the exception first. If it is correct, investigate why the root is missing: ShareWise has no operation that deletes a group, and Finance creates the root before any actor, so a missing root indicates data loss or a manual change. The outstanding publications continue to be retried in the meantime, and a redelivery provisions a missing Finance root again; a root that reappears this way still needs the investigation.

`Revision … exceeds membership revision … of group …` means that Group has not assigned the contradicted revision. Check the revision against the exception first. If it is correct, do not retry, delete the publications or lower the actor's revision by hand. Finance discards Group's real membership facts for this user as stale until Group reaches that revision, so establish which facts the producer published and whether other users or groups are affected, and have the maintainers decide on a correction. The outstanding publication continues to be retried in the meantime and keeps the problem visible in the log.

A backend restart is not needed. Inspect the [Finance projection](#inspect-the-finance-projection-of-groups) and the registry afterwards. One further logged contradiction is possible if a delivery was already in progress; it changes nothing and is not retried.

## Build, test and run

Backend, from the repository root (`clean verify` without a profile runs all three when PostgreSQL is available). See [Backend testing](development/tests.md) for prerequisites, focused execution and troubleshooting. The [inter-service HTTP startup contract](architecture/inter-service-http.md#transport-replay) requires `jdk.httpclient.disableRetryConnect=true` and `jdk.httpclient.enableAllMethodRetry=false` at JVM start. The backend image `ENTRYPOINT`, `spring-boot.run.jvmArguments` on the modulith plugin, and Surefire/Failsafe already pin them. Pass both flags for a direct JAR launch.

```sh
cd src/backend/sharewise
./mvnw -Punit-tests clean verify
./mvnw -Pintegration-tests clean verify
./mvnw -Pe2e-tests clean verify
./mvnw -Punit-tests -DskipUnitTests=true clean package
java -Djdk.httpclient.disableRetryConnect=true -Djdk.httpclient.enableAllMethodRetry=false -jar hosts/modulith/target/sharewise-0.0.1-SNAPSHOT.jar
```

Frontend development, API-client tests, styling conventions and quality checks are documented together in the [frontend development guide](development/frontend.md). Its commands run from `src/frontend/` using the checked-in npm lockfile; the isolated Vitest project includes the API-client test suite.

The frontend `.npmrc` rejects unreviewed dependency lifecycle scripts. Keep the policy in place; see the [frontend guide](development/frontend.md) for the full validation workflow.

The starter defaults to frontend port 3000 and backend port 8080. Consult the backend `pom.xml`, wrapper configuration, frontend `package-lock.json`, and frontend-specific `src/frontend/AGENTS.md` for authoritative build and dependency details. Use project-owned commands rather than modifying dependencies merely to work around a developer's environment.

## Application images (P2.6a)

The backend and frontend Dockerfiles are buildable directly from a clean source checkout. The backend Dockerfile uses Maven 3.10.0/JDK 25 in its build stage, then a Java 25 JRE runtime with a non-root UID and a `curl` HTTP readiness check at `/api/system/v1/health`. That endpoint requires a working PostgreSQL connection; running the backend image without correctly provisioned database roles will not result in a ready service. Maven test gates run separately in CI.

The frontend Dockerfile builds the Next.js static export using Node.js 24 and the checked-in npm lockfile. The **static** image stage is the published frontend: Nginx serves HTML and assets on port 80 behind Traefik, which terminates TLS and routes `/api`. HTML uses `no-store`; fingerprinted Next.js assets are immutable. The Spring production profile trusts forwarded headers only behind that private ingress. Development mode does not. Local day-to-day startup is [k3d](../deploy/README.md#local-k3d-cluster). Image-level HTTP composition checks use `bash deploy/scripts/test-images.sh`. Daemon-free Nginx contract tests remain `python3 -m unittest discover -s deploy/tests -p 'test_*.py' -v`. Local UI work still uses `npm run dev` (port 3000) with the `BACKEND_URL` rewrite.

GitLab publishes versioned images through a daemonless builder only for protected `main` pushes and protected `dev-<slug>` Git tags. It records matching, verified image digests in the `image-release/release.json` pipeline artifact. See [CI and diagnostics](development/tests.md#ci-and-diagnostics) for the publishing contract and its remaining acceptance limits.

## Application modules

The backend combines [closed logical application modules and physical Maven artifacts](architecture.md#physical-artifacts-and-composition). The parent imports the Spring Modulith 2.2.0 BOM; module annotations express logical dependencies, and the host verifies the assembled module graph. Each library controls its bean discovery through explicit composition configuration. The host chooses those configurations; application code must not import another context's composition or implementation.

A new logical module creates its package directly below `de.hsh.favs.sharewise` and declares every module API or named interface that the module uses in its `package-info.java`:

```java
// Illustrative module declaration
@ApplicationModule(allowedDependencies = { "shared::jooq" })
package de.hsh.favs.sharewise.example;

import org.springframework.modulith.ApplicationModule;
```

A module without dependencies declares `allowedDependencies = {}`. `ApplicationModuleStructureTests` pins the current list of modules, so the slice that adds a module also updates that expectation. To publish a sub-package to other modules, annotate its `package-info.java` with `@NamedInterface("<name>")`; consumers then declare `"<module> :: <name>"`. Keep a named interface limited to the contracts other modules need.

The full backend Unit build runs module and artifact verification, including `ApplicationModuleStructureTests` and `ModuleVerificationFixtureTests` in the host. Run `./mvnw -Punit-tests clean verify` from the reactor root. For a focused host selection, use the [guarded reactor test selection](development/tests.md#run-the-suites).

A violation names the modules and types involved, for example `Module 'consumer' depends on module 'provider' via ...Consumer -> ...ProviderApi. Allowed targets: none.` Fix it by using the other module's published API or, when the dependency is intended, by adding it to the consumer's `allowedDependencies` for review. Do not publish internal packages or open a module merely to silence verification; `ApplicationModuleStructureTests` rejects open modules and publication from any module’s internal implementation packages, which Spring Modulith alone accepts.

The verification tests also run small fixture applications under `de.hsh.favs.modulithfixtures` in the test sources, one per rule, to prove that each kind of violation is detected. They live outside the application root, so they are never part of the real application's module model or Spring context.

## Compose inter-service HTTP clients

An outbound host imports `InterServiceHttpClientsConfiguration` explicitly. Register one `InterServiceClientDefinition` per client name through an `@InterServiceClient("name")`-annotated `@Bean` method whose qualifier matches the definition name, and contribute the middleware registrations separately. The host supplies its certified `ServiceIdentity`, single resolvable outbound `JwtSignatureService` bean, Transport CA bundle path and clock using the existing [credential infrastructure](architecture/verified-credentials.md). The [HTTP architecture](architecture/inter-service-http.md#middleware-composition) explains the registration SPI and lifetime rules.

For a database-independent service-delivery consumer, the following illustrative configuration assumes the host has already provisioned its signing service, identity, clock and externally configured URI and trust-anchor path. The URI and recipient audience are illustrative; the eventual gateway/provider contract owns the actual values. The delivery client has no user-credential capture and its Finance destination does not permit delegation.

```java
@Configuration(proxyBeanMethods = false)
@Import(InterServiceHttpClientsConfiguration.class)
class DeliveryHttpConfiguration {
    static final String DELIVERY = "finance-delivery";

    @Bean
    @InterServiceClient(DELIVERY)
    InterServiceClientDefinition deliveryClient(
            ServiceIdentity identity,
            @Qualifier("financeBaseUri") URI financeBaseUri,
            @Qualifier("transportTrustAnchor") Path trustAnchor,
            Clock clock) {
        return new InterServiceClientDefinition(
            InterServiceClientName.of(DELIVERY),
            List.of(HttpDestination.of(new DestinationId("finance"),
                financeBaseUri, "urn:sharewise:api:finance", false)),
            identity, trustAnchor, clock, List.of(), false);
    }

    @Bean
    MiddlewareContribution deliveryMiddleware() {
        return HttpMiddlewareTemplates.contribution(
            HttpMiddlewareTemplates.delivery(InterServiceClientName.of(DELIVERY)));
    }
}
```

Inject `@InterServiceClient(DeliveryHttpConfiguration.DELIVERY) InterServiceHttpClient` in the delivery adapter's constructor or factory method. Send calls with `SERVICE_ONLY` authentication and explicit replay safety. The template permits at most one application attempt, bounded concurrency and no breaker; the adapter still owns the endpoint-specific request, response contract and recovery decision. This example shows shared infrastructure usage, not an implemented Finance Messaging Gateway.

For the existing remote IAM and Group authority configurations, use the qualifier `InterServiceClientName.AUTHORITY`, the name `InterServiceClientName.authority()` and `HttpMiddlewareTemplates.authority(name)`. Supply the required destination IDs and audiences from the respective client-library contracts, permit delegation for those destinations and set `captureUserCredentials` to true. A relational host also supplies its active-transaction execution guard. Do not select an unqualified client by destination ID. The remote port configurations require the qualified authority client and validate their destinations at startup.

Additional middleware can be contributed independently as a typed registration bean, referring to the target name and a registration-specific ID and priority. The factory can be a separately injected bean shared by multiple registrations; it creates destination-local handlers rather than sharing mutable resilience state across clients. Custom adapter or terminal registrations are the same trusted host composition as the rest of outbound HTTP wiring: the composer accepts any cardinality-valid chain, including one that omits the attempt gate or prepared HTTPS terminal. Ordinary authority and delivery clients use the templates, which install both. Use [the canonical policy and template definitions](architecture/inter-service-http.md#policy-and-configuration) for defaults, overrides and available ordering slots. Invalid or conflicting contributions fail at composition time.

For standalone service-only compositions without Spring assembly, construct the same definition and call `InterServiceHttpClients.create(definition, signatures, HttpMiddlewareTemplates.delivery(definition.name()))`. The caller owns the returned client's closure; Spring manages that lifecycle for assembled singleton clients. In either case establish the required JDK retry properties at JVM launch (see [Build, test and run](#build-test-and-run)).

## Operation scope usage

The backend provides an [explicit application-operation DI scope](architecture/dependency-injection.md), independent of Spring web request scope and physical transactions. Public contracts live in `de.hsh.favs.sharewise.shared.infra.di`, published to other modules as the named interface `shared::di`; Spring-specific wiring under `shared.infra.di.internal` is not published.

Mark a Spring-managed service with `@Scope("operation")` when one operation needs a shared instance of its mutable state. Constructor dependencies are resolved by **Spring**, not by a custom activator. Inbound adapters dispatch an entry-service type rather than obtaining an operation-scoped bean during construction. HTTP controllers use the request-scoped `OperationIngressDispatcher`, which composes caller-side inputs; non-HTTP adapters may use the core `OperationDispatcher` directly or compose their own contributors. The example below illustrates a core dispatcher call:

```java
// Illustrative service types.
@Component
@Scope("operation")
final class ExampleState {
    private int calls;

    int next() { return ++calls; }
    int current() { return calls; }
}

@Service
@Scope("operation")
final class ExampleService {
    private final ExampleState state;

    ExampleService(ExampleState state) { this.state = state; }

    int handle() { return state.next(); }
}

// Inside an inbound adapter:
int result = dispatcher.dispatch(ExampleService.class, ExampleService::handle);
```

Infrastructure and tests that need to inspect multiple beans inside the *same* scope use the scope factory directly. The provider is usable only inside `run(...)`; closing remains the caller's responsibility:

```java
try (ServiceScope scope = scopeFactory.createScope()) {
    scope.run(provider -> {
        ExampleService service = provider.getRequiredService(ExampleService.class);
        ExampleState state = provider.getRequiredService(ExampleState.class);
        int result = service.handle();
        assertEquals(1, result);
        assertEquals(1, state.current()); // Both references share the same state.
        return null;
    });
}
```

The factory may create independent nested DI scopes, but **nested `OperationDispatcher.dispatch(...)` calls are prohibited**. Do not use the outer scope's provider or already-created services from within a nested activation. Scopes and providers are confined to their creating thread; after closure, references must not be retained or used. Singleton-to-scoped dependency capture and escaped references are code-review concerns, not guarantees of automatic lifetime analysis.

The Unit suite exercises these contracts without PostgreSQL. From `src/backend/sharewise`, run `./mvnw -pl shared -Punit-tests -Dtest=ServiceScopeTests,OperationDispatcherTests,MultipleApplicationContextIsolationTests clean test` for the shared scope contracts, or the full Unit gate `./mvnw -Punit-tests clean verify` for the host seam and the other module tests. Offline cache settings and PostgreSQL-backed test commands are documented in [Backend testing](development/tests.md).

## Transaction and persistence adapter usage

An operation-scoped entry service decides when to open a transaction and what to persist. The returned `TransactionOutcome` controls the physical disposition **after** the callback finishes; expected business errors are ordinary result values, not automatic rollback triggers:

```java
@Service
@Scope("operation")
final class ThingService {
    private final Transactions transactions;
    private final ThingStore things;

    ThingService(Transactions transactions, ThingStore things) {
        this.transactions = transactions;
        this.things = things;
    }

    Optional<Thing> find(UUID id) {
        return transactions.execute(() ->
            TransactionOutcome.abstain(things.getThingById(id)));
    }
}
```

An operation-scoped persistence implementation injects `JooqAccess` or `JpaAccess` rather than a `DSLContext` or `EntityManager` obtained during construction. A repository method obtains its current-segment facade locally and finishes all SQL access before returning:

```java
@Override
public Optional<Thing> getThingById(UUID id) {
    DSLContext db = database.dsl();
    return db.selectFrom(THING)
        .where(THING.ID.eq(id))
        .fetchOptional(this::mapThing);
}
```

The examples use illustrative domain types and a generated `THING` table, not existing business classes. An accessor can be retained by the operation-scoped repository; **the returned jOOQ/JPA facade, queries and managed entities cannot be retained across calls or transaction segments**. Once a segment ends, obtaining another facade through the accessor is valid in a subsequent segment, but previously issued facades remain invalid. See the [transaction architecture](architecture/transactions.md) for outcomes, lifecycle and failure semantics.

From `src/backend/sharewise`, run the Unit gate with `./mvnw -Punit-tests clean verify` (including the host's fake-manager `TransactionsTests`). Run rollback-isolated PostgreSQL operations with `mvn -Pintegration-tests verify`, or real-commit mixed-adapter workflows with `mvn -Pe2e-tests verify -Dit.test=RelationalTransactionE2E`. The PostgreSQL suites exercise physical SQL, isolation and commit/failure behavior; the Unit suite does not contact a database.

## Development conventions

- Use UTF-8 without BOM, LF line endings and final newlines, following repository formatting configuration. Prefer four-space indentation for Java unless an adopted formatter specifies otherwise.

The repository includes a Git pre-commit hook that enforces UTF-8 without a BOM for staged tracked text (including Java, shell scripts, Maven XML, GitLab YAML and documentation). Enable it once per clone with `git config core.hooksPath .githooks`. The hook checks the **index**, so unstaged fixes are not treated as committed. The `pre-build` CI encoding job runs the same `python3 scripts/ci/check-source-encoding.py` checker against all tracked working-tree files and verifies its test fixtures; only files explicitly marked binary in `.gitattributes` are exempt from UTF-8 decoding; all other tracked files must also be NUL-free, including those covered by Git `text=auto`. Add new binary formats to `.gitattributes` explicitly rather than relying on automatic classification. Python 3 and Git are required for local execution. Line-ending normalization is handled separately by `.gitattributes`.
- Keep application/core contracts separated from transport DTOs and persistence implementation details; refer to [architecture](architecture.md) and [domain model](data-model-design.md).
- Use other modules only through their top-level API or named interfaces, and declare every module dependency in `allowedDependencies`; see [application modules](#application-modules).
- Prefer constructor-injected, cohesive services and operation-specific data access. Keep operation-local mutable state out of singleton services. Follow the [operation-scope usage rules](#operation-scope-usage) and the [DI architecture](architecture/dependency-injection.md) for lifecycle ownership; singleton capture and escaped-reference misuse are reviewed rather than automatically detected by Spring.
- Add and run focused tests for changed behavior. Validate database concurrency and query contracts against the intended database once those adapters are introduced.
- When a build or test cannot run, identify whether the blocker is tooling, dependency resolution, project compilation, a test failure, or external infrastructure. Do not conflate missing local prerequisites with source-code defects.

Offline SDK/cache provisioning is an **external developer-environment workflow**, not a product repository contract. Keep downloaded JDKs, Maven repositories, npm caches, container images, credentials and other machine-specific setup artifacts outside the source tree.

For task specification, phased agent implementation, independent review and human acceptance, see the [AI-assisted development and QA workflow](development/ai-development-workflow.md). The [ChatGPT workspace guide](development/chatgpt-development-workflow.md) describes the hosted offline-toolchain and GitHub mirror workflow.

### Failure handling and contract ownership

Distinguish failures by whether they are possible in a correctly functioning system and by what the consumer needs for its own correctness (see [Vexing exceptions](https://ericlippert.com/2008/09/10/vexing-exceptions/)).

- **Expected operational failures:** Handle relevant business rejections, invalid user input, concurrent changes and exogenous failures (for example unavailable services or interrupted connections) explicitly. Prefer typed outcomes for expected conditions, and provide graceful degradation or safe recovery where appropriate. An uncertain mutation outcome must not be interpreted as rollback.
- **Violated implementation preconditions:** Assert assumptions on which the consumer directly relies, such as unique identities when constructing a keyed collection. Let existing library assertions do their work instead of duplicating them. Fail observably rather than silently repairing an impossible state; an exception and diagnostic stack trace through the normal error boundary are sufficient for the MVP. Retain simple existing error handling where useful; do not introduce elaborate recovery for programming or integration defects.
- **Other semantic contract violations:** The owning component enforces its domain rules and verifies them in its tests. Consumers of trusted components must not redundantly validate, hide, or silently correct unexpected semantic values when their own operation does not depend on those invariants. A visualization can present inconsistent authoritative amounts without independently verifying the accounting behind them.

Security and trust boundaries take precedence: validate transport representations, correlate responses with their originating requests and authenticated lifetimes, enforce authorization and preserve safe rendering. Correct consumer behavior includes mutation construction, not only rendering; never collapse ambiguous persisted values into an editable command. Keep diagnostics free of credentials and unnecessary private data. The [frontend validation guidelines](development/frontend.md#validation-at-frontend-boundaries) apply these principles to browser consumers.

## Portable offline dependency handoff

The optional [`scripts/create-offline-handoff.sh`](../scripts/create-offline-handoff.sh) prepares a reusable **Linux x86-64 offline build environment**. It does **not** bundle Git history or project sources. It keeps the required official vendor archives for **Temurin JDK 25**, **Node.js 24**, and **Maven 3.10.0** intact, and separately compresses **Maven and/or npm dependency caches**, manifest checksums and a verification script. This prevents the large language SDKs from being recompressed into a single monolithic archive.

On a network-connected Linux x64 checkout:

```sh
scripts/create-offline-handoff.sh pack
```

The default includes both projects. To prepare a smaller handoff for a single area, use `--deps maven` (backend, JDK + Maven) or `--deps node` (frontend, Node.js + npm):

```bash
scripts/create-offline-handoff.sh pack --deps maven
scripts/create-offline-handoff.sh pack --deps node
```

These selections prepare, package and verify **only** the chosen cache, include checksums only for that project's dependency descriptors and publish only its required vendor archives. The verifier reads `manifest/dependency-selection.txt` automatically. A backend-only handoff does not require frontend source files or Node.js; a frontend-only handoff does not require backend source files, Java or Maven. Existing combined handoffs without the selection manifest remain supported. To exercise the pack/verify selection logic without downloads, run `scripts/test-offline-handoff.sh`; its stand-in toolchains test orchestration and compatibility, not actual Maven/npm dependency completeness.

The script uses `wget` to download and checksum-verify the toolchains and caches their original archives under Git-ignored `.offline-handoff-cache/toolchains/`. Its default output layout is:

```text
.offline-handoff-cache/
├── sharewise-offline-deps-linux-x64.tar.gz
├── sharewise-offline-deps-linux-x64.tar.gz.sha256
└── toolchains/
    ├── OpenJDK25U-jdk_x64_linux_hotspot_*.tar.gz
    ├── node-v24.*-linux-x64.tar.xz
    └── apache-maven-3.10.0-bin.zip
```

For the default bundle, **supply the four files separately**, plus the small dependency-archive checksum file, when transferring the environment. Selective bundles use the default filenames `sharewise-offline-deps-maven-linux-x64.tar.gz` or `sharewise-offline-deps-node-linux-x64.tar.gz`, each with its own `.sha256` file, and need only the two backend toolchains or the single frontend toolchain listed in `manifest/toolchain-files.txt`. A shared output directory may contain additional archives from other bundles; do not transfer them unless the selected manifest requires them. Toolchain archives remain in their original formats and have individually recorded SHA-256 hashes. Use `--output` to choose another destination (its `toolchains/` sibling folder will be populated), `--cache-dir` to choose a shared download cache, or `--jdk`, `--node` and `--maven` to supply your own vendor archives.

`pack` runs connected dependency acquisition and real backend/frontend builds in temporary source copies, then re-verifies using strict offline Maven and npm invocations. Neither the source nor extracted SDKs enter the compressed dependency archive; neither `node_modules` nor compiled output is retained.

On a Linux x64 receiving machine, place the dependency archive and `toolchains/` folder together and unpack **only the dependency archive** into a separate `deps/` directory:

```sh
mkdir -p deps
tar -xzf sharewise-offline-deps-linux-x64.tar.gz -C deps
./deps/verify-offline.sh verify deps --source /path/to/sharewise
```

The Maven cache is populated by running the actual `-Punit-tests clean verify` lifecycle, including Spring Boot repackaging and Surefire/Failsafe plugins, rather than prefetching every plugin managed by the Spring Boot parent. The opt-in `jooq-codegen` profile is excluded: generated sources are already committed, and the handoff does not provide PostgreSQL. Running code generation separately requires a migrated PostgreSQL schema and its plugin dependencies.

The verifier hashes the required original toolchain archives, extracts them to temporary storage, checks the selected source dependency descriptors and runs the corresponding backend tests and/or frontend lint/build without network access. If the vendor archives live elsewhere, supply `--toolchains /path/to/archives`. Verification needs Linux x64, `tar` and basic Unix checksum utilities, plus Python 3 when verifying Maven builds (to unpack the original Maven ZIP), but not preinstalled language toolchains. See `README-OFFLINE.md` within the dependency archive for more information.

Ordinary source changes do **not** invalidate the handoff. Changes to the **selected** project's dependency descriptors invalidate it conservatively: the Maven manifest covers every reactor POM (parent, libraries and host) and the wrapper properties; the npm manifest covers `package.json` and `package-lock.json`. Adding or removing a reactor POM also changes the Maven manifest. Refresh only the affected handoff. Container images, PostgreSQL and external services are not included and require separate provisioning. The frontend starter avoids build-time Google Fonts network requests.
