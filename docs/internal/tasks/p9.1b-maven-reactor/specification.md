# P9.1b - Maven reactor and published client libraries

**Status:** Approved for implementation. **Scope:** [P9.1b](../backlog.md#p91---transition-foundation-and-behavioral-baseline). **Plan:** [Implementation plan](plan.md).

The [Phase 9 foundation](../../integration/phase-9-foundation.md#service-ownership-and-composition) establishes the transition from the modulith to independently composed services. P9.1b creates the physical build and composition boundaries needed for that transition while preserving the running modulith. In particular, a consumer of another context's credentials, authority or integration facts must be able to depend on that context's client library without depending on the authoritative implementation.

The [application architecture](../../../architecture.md), [operation scopes](../../../architecture/dependency-injection.md), [transactions](../../../architecture/transactions.md), [persistence](../../../architecture/persistence.md), [verified credentials](../../../architecture/verified-credentials.md), [distributed authorization](../../../architecture/distributed-authorization.md) and [messaging](../../../architecture/messaging.md) describe the behavior to preserve. The [Phase 2](../../integration/phase-2-foundation.md), [Phase 3](../../integration/phase-3-foundation.md), [Phase 4](../../integration/phase-4-foundation.md) and [Phase 5](../../integration/phase-5-foundation.md) contracts remain binding for the business operations.

## Starting point and scope

The backend is one Maven project and Spring Boot executable. Spring Modulith identifies logical modules by package and verifies their allowed dependencies, but the complete implementation is present in every backend build. IAM's primary JWT codec is configured alongside its signing and authentication services; its HTTP contribution also configures credential-entry protections. Group's membership trust and attestation issuer likewise share configuration. The semantic contexts and authority ports already let business operations express their dependencies without invoking a controller or accessing another context's database.

P9.1b separates these responsibilities into reusable, independently compiled libraries and business modules, establishes explicit assembly of their components, and preserves the transitional application as the only production-ready backend. A restricted service composition can be assembled and tested without the other contexts' authoritative implementations. The production standalone executables, remote verification providers/adapters (P9.2b1-b3), service credential admission, broker integration, owned database baselines, listener retirement, routing and separate deployment are follow-up tasks. The client libraries are the intended home of the future remote adapters; P9.1b does not implement a provisional or insecure transport.

This task introduces no business capability, public route, credential protocol, runtime topology, database migration or intentional change to runtime behavior. It does not supply P9.1a's performance workload, approve unrelated earlier tasks or change the shared P9 contract. A material change to that contract returns to P9.0. P9.1a, specified separately, measures the post-reactor modulith with a rerunnable client. Parity for this task does not include that workload.

## Architectural solution

### D1 - Physical artifacts complement logical modules

Keep the reactor, Maven wrapper and build entry point at `src/backend/sharewise/`. Use one parent/aggregator POM for common versions, plugin management and test conventions, and ordinary library JARs for reusable code. Only executable host modules apply Spring Boot repackaging. One source revision and release set remain sufficient; there is no independent library release process.

The proposed layout is:

```text
src/backend/sharewise/
├── pom.xml
├── mvnw
├── .mvn/
├── shared/
├── iam-client/
├── groups-client/
├── iam/
├── groups/
├── finance/
├── test-support/
└── hosts/
    └── modulith/
```

Names in this layout are proposed directory/artifact names; retain existing Java package names, particularly persisted event types and established published contracts, wherever practical. A logical Spring Modulith module can span a client and its authority JAR. Keep precisely one authoritative module declaration per logical module, preserve explicit named interfaces and the existing public/private contract, and verify discovery across the compiled reactor artifacts. Maven prevents compiled consumers from depending on absent implementations; Spring Modulith still verifies allowed dependencies and visibility within the assembled application. Neither replaces the other. Keep changes to module verification explicit where the artifact boundary requires them, including verification of any deliberate package moves; do not broaden permissions to make a split compile.

The arrows below indicate permitted production artifact dependencies (including those obtained transitively), not runtime network calls. Every business module and client library may consume the required shared technical capabilities.

```mermaid
flowchart TD
    Host[Modulith executable] --> IAM[IAM business module]
    Host --> Groups[Groups business module]
    Host --> Finance[Finance business module]
    IAM --> IC[IAM client]
    Groups --> IC
    Groups --> GC[Groups client]
    Finance --> IC
    Finance --> GC
    GC --> IC
    IC --> Shared[Shared technical library]
    GC --> Shared
    IAM --> Shared
    Groups --> Shared
    Finance --> Shared
    Host --> Shared
```

| Artifact | Owns |
| --- | --- |
| `shared` | Existing generic DI, transaction, persistence access, claims, cryptography, HTTP, health, result, validation and identifier infrastructure. No business or executable dependency. |
| `iam-client` | IAM-owned identity/eligibility contracts, semantic identity, primary credential profile, verification and evidence integration, and versioned IAM integration facts. |
| `groups-client` | Groups-owned membership/role and authority contracts, membership attestation interpretation, verification and correlation policy, and versioned Groups integration facts. Uses IAM's published client contracts. |
| `iam` | Account, session and profile operations, authoritative eligibility lookup and local adapter, primary credential issuance, IAM-specific HTTP endpoints and credential-entry policy, persistence and producer adapters. |
| `groups` | Organizational Group authority, own operations and persistence, local membership verification adapter, attestation issuance, IAM event consumer and Groups event publishers. |
| `finance` | Finance business operations, authorization-dependent decisions, financial persistence and Group event consumers. Publishes no new Java API. |
| `hosts/modulith` | Boot entry point, assembly of the above capabilities, common API security chain and route policies, host-local system endpoints, runtime configuration and the combined database migration lifecycle. |
| `test-support` | Reusable test-only code, independent of executable hosts and authority implementations. Consumed only through test-scoped dependencies. |

Begin with one cohesive shared technical artifact rather than translating each `shared::` named interface into a JAR. Split a further artifact only where a real dependency or independent composition need justifies it. Avoid adding contract/client pairs, interfaces or wrappers merely to reproduce the diagram. Exact internal configuration classes and package substructure remain implementation choices subject to the boundaries above.

### D2 - Authority-owned client libraries do not carry authority

An authority client library owns interpretation of its own credentials and published semantic/operation contracts, not the business state against which current eligibility is verified. For the existing local behavior, `IdentityContext`, `IdentityPort`, `GroupAuthorizationContext`, `GroupAuthorizationPort`, their result and failure types and the integration event records remain the established consumer contracts. Business services continue to depend on these contracts. The authoritative implementations and local adapters stay in the authority's business module; neither client library depends on those implementations, their generated metadata, repositories, credentials for issuance or application endpoints.

Separate public-key verification and profile configuration from issuing credentials. Share the authority's profile definition and semantic claim interpretation between verification and issuance instead of maintaining two sources of truth. A client-only composition can verify primary IAM evidence and, where required, Group membership attestations using trusted verification keys without a private key, issuer, session store or Group membership database. Do not satisfy a missing signer by using test keys, a permissive provider, an alternate profile or by silently downgrading an invalid supplied credential to anonymous evidence. An authority that is enabled to issue credentials retains existing fail-closed signing configuration and validation. Preserve the existing runtime property and key-file contract for the modulith; authority-only signing configuration must not be required by a verifier-only host. Do not leak signing keys into client libraries or consumer host configuration.

Keep source verification, the operation-scope initialization and ordered mandatory evidence correlation, semantic interpretation and resource-specific authorization separate. The common API chain and actual-MVC-route admission policy remain host composition, with reusable HTTP security infrastructure where justified. IAM's credential-entry cookie/CSRF/Origin protections belong to its authority contribution, not to the requirement to verify primary credentials in a consumer host. Preserve route classification, fail-closed behavior, controller annotations, problem responses, bearer challenge and supplementary credential recovery in the modulith. Existing browser cookie and attestation contracts remain unchanged; P9.2 owns their later transition. A host without IAM authority endpoints does not instantiate the credential-entry or issuance responsibilities simply to accept bearer evidence.

### D3 - Explicit composition and local transaction boundaries

The modulith assembles the same modules with the existing local authority adapters selected by host configuration or explicit imports. Establish narrowly owned, reusable composition entry points for the shared infrastructure, client and business modules. Host configuration explicitly selects installed capabilities; avoid an unrestricted scan or automatic configuration that implicitly activates every authority on the classpath or couples consumers to authority implementation classes. Composition entry points expose configuration, not private business services as new cross-module APIs. Scope registration, entity/repository discovery and property/resource selection must be consistent with the chosen set of modules. Retain the existing production Boot entry point and deployment behavior wherever practical.

The current host owns every business module and therefore needs all local listeners, repositories and issuers. Future hosts select only their owned business module plus needed client/technical libraries. P9.1b demonstrates this restriction with test compositions on classpaths lacking non-owned business modules; each uses explicit test authority-port substitutes where the remote adapter is not yet available. Do not publish production hosts with dummy authority adapters, dummy databases, simulated admission or unfinished broker integration. The remaining IAM/Groups host can later omit Finance without retaining its components. A local listener in a currently installed business module is not a substitute for the future broker ingress; its retirement follows the P9.3/P9.2 cutover gates.

Select the authority port implementation at composition, never via local/remote flags in business services. Maintain one operation-scoped graph per application operation and the shared transaction coordinator's existing sequential segment, rollback-only, commit/failure and resource-expiration guarantees. In particular, Group caller-projection reconciliation must roll back a missed write before obtaining the IAM eligibility result, then provision and revalidate the retried write; Finance archival must obtain current Group authority before opening the Finance segment and revalidate mutable local preconditions under the root lock. No new synchronous authority check, nested dispatch, transaction wrapper, distributed transaction or automatic mutation retry is introduced. An authority/projection failure remains the existing typed denial/unavailability or unexpected failure, rather than a permissive or speculative recovery path.

### D4 - Preserve database and event compatibility

The transitional host retains one PostgreSQL database, separate migration/runtime roles, one physical transaction manager and the existing Flyway lifecycle. Retain all historical migration files, names, contents, locations as seen by Flyway, schema history and configuration, bootstrap grants, recovery scripts and production resource behavior. Physical placement of those files and codegen tooling can change, but applied migration checksums and privileges must not. Generated jOOQ classes stay in their owning authority/Finance artifact's private persistence packages, with unchanged package names and semantics; never hand-edit them. The real opt-in generation/freshness gate continues to regenerate from the combined migrated database, detects missing, changed and extra generated files in all owning modules and does not resolve generator-only plugins during the ordinary offline build.

Preserve Spring Modulith's producer-transaction publication records, serialization and stable event FQCNs; preserve explicit listener IDs, subscription ownership, no caller identity for event ingress, consumer-owned commits, completion after commit, failure retention, replay and idempotent projection behavior. Outstanding rows from the pre-reactor modulith must remain deliverable. A higher membership revision supersedes a retained actor, older/repeated events preserve state and the current equal-revision contradiction behavior stays intact until P9.3c. The shared P9 reset path exists if an incompatible change later becomes necessary; this refactoring should not require any reset, registry cleanup or dedicated upgrade tooling. If preserved identity or history proves impractical, stop for a reviewed compatibility/reset decision before affected work.

All state remains owned by its existing context, with no cross-context SQL or foreign keys added. Existing Finance group-root serialization, immutable versions and journal, checked financial revisions, lifecycle/actor authorization, exact read-side accounting and read-after-write behavior are unchanged.

### D5 - Build and test boundaries

The reactor is the normal clean-checkout build. Centralize existing Java, Maven, Spring and dependency versions and shared plugin/profile conventions in the parent; declare each library's real dependencies rather than inheriting the entire former application dependency set into every child. Dependencies remain acyclic in all scopes, including test scope. Avoid new dependencies unless necessary and reviewed.

Tests belong with their subject when this gives meaningful independent coverage. Shared operation-scope/transaction and credential utilities should remain testable without executable hosts; local authority/consumer behavior uses narrow fixtures. Retain aggregate module verification, full-application MVC, cross-context delivery, combined-schema and database lifecycle tests at the modulith boundary. Existing shared PostgreSQL context/bootstrap, operation harnesses, time/credential fixtures and inspection helpers are to be reused, not independently reinvented in each module. Parameterize genuinely reusable context setup by explicit application configuration and resource ownership rather than referencing `ShareWiseApplication` in a reusable library. Keep modulith-specific defaults, seed/migration fixtures or tests at the host. A test-support artifact must not create even a test-scoped Maven cycle (notably a self-dependent library via its test fixtures); keep producer-specific fixtures with their owning tests or use a narrow independent fixture if necessary. Retaining individual tests at the aggregate boundary is preferable to a gratuitous artifact split or weakening coverage. Preserve package-private testing where appropriate without publishing implementation types merely to make tests compile.

Preserve Unit, real PostgreSQL Integration and E2E selection and the fixture/transaction semantics in the [test architecture](../../../architecture/tests.md) and [developer test guide](../../../development/tests.md). Existing tests may move but must not be silently lost, skipped, weakened or duplicated. JUnit parallelism 16 and independent cleanup remain supported; a module with no tests for a particular suite must not suppress the reactor-level obligation to execute that suite. The aggregate gate must detect accidentally empty test suites and inventory existing test cases by identity, not merely count the number of report files. Restricted composition tests must exercise the actual consumer classpath and provider wiring, not a fully populated modulith with unrelated beans mocked out.

CI, devcontainer, Docker and offline handoff paths must follow the reactor. Preserve supported root-level Maven profile commands, independently reported test gates, generation freshness, source checks, deployment smoke/test-only fixture isolation, clean-checkout production image build and paired release descriptor. In particular, the aggregate build reports all modules' relevant Surefire/Failsafe results; the image selects the precise executable artifact, not an arbitrary JAR; no test fixture or secret is shipped in the production image. The offline handoff discovers and verifies every selected reactor dependency descriptor and wrapper configuration, detects additions/removals/changes to the descriptor set, copies the full selected backend project, verifies through a clean reactor build and retains independent npm-only support. Refresh the Maven handoff for changed descriptors before claiming the new tree is compatible with a verified handoff. Preserve the frontend build and offline selection without changes to its dependency manifest.

## Acceptance requirements

The following properties are requirements, not executed tests. The implementation and acceptance evidence must identify the tested revision and distinguish a database-free assertion from actual persistence, wire or deployment behavior.

| ID | Scenario and setup | Expected outcome and evidence |
| --- | --- | --- |
| P91B-T01 | Clean reactor build; inspect effective/artifact dependency graphs and packaged classes, including Finance and Groups independently. | All library JARs build; the modulith executable contains the intended library JARs exactly once. No business implementation, generated metadata or authority-only signing/endpoint classes on the corresponding client-only or non-owner consumer classpath; no production-to-test-support dependency or Maven cycles. Unit/build assertions and compiled-artifact inspection. |
| P91B-T02 | Assemble all modules and run Spring Modulith verification with the existing negative fixtures; attempt an undeclared named-interface or private implementation dependency. | All intended logical modules/publications are found across JARs, verified dependencies remain closed and negative fixtures still reject violations. Retain the equivalent published API assertions and stable event type identities. |
| P91B-T03 | Assemble IAM-only, Groups-only and Finance-only business compositions using the required client libs and explicit fixture adapters; verify classpath and bean/route inventory, including context-owned persistence adapters. Activate each operation with its actual scope wiring. | Own components and appropriate client semantics present, no non-owned authority operations, repository/entity/issuer/controller/listener beans; exactly one selected authority port as needed, no ambiguous bean or scope capture. Missing required adapter cannot lead to permissive production fallback. Unit/component composition tests; DB-free evidence makes no claim of independent database startup or deployability. |
| P91B-T04 | Verify existing IAM bearer and Group supplementary credentials in verification-only composition with public keys; introduce absent, invalid/wrong-profile, untrusted, expired, wrong-session and inconsistent evidence. | Existing verification and mandatory correlation policies and semantic contexts hold without private material or issuer dependencies; invalid evidence fails before protected execution. No new issuance capability. Exercise real codecs/inputs and scope dispatch; preserve issuance and login/refresh/logout/CSRF/Origin regressions in the modulith. |
| P91B-T05 | Dispatch multiple sequential and concurrent operations (HTTP and events), including local authority calls and failures. Re-run scope and transaction contract fixtures. | Input contributions/admissions precede entry-service construction; no identity/state leakage or nested dispatch/transaction; physical commit, rollback, resource expiration, cleanup and uncertainty retain their guarantees. Unit and real PostgreSQL Integration/E2E as appropriate. |
| P91B-T06 | Execute Group creation/join with caller projection present, missing, denied, unavailable or concurrently delivered registration; execute Finance archive for eligible, denied, unavailable and stale local state. | Existing failure mappings and transaction ordering hold, including authoritative lookup only outside a consumer segment and revalidation under the write lock. Existing Unit and real PostgreSQL E2E assertions. |
| P91B-T07 | Provision fresh PostgreSQL 18 and run the host Integration/E2E publication, membership and recovery suites. Preserve Flyway migration checksums, public event FQCNs and listener IDs. Same-version restart/resubmit coverage uses publications written by this binary. | Flyway validation/migration, role authority, schema and generated metadata remain compatible; event class names and listener IDs are unchanged so current payloads deserialize to the same consumers. Atomic publication, post-commit completion, retained failure and per-actor revision/contradiction behavior unchanged. A dedicated boot against pending registry rows written by the pre-reactor JAR is not required for this MVP. |
| P91B-T08 | Re-run implemented Finance, IAM and Group endpoint and domain suites, including protected-route inventory, revision-aware reads, immutable version writes and lifecycle/settlement scenarios. | No newly introduced public route, authorization transition, result, state, ordering, history, exact amount or concurrency behavior; rejected writes remain effect-free. Existing backend Unit, Integration and E2E tests with real PostgreSQL for durable effects. |
| P91B-T09 | Run clean root-level Unit, Integration and E2E gates and exercise module-level targeted tests. Compare suite inventory with baseline and inspect reports/cache behavior. | Unit is offline/database-free; Integration and E2E remain separate, with correct physical rollback/commit and isolation boundaries. All baseline test identities accounted for or documented equivalent replacements; no empty or weakened suite. CI and local report evidence. |
| P91B-T10 | Build from clean source using the reactor POMs and run real jOOQ generation on freshly migrated PostgreSQL. Exercise freshness checks against a deliberately stale or incomplete committed metadata set (including an omitted generator execution in a disposable test), and offline verifier descriptor changes including a child POM. | Every context's metadata regenerates equivalently; stale/missing/extra metadata is detected, ordinary offline build requires no generator dependencies. Both selected handoffs behave correctly, including descriptor-set changes; refreshed Maven payload verifies strictly offline. CI, actual generator and script regression tests. |
| P91B-T11 | Build production and disposable smoke images from clean checkout; run the existing deployment and frontend-client regression against the modulith, including representative authenticated Group and Finance journeys. | Right executable boots, Flyway/resources and security policy work through actual ingress, no test fixture in production image; smoke fixture remains opt-in; production packaging/release references unchanged. CI/tooling, real Compose and frontend evidence, with prior frontend defects distinguished from regressions. |
| P91B-T12 | Compare pre-refactor reference inventory and workload with reactor results. | Same runtime topology, implemented API and observable domain outcomes; no unintended application changes or new cross-context calls. Behavioral parity does not require identical timings or a pre-reactor performance sample. Later measurements use the P9.1a workload. |

## Non-goals and follow-up ownership

P9.2b owns verified direct/delegated authority endpoints and actual correlated remote adapters in the client libraries, including service credential admission, resilience and TLS. P9.2a/c owns independent persistence and production-ready service hosts/cutover. P9.3 owns broker transport, producer-local delivery obligations and listener retirement; P9.6 owns Finance routing and sharding. Preserve the existing browser cookie contract, security profiles and contradiction recovery until their owning tasks explicitly change them. Kubernetes, independent releases, new business features and a generic module/plugin or test framework are not part of this refactoring.

The acceptance plan records pre-existing frontend failures and unavailable real-infrastructure checks. No completion or merge authorization follows solely from a green offline Unit build.
