# Phase 9 design handoff: Microservice transition and Finance sharding

**Status:** Proposed shared P9 target contract for P9.0 review. The behavioral reference is the modulith after the Maven reactor and before broker integration, service extraction or Finance sharding. [P9.1a](../tasks/p9.1a-modulith-reference/specification.md) owns the rerunnable black-box workload for that runtime. The 2026-12-14 presentation snapshot `49dc8a9` is design context, not a performance baseline. This handoff specifies the transition, not implemented distributed infrastructure or acceptance of unfinished earlier tasks. P9.2b1/b4 implements the certificate-backed JWT trust model, Service Principal and delegated admission, retained credential material, the shared outbound HTTP facility and deployment-local PKI; remote IAM and Group verification endpoints, production service-only routes, full internal TLS and the IAM cookie-path cutover remain later P9.2 work. The [backlog](../tasks/backlog.md#phase-9---microservice-transition-and-finance-sharding) owns task boundaries, critical sequencing and review gates; individual implementation tasks retain their own specifications, plans and human acceptance.

**Audience:** Service composition, persistence, messaging, security, gateway, deployment and acceptance owners. The goal is to preserve the existing application while changing its execution and integration topology, using established deployment infrastructure rather than building a general-purpose platform.

## Scope and provenance

| Source / authority | Used for |
| --- | --- |
| Final presentation, 2026-12-14, slides 6–12 and 14–17 | Financial consistency, distributed authorization, broker-first Strangler Fig transition and unified group-wise Z-scaling |
| [Architecture overview](../../architecture-overview.md) and [application architecture](../../architecture.md) | Bounded contexts, hexagonal boundaries, published APIs, scaling model |
| [Domain model](../../data-model-design.md), [P3](phase-3-foundation.md), [P4](phase-4-foundation.md), [P5](phase-5-foundation.md) | Existing business rules, immutable versions, lifecycle, authorization, exact projections and financial history |
| [Operation scopes](../../architecture/dependency-injection.md), [transactions](../../architecture/transactions.md), [persistence](../../architecture/persistence.md), [messaging](../../architecture/messaging.md) | Implemented execution, local atomicity, schema ownership, publication and consumer recovery |
| [Verified credentials](../../architecture/verified-credentials.md), [distributed authorization](../../architecture/distributed-authorization.md), [security design](../../stack/security.md) | Evidence admission, issuer-qualified profiles, authority ports and browser protocol |
| [Messaging design](../../stack/messaging.md), [deployment tooling](../../../deploy/README.md), P9.0 decisions below | Versioned broker/network integration, extraction/reset, certificate trust, K3s/GitOps, failure handling and measurement |

P9 preserves the implemented IAM, Group Management and Finance user journeys, including their public API and credential semantics. It introduces independent service composition, producer-local durable publication, independent persistence, remote authority adapters, group-wise Finance sharding, automated deployment and distributed acceptance. Unaccepted earlier tasks do not become accepted by this transition; baseline gaps that compromise these guarantees must be resolved. No additional business capabilities, ERD redesign or new bounded contexts are required.

This handoff refines the earlier target-design assumptions: broker integration precedes extraction, database ownership is split alongside extraction, a coherent destructive demo reset is permitted, synchronous verification may be public, and K3s is the preferred deployed platform subject to a bounded feasibility gate. The existing implemented architecture remains the reference until its respective adapters are replaced and verified.

## Service ownership and composition

| Component | Owns | Deployment / persistence |
| --- | --- | --- |
| IAM | Accounts, profiles, sessions, primary credential issuance and current identity verification | Independent service and PostgreSQL instance; producer-local outbox |
| Groups | Organizational groups, memberships, invitations, roles, Group attestations and current membership verification | Independent service and PostgreSQL instance; producer-local outbox; IAM user projection |
| Finance | FinancialGroup roots, retained actors, Expenses, Allocations, Settlements, ChangeRecords and exact financial projections | Same application image for every shard; one authoritative PostgreSQL instance per shard |
| Finance Messaging Gateway | AMQP consumption, event-to-HTTP translation and recoverable delivery | Stateless; no database or partition map |
| Finance Routing Gateway | One authoritative group-to-shard routing map | Stateless routing component; implementation selected in P9.6a/b |
| Public edge and frontend | Static frontend, same-origin API namespace routing, public TLS | Prefer packaged K3s Traefik for edge routing; frontend remains static |
| RabbitMQ | Durable transport and subscription queues | Single broker instance with persistent storage |

The Maven reactor separates reusable libraries, business modules and executable composition roots. IAM and Groups each publish a client library containing their semantic contexts/ports, credential profile and claim interpretation, remote authority adapter and relevant integration contracts. Consumers depend on these libraries, not authority implementations, private signing material or persistence. Shared technical libraries own reusable operation scopes, transactions, claim admission, generic cryptography, transport, resilience and test support. P9.1b establishes the [artifact and composition boundaries](../../architecture.md#physical-artifacts-and-composition) and existing client contracts; P9.2b implements the remote authority adapters within those libraries. Independent artifact release pipelines are not required. Preserve persisted event type names, listener IDs and serialized contracts where practical. Incompatible restructuring may use a deliberate coherent demo reset rather than publication migration or dedicated upgrade tooling.

The transitional modulith composes the same business modules with local authority adapters; standalone hosts compose only their owned business module and remote adapters as needed. Keep dependency direction verifiable by build/module tests, preserve operation-scoped execution independent of ingress, and select adapters at composition rather than branching inside business operations. A host must not instantiate a retired module's consumers, repositories or issuers. All business transaction segments remain local, with remote calls outside active consumer segments and mutable local preconditions revalidated before writing. There is no distributed transaction or shared domain model.

## Transition topology and persistence

| Stage | Running composition | Integration gate |
| --- | --- | --- |
| Reference | Post-reactor modulith: IAM, Groups and Finance on one PostgreSQL database | Rerunnable black-box workload through public ingress, before broker integration, extraction or sharding |
| Reactor | Build and composition split of that same runtime | Behavioral parity accepted for P9.1b, with no separate performance baseline |
| Broker-backed modulith | Same business host, RabbitMQ, Group consumer, Finance Messaging Gateway forwarding to Finance HTTP ingress | Real durable publication/processing, service admission and verified broker path before local listener retirement |
| Finance extracted | IAM + Groups remaining host; standalone Finance with its own PostgreSQL | Route Finance namespace and event ingress to its new owner; remote Group authority |
| Groups extracted | Standalone Groups; remaining IAM host; standalone Finance | Route Groups namespace to its new owner; remote IAM authority; independent IAM composition and retirement of transitional host |
| Sharded Finance | IAM, Groups, Finance A/B (or more), both Finance gateways | One map for REST and events, one authoritative shard per group |
| Final deployment | Complete distributed topology with automated deployment, metrics and acceptance | Real browser, security, recovery and performance evidence |

The Finance-first sequence avoids a transitional multi-datasource modulith. Service-owned schemas and tests can be prepared independently before cutover. Each extracted service uses its own datasource, transaction manager, Flyway lifecycle, credentials and generated metadata. Its PostgreSQL instance is a deployment-owned companion with an independent process and volume lifetime; application replicas share only their own service/shard database. A service restart does not recreate its database. There is no ambient shared PostgreSQL dependency, runtime cross-context query, FK or cross-database business transaction.

Extracted services start with fresh Flyway baselines derived from the accepted current schema, preserving business constraints, domain types, privilege separation, append-only Finance history and relevant publication infrastructure. Historical modulith migrations remain intact for its historical Flyway validation. The last remaining service may retain the original database and compatible migration history, with obsolete schemas and access deliberately retired, or start fresh. Never edit applied migrations or blindly copy the combined Flyway history to new databases. Remove cross-schema bootstrap from the new baselines; registration and membership facts establish projections through existing application operations. IAM local-miss reconciliation remains supported. The persistence transition does not carry forward the modulith-specific privileged contradiction recovery procedure, retired in P9.3c.

### Cutover and reset

The MVP has no customer-data preservation requirement. The required path uses an explicit coherent demo reset and reseeding, with downtime permitted. A one-time offline export/import demonstration is optional if affordable; online CDC, continuous migration infrastructure and online resharding are excluded. If an optional transfer is selected, preserve complete authoritative rows, IDs, financial versions, revisions, actors and relevant delivery obligations, not merely current balances or current memberships.

Fence source writes and ingress, stop/drain in-flight processing and reconcile delivery obligations before changing ownership. An intentional destructive reset must cover the affected authoritative data, dependent projections, producer publication registries, broker queues (including retry/dead-letter queues) and incompatible session state as one coordinated reset boundary; no pre-reset message may repopulate the new state. Recreate/seed through the supported contracts and verify the resulting topology before resuming traffic. If state is retained, finish or explicitly transfer outstanding publication obligations and preserve identity/signing trust for surviving sessions, except that the IAM cookie-contract cutover invalidates existing sessions as described below. Disable the old writer and listener path before enabling competing authority. Routing reversal is safe only while the old data is still authoritative; after new writes, revert through a reviewed recovery/reset procedure, not by pointing back to an obsolete copy. Ordinary GitOps reconciliation never performs a destructive reset. Backup and restore tooling and procedures are outside P9 scope. Independently restoring historical service state can invalidate revision ordering and already-acknowledged delivery assumptions; such restores are unsupported without explicit reconciliation. VM-level snapshots remain an external infrastructure concern, not a P9 deliverable.

## Broker integration and recovery

The [existing messaging contract](../../stack/messaging.md) supplies at-least-once delivery semantics. P9 first evaluates Spring Modulith registry-backed AMQP externalization against the actual confirmation and recovery requirements; use another supported outbox only if the selected implementation cannot meet them. Publication intent is written inside the producer's existing application transaction, in the same PostgreSQL database as business state. After extraction IAM and Groups own separate publication registries; Finance currently consumes but does not publish integration facts. Neither a shared outbox database nor the Finance business journal is a delivery registry.

### Published facts and transport

The four existing V1 records define the semantic payload. Preserve their minimal data and stable event identities, using explicit versioned logical types independent of Java package names. The names below are proposed wire identifiers to be finalized together by P9.3a and the consumers; the semantic fields are fixed by the existing records.

| Producer / record | Logical type | Payload (in addition to `eventId`, `occurredAt`) | Subscription |
| --- | --- | --- | --- |
| IAM `UserRegisteredV1` | `iam.user-registered.v1` | `userId` | Groups identity projection |
| Groups `GroupCreatedV1` | `groups.group-created.v1` | `groupId` | Finance group projection |
| Groups `GroupMemberAddedV1` | `groups.member-added.v1` | `groupId`, `userId`, positive `membershipRevision` | Finance group projection |
| Groups `GroupMemberRemovedV1` | `groups.member-removed.v1` | Same as addition | Finance group projection |

Use a JSON-compatible wire contract with explicit producer/type/version, lossless revision representation and bounded decoding. The type may be conveyed in an envelope or broker message metadata; no Java polymorphic deserialization or implicit class-name dispatch. Timestamps are diagnostic, not ordering authority. Group creation and the creator's membership fact can arrive in either order. Producers publish to their owned exchanges; subscribers own durable subscription queues and bindings. Provision topology through privileged infrastructure configuration. Establish and verify the expected durable queues and bindings before enabling affected publication at bootstrap, after a reset or during relevant topology changes. Coordinate changes with affected publishers; subscriber processes need not be running for their durable queues to receive facts. Assign producer/consumer-specific broker identities with least-privilege read, write and configure permissions, including default-exchange restrictions and narrowly scoped recovery publication. Runtime clients cannot inject facts on another authority's behalf or change the topology. During the transitional modulith, process co-location limits isolation. Finance has one logical subscription independent of shard count; retry/dead-letter queues do not encode business routing.

### Publication and consumer completion

```mermaid
sequenceDiagram
    participant P as Producer operation
    participant D as Producer PostgreSQL
    participant R as Publication relay
    participant B as RabbitMQ
    participant C as Consumer
    P->>D: State + publication obligation in one transaction
    D-->>P: Commit
    R->>B: Publish stable fact from durable obligation
    B-->>R: Confirm acceptance and routing outcome
    R->>D: Complete obligation
    B->>C: Deliver fact
    C->>C: Commit effect or establish successful no-op
    C-->>B: Acknowledge delivery
```

Broker confirmation and consumer acknowledgment are distinct. A producer completes the outbox obligation after confirmed durable broker acceptance and routing (mandatory publication with returns handled, or an equivalent transport guarantee). A positive publisher confirm alone does not establish routing. Unroutable, negatively confirmed or ambiguous publication stays recoverable and retries with backoff. The publisher knows its publication destination and event contract, not subscriber identities, queue names or consumer processing outcomes. Intended durable subscriptions and bindings are deployment responsibilities; ordinary broker confirmation cannot detect a missing intended binding when another queue matches. Do not introduce subscriber-aware outbox obligations or per-message topology checks. Concurrent relays and restart recovery retain stable event identities; duplicate publication is permitted. The consumer acknowledges only after a physically committed effect or confirmed successful no-op. Do not wrap application-owned transaction completion in an ingress transaction that delays physical commit.

Groups uses durable unique-user insertion; Finance uses root activation and source-revision actor guards, including removal tombstones. Membership facts carry the resulting state at a producer-owned revision. For each `(groupId, userId)`, insert an unknown actor or apply a strictly newer revision; otherwise abstain successfully. Group Management owns the one-state-per-revision invariant, enforced by its transactional membership revision allocation and publication tests. Equal-revision contradictions violate that contract; log an observed equal-revision state mismatch as an internal diagnostic, without changing the caller-visible successful no-op, causing retries or creating a special recovery API. The retained revision and state are never overwritten by an equal or older fact. A generic inbox is unnecessary unless a consumer has a side effect not protected by durable business-state idempotency. Relative ordering across different actors or activation/membership facts is not a correctness prerequisite.

P9.3c retires the modulith-specific `db/recovery/resolve_membership_contradiction.sql` operator script and its dedicated `MembershipContradictionRecoveryE2E` tests alongside the projection contract change. Reconcile the developer runbook, implemented architecture and affected projection/delivery tests at the same time. No distributed replacement or supported manual repair protocol is required. Prioritize producer correctness and prevention of drift over speculative reconciliation tooling.

### Recovery mechanism

```mermaid
flowchart LR
    O[Transactional outbox] -->|Confirmed publication| Q[Durable subscription]
    Q --> C[Consumer / Messaging Gateway]
    C -->|Committed or confirmed no-op| A[Acknowledge]
    C -->|Transient or uncertain failure| R[Durable delayed retry]
    R --> Q
    C -->|Unsupported or persistently failing| D[Recoverable dead-letter channel]
    D -->|Explicit reviewed replay| Q
```

The producer retries unconfirmed or unroutable publication periodically. Consumer failures, including uncertain HTTP responses after a possible Finance commit, retain the original event ID and payload for delayed recovery. Bound retry frequency, not retention lifetime: outstanding obligations remain indefinitely until successful completion or explicit operator intervention. Unsupported or persistently failing deliveries may be isolated in a recoverable dead-letter channel for diagnosis and controlled replay; never automatically abandon or expire an outstanding event. Any transfer to retry or dead-letter destinations uses broker-supported reliable transfer or confirmed durable republication before acknowledging the original. Duplicate transfers are safe; immediate requeue loops and silently discarded poison messages are not. Expose backlog, oldest pending age and failure counters to operators. Provide bounded concurrency and deadlines so downstream failures do not indefinitely monopolize healthy delivery capacity. Queue types, retry cadence and resilience mechanisms belong to P9.3a/b and P9.6a/b; no application-level fallback, automated repair or complex retention policy is required.

Broker migration verifies the new paths before removing local listeners. If both paths run temporarily, they invoke the same application operations and are duplicate-safe. For retained state, drain or transfer outstanding registry obligations before removing persisted listener IDs/classes; a reviewed coherent reset is the only permitted alternative to preserving those obligations. The Finance Messaging Gateway is introduced at this stage, initially forwarding to the modulith, rather than implementing a temporary direct Finance AMQP consumer.

## Service Principal authentication and delegation

**Status:** P9.2b1/b4 implements the certificate-backed JWT trust model, Service Principal and delegated admission, retained credential material, the shared outbound HTTP facility and deployment-local PKI described here. Remote IAM and Group verification endpoints, production service-only routes, full internal TLS and the IAM cookie-path cutover remain later P9.2 tasks.

ShareWise continues to own credential semantics and issuance. The deployment platform supplies keys, certificates, trust anchors, URLs and network configuration; it is not an application credential authority. Extend the existing explicitly configured, issuer-qualified `JwtCredentialProfile` and `JwtSignatureService` architecture, preserving the distinction between verified evidence, contextual admission, semantic interpretation and business authorization.

| Evidence category | Subject | Verification strategy |
| --- | --- | --- |
| IAM primary | User and session | Certificate-backed signing-key trust and existing primary profile semantics |
| Group subordinate attestation | Authority-owned facts bound to admitted user/session | Certificate-backed signing-key trust and existing subordinate profile semantics |
| Service Credential (Service JWT) | Logical Service Principal and certified deployment identity | Distinct application-managed service profile and certificate-backed signing-key trust |

The Service Principal is an additional independent identity dimension in the operation's `AuthorizationContext`, not a synthetic IAM user or session. A semantic `ServicePrincipalContext` exposes verified service identity/provenance where needed. Existing `IdentityContext` and `GroupAuthorizationContext` continue to interpret admitted user credentials through their authority-owned client libraries. The profile is trusted local configuration, not a token-selected policy; retain explicit issuer, type, audience, algorithm, maximum lifetime, skew and size limits. Service profiles have distinct subject/claim rules, with no implicit primary/subordinate session binding. Shared candidate construction and correlation enforce admission before publishing the immutable operation snapshot.

### Certificate-backed JWT trust

Use ES256 JWTs signed by application-owned deployment and purpose-specific keys for all three credential categories; Service JWTs are short-lived and destination-audience-restricted. The protected JWS `x5c` header carries a bounded leaf-first certificate chain (RFC 7515). Configure a deployment-local Credential Signing CA and expected certified signer purpose and identity per trusted profile rather than individual verification keys. Independently issued IAM, Group and Service certificates establish distinct signing authorities; the Service JWT issuer and deployment subject both bind to the certified identity, while IAM and Group user subjects retain their existing meaning. Use PKIX path validation against the configured anchor, current certificate validity, appropriate signing key usage/purpose and strict identity-to-issuer/subject binding, then verify the JWS signature and claims. A CA-certified leaf is not itself a permission. Issuer/type/profile selection must remain trusted and mutually exclusive; certificates for transport or other principals cannot sign accepted Service Credentials for Finance or IAM. Reject arbitrary embedded keys, remote key URLs, untrusted chains, unsupported algorithms, oversized chains and malformed/ambiguous identities. The signature/evidence boundary must convey or enforce certified identity, not return claims detached from signer identity. The [P9.2b1/b4 specification](../tasks/p9.2b1-b4-credential-infrastructure/specification.md) defines the common signer identity and purpose encoding, profile/header rules, lifetime and transport budgets, and the replacement of configured IAM/Group verification keys. Bound credential validity by certificate validity; no cache may extend acceptance beyond either.

### Direct and delegated admission

Support the existing bearer and supplementary attestation sources, plus an explicitly delegated primary credential source. Forward the original admitted IAM compact credential opaquely. Admission records the optional authenticated intermediary in claim origins separately from issuance provenance and publishes a distinct operation-scoped credential-material dictionary, addressable by issuer/profile/credential ID or claim origin. Only the outbound transport needs the raw bearer material; it is never an ordinary claim. Multi-hop delegation is deferred. The destination independently verifies that credential against its IAM profile at new admission time, including expiry. No service may construct user proof from a user/session ID, re-sign upstream claims or broaden the admitted identity. Supplementary attestations bind to the admitted user/session as before. Service credentials establish the authenticated intermediary, not the user being represented.

| Bearer | Delegated primary header | Admission mode |
| --- | --- | --- |
| Valid IAM primary | Absent | Direct user |
| Valid IAM primary | Present | Reject ambiguous sources |
| Valid Service JWT | Valid IAM primary | Service + delegated user, only for permitted capability |
| Valid Service JWT | Absent | Service-only, only for permitted capability |
| Invalid/absent bearer | Supplied delegated primary | Reject; no fallback or header-only admission |
| Absent bearer | Absent | Anonymous only where otherwise permitted |

Invalid supplied credentials, duplicates/ambiguous sources or mismatched bindings fail admission. Do not globally enable delegation for refresh/logout, credential issuance, account or financial mutation endpoints merely by installing a new credential provider. Endpoint policy determines accepted modes and Service Principals; normal browser and challenge-driven supplementary credential recovery stay unchanged. Transport proxies forward admitted credential material unmodified and never log secrets. For required remote checks, an expired delegated token or an invalid/unavailable remote result cannot create fresh eligibility or be translated into a browser challenge/replay of an uncertain mutation.

### Remote authority capabilities

| Existing port | REST capability (POST) | Direct user | Delegated service |
| --- | --- | --- | --- |
| `IdentityPort.verifyCurrent()` | `/api/iam/v1/domain-principal/verify` | Own current user/session eligibility | Groups |
| `GroupAuthorizationPort.verifyCurrent(groupId)` | `/api/groups/v1/domain-principal/verify` | Own current membership/role | Finance |

Use the existing domain-principal convention and a typed kind/scope request (membership scoped by group ID; IAM identity has no group scope). The authenticated subject comes exclusively from admitted primary evidence, not request-supplied identity. The success DTOs preserve `VerifiedIdentity` (user, session, checked instant) and `VerifiedGroupMembership` (user, group, role, verified instant); clients correlate the response to the request and admitted identity, and reject malformed/mismatched success. Existing denial versus unavailable result semantics remain intact. This is current authority-state verification, not token introspection, issuance or a lease; Group verification does not add an IAM freshness lookup. Both direct user and authorized delegated calls dispatch the same application operation. Public reachability is permitted because verification is self-scoped and authenticated; preserve non-disclosing resource errors and do not expose additional sensitive metadata or arbitrary-subject lookup. The private-only proposal in the earlier security design is superseded for these two verification capabilities. Finance technical projection ingress remains private and service-only; public ingress excludes it and infrastructure management endpoints, with no public backend bypass. Application admission independently enforces this policy.

Preserve existing freshness triggers: Groups consults IAM after a definite missing caller projection on applicable writes; Finance consults Group authority for archive. Remote calls occur outside consumer transactions, use dependency-specific bulkheads and Circuit Breakers, and map authoritative denial separately from unavailability, including invalid responses and transport failures. Fail closed where a current decision is required. The [combined P9.2b2/b3 specification](../tasks/p9.2b2-b3-remote-authority/specification.md) owns the composed inter-service HTTP facility: each network attempt has a cancellable response timeout covering complete bounded body consumption, excluding local preparation, with a fresh timeout for each permitted retry. Use finite classified transient retries only for explicitly replay-safe operations and account failures at the attempt level; no shared end-to-end call-time budget. Authority-owned provider operations do not resolve their own topology-selectable consumer ports. Never automatically replay uncertain financial commands. No new central authorization dependency or speculative synchronous verification per request.

## Deployment-local PKI and encrypted transport

The preferred P9 deployment uses cert-manager's built-in SelfSigned/CA issuers, subject to P9.1c feasibility. Two separate trust roots isolate Transport TLS and Credential Signing (IAM, Group attestation and Service JWTs). Each deployment receives independent purpose-specific key material; replicas of the same deployment may share its credentials, while distinct Finance shards receive independent keys. The logical Service Principal identifies the authorized service type, the certified deployment identity distinguishes its deployment or shard, and individual runtime replica identities are diagnostic metadata rather than credential subjects. A TLS leaf certifies the destination DNS identity; a credential signing leaf binds its authority/purpose and certified deployment identity. IAM and Group signing use distinct purpose-specific leaves under the same Credential Signing CA as Service JWTs; service capability decisions depend on the logical principal, not the deployment identity. Root CA credentials and approved issuance configuration remain privileged infrastructure, unavailable to ordinary applications and unprivileged release automation. A controller able to create arbitrary Pods or mount arbitrary Secrets is also privileged; protect Git paths, RBAC and namespace boundaries accordingly. Applications do not request arbitrary certificates or access Kubernetes APIs; disable automatic ServiceAccount token mounts where not needed.

Approved certificate declarations reconcile automatically, generate keys, renew leaves before expiry and deliver files through Secrets/volumes. CA setup is one-time; leaf renewal is unattended with effective reload or controlled restart, without routine SSH. Manage the long-lived trust roots separately from automatically renewed leaf declarations so ordinary reconciliation cannot implicitly replace a trust anchor. Keep ordinary deployments from resetting CA state. Use standard PEM file contracts, mount directories rather than stale `subPath` files and prefer Spring Boot SSL bundles/hot reload for supported servers. Verify actual reload for outbound TLS, the selected gateways, RabbitMQ and PostgreSQL; controlled restarts are acceptable if needed. JWT signers reload a validated immutable key/certificate snapshot periodically or lazily at a bounded interval. Never mix new leaf material with an old private key; reject invalid or expired material, and verify issued tokens against the matching chain. Cache certificate validation only within current trust and certificate validity. The transitional Compose deployment uses the same PEM credential contract with privileged provisioning rather than a second verification model.

Strict certificate expiry and purpose/identity checks are mandatory. Individual certificate revocation, CRLs, OCSP, online CA service and seamless root rotation are deferred. A stolen leaf key remains usable until its certificate expires or its trust anchor is withdrawn, even with short-lived JWTs. Accept that bounded risk for the MVP; choose short leaf lifetimes in the reviewed implementation and document emergency replacement of the affected root and all leaves, removal of old trust and effective reload/restart of every consumer. cert-manager CA replacement alone does not guarantee leaf reissuance; test the complete procedure. Service JWTs are regenerated by service clients; replacing Credential Signing root trust also invalidates IAM and Group JWTs chained to the old root, so browser credential recovery or fresh sign-in is required. k3d and fresh PKIX Compose use this PEM contract with no legacy raw-key fallback. The live university Compose instance stays on its existing release until the K3s replacement; playground data may move with an optional PostgreSQL dump/restore. There is no in-place raw-key-to-PKIX Compose cutover and no automatic rollback across that format boundary; signing keys, certificates and JWTs need not survive, and users reauthenticate. P9.5 end-user revocation remains a separate deferral.

Deployed application links use server-authenticated, certificate- and hostname-verified HTTPS, including edge upstreams, both Finance gateways and authority calls. Use AMQPS and certificate-verified PostgreSQL TLS for deployed broker/database connections, with distinct credentials and no plaintext fallback. Explicit isolated local development/test profiles may use plaintext where appropriate; verify TLS in integration and deployed acceptance. Public TLS remains at the approved university/edge boundary; preserve same-origin behavior, forwarded-origin trust and the IAM browser authentication contract described below. Do not forward delegated tokens outside their intended trust boundary. Gateways terminating TLS are trusted with bearer material; JWT signatures alone neither encrypt traffic nor prevent replay. Mutual TLS, service meshes and Kubernetes-issued application credentials are not required. Network policy complements application authentication rather than replacing it.

### IAM browser cookie containment

P9 changes the refresh and CSRF cookie names from `__Host-` to `__Secure-` and scopes both to `Path=/api/iam/v1/auth/`, with `Secure`, `HttpOnly`, `SameSite=Strict` and no `Domain` attribute. The browser therefore does not routinely forward IAM cookie secrets to unrelated services. Preserve exact Origin and CSRF validation, duplicate refresh-cookie rejection, expected session binding, rotation and reuse detection; reject ambiguous CSRF evidence. Issuance and deletion use matching names and paths. The cookie-contract cutover invalidates all existing refresh credentials before enabling the new deployment, through the coherent demo reset or explicit session invalidation if IAM data is retained. Users sign in again; legacy cookie names are no longer recognized and residual invalidated cookies may expire naturally. Automated browser-cookie migration is outside P9 scope. Path scope limits transmission, not cookie issuance authority. The deployment accepts residual sibling-domain cookie injection and same-origin cookie interference risks (including cold-session substitution), subject to the DNS trust assessment in P9.1c. Trust same-origin upstreams not to interfere with authentication state. Gateway cookie-header filtering is not required for P9. Verify the browser protocol and cookie scope on real ingress.

## Finance partitioning and unified ingress

Finance scales by complete financial group, never by separating Expenses, Settlements, balances or history. Every retained actor and financial version, allocation, journal entry and root belongs to exactly one authoritative shard, so all existing FKs and transaction invariants remain local. The group root lock, checked revision allocator, append-only versions and journal, exact snapshot projections, archival guard and committed read-after-write contract are unchanged. Shard-local application replicas may share that shard's database (X-scaling); different shards own independent databases (Z-scaling). A hot group remains serialized regardless of shard count.

Use hierarchical radix-16 partitioning over the canonical UUIDv7 random suffix, least-significant hexadecimal digit first. The Finance Routing Gateway owns the only mapping from logical suffix partitions to physical shard destinations. A partition can be subdivided using a further suffix digit without changing unrelated assignments. For example, suffixes `0`–`7` may map to A and `8`–`f` to B; subdividing `5` into two-digit suffixes ending in `5` changes only that logical partition. The exact initial mapping is deployment configuration, not a domain rule. Validate the map's completeness, unambiguous precedence (longest matching suffix), allowed destination identities and group-ID format; explicitly handle or reject unsupported IDs, malformed paths and unassigned routes rather than silently selecting a default shard.

The Finance Routing Gateway extracts the group ID from the group-scoped URI for both public REST and private event ingress, selects an allowlisted upstream and expected TLS identity, and preserves the accepted request path/query and admitted credential headers. The supported routing representation uses the canonical lowercase UUIDv7 and existing URI format. Reject malformed or ambiguous paths; the routing key and public/private route classification must agree with the destination application. No fuzzy matching or custom path normalization is required. Never derive arbitrary hostnames from client input, fall back to another shard or blindly replay financial writes after uncertain dispatch. Direct public access to Finance shards and technical event ingress is prohibited. Shard-local ownership assertions and a dynamic partition directory are deferred; correct map/configuration and fenced placement are therefore correctness-critical. Any later data reassignment must move complete groups under a single-writer cutover, not merely edit routing while old data is authoritative.

P9.6a and P9.6b refine requirements and implementation together using the Twin Peaks Model as needed. Stock Nginx, another lightweight proxy or a custom stateless routing application are candidates, not mandated technologies. Individual shards may be unavailable; healthy shards must continue processing REST and event traffic under sustained mixed load, and failed deliveries remain recoverable. The Messaging Gateway must remain unaware of shard assignments; a gateway-wide resilience policy must not turn a shard-local failure into a global outage. Choose resilience mechanisms and their placement to preserve these contracts, minimize routing overhead and support evolving partition rules and traffic patterns. The task designs justify the choice with maintainability and measured performance evidence.

The Messaging Gateway consumes the logical Finance subscription and forwards typed, versioned Group facts to Finance's private group-scoped HTTP projection operations. During the broker-backed modulith it targets that host; after extraction it targets the Finance Routing Gateway, which may initially route all groups to one shard. The final path is:

```mermaid
sequenceDiagram
    participant B as RabbitMQ
    participant M as Finance Messaging Gateway
    participant R as Finance Routing Gateway
    participant F as Finance shard
    B->>M: Deliver original Group fact
    M->>R: Private HTTPS + Service JWT + fact
    R->>F: Route by group ID, preserve credential
    F->>F: Apply Finance projection operation
    F-->>R: Committed / idempotent success
    R-->>M: Correlated success
    M-->>B: Acknowledge
```

Finance owns the projection ingress adapter and business application operation; the gateway owns translation and delivery policy. Define typed routes and outcome DTOs jointly (candidate prefix `/api/finance/v1/groups/{groupId}/internal/events/`); reject URI/payload group mismatch, unsupported versions or malformed evidence. Only the authenticated Messaging Gateway may invoke this service-only capability. It cannot issue domain credentials or assert user identity. Extend the existing exhaustive Finance route authorization inventory to classify every handler by its approved admission policy, including technical routes; reject unclassified routes and verify both directions of cross-policy denial without committed effects. Keep event IDs and upstream revisions intact and require explicit success correlated to the submitted fact for acknowledgment, including revision-based no-ops. A transport failure after a possible commit reuses the same fact via the durable recovery path. Authentication/configuration failures remain recoverable and observable. Neither the gateway nor RabbitMQ knows partition assignments. P9.6c validates placement using a fresh coherent seed/reset by default; optional offline transfer follows the cutover rules above.

## Deployment platform and GitOps

Use K3s as the preferred single-host deployment platform, subject to the narrow P9.1c **production** feasibility gate (university VM, Flux, cert-manager). Local development uses k3d with Traefik as the public ingress; that local gate is separate and does not accept the university host. Keep the application vendor-independent: OCI images consume standard configuration, DNS/URLs, PEM files, HTTPS, AMQP and PostgreSQL. No Kubernetes API clients, ServiceAccount application credentials, Kubernetes-specific business decisions or service-mesh-dependent security guarantees. Compose remains the university host deployment and rehearsal path, not a second equally elaborate production platform and not the supported local developer environment.

Prefer K3s defaults (containerd, CoreDNS, Flannel, embedded SQLite, local storage, NetworkPolicy controller, metrics server, packaged Traefik and ServiceLB) unless host compatibility or security requires an explicit exception. Preserve the university ingress boundary; do not expose ports, backend namespaces, broker, databases or management interfaces unintentionally. Validate actual upstream TLS chain/hostname checking, restricted network paths, forwarded origin handling and external access behavior before replacing the existing edge. Traefik can serve public API namespace routing; Finance partitioning remains a separate routing responsibility. A platform-specific deployment choice does not modify the public REST contract.

| Deployment responsibility | Preferred realization |
| --- | --- |
| Stateless hosts, gateways and frontend | Deployments and internal ClusterIP Services |
| Service-owned PostgreSQL instances and RabbitMQ | Separate single-instance StatefulSets with persistent volumes, independent from application replicas |
| Certificates | cert-manager Certificate resources and separate local CA issuers |
| Configuration / secrets | ConfigMaps and mounted Secrets; protect Secrets at rest and in RBAC; SOPS/age if useful for approved declarative ordinary secrets |
| Desired state | Flux pull-based GitOps and Kustomize, digest-pinned images |
| Public ingress | Packaged Traefik where compatible; preserve approved university proxy/tunnel boundary |
| Isolation | NetworkPolicies and restricted infrastructure/administrative access |
| Diagnostics | Prometheus/Grafana and bounded service/infrastructure metrics |

P9.1c verifies the target host's actual CPU, memory, storage, permissions, firewall/ports, outbound GitLab/registry/proxy connectivity and persistent volumes. Establish the intended public hostname and assess whether untrusted HTTPS hosts can issue domain-scoped cookies for it through an eligible shared parent domain. Record the DNS trust assumption; if the namespace permits untrusted cookie issuers, revisit the containment decision or explicitly accept the residual risk at P9.0. Demonstrate two communicating test workloads, certificate provisioning and effective renewal, verified HTTPS, Flux-triggered deployment without routine SSH and a basic restart/recovery path. Record measured overhead and a resource budget for the complete system. This is a feasibility gate, not a general Kubernetes evaluation. If K3s is blocked, return the deployment decision to P9.0 with evidence and a bounded alternative; do not build competing production platforms speculatively.

### Release and reconciliation contract

Extend the existing GitLab CI and release descriptor workflow to build, test and publish all application-owned images as one validated release set per source revision. Independent deployability does not require independent builds, release versions or release pipelines. A release references immutable image digests, including the shared Finance image across shards. The separate infrastructure repository owns Kustomize manifests, topology and approved image references. Promote a complete validated release set through a manually reviewed infrastructure merge request; Flux pulls and reconciles the approved revision without per-release SSH or manual host intervention. Application CI needs no write access to the infrastructure repository; ordinary Flux reconciliation needs read access. Automated cross-repository MR creation, direct unattended promotion, independent image automation and a staging environment are optional extensions outside the initial workflow.

Use readiness checks and dependency ordering for controllers, trust/configuration, databases/broker, applications and ingress. Provision and verify the expected broker topology before starting or re-enabling affected publishers, including during bootstrap, reset and relevant topology changes. Applications must still tolerate unavailable dependencies. Reconciliation is not a distributed transaction. Incompatible migrations or coordinated protocol changes need reviewed release ordering and may use downtime. Git revert alone does not roll back business data or a committed migration. Preserve database/broker volumes, key material and trust through ordinary deploys; prevent implicit destructive pruning/reset or shard-placement changes. Document bootstrap, failed rollout diagnosis, restart, compatible release rollback and emergency trust-root replacement. Preserve relevant P2.6 safety guarantees without necessarily retaining the old scripts. Keep administrative access and CA/secret authority distinct from application CI; sensitive material is never committed unencrypted or logged. Database backup/restore procedures are not required.

| Source of truth | Owner |
| --- | --- |
| Desired topology and approved identity/certificate declarations | Protected infrastructure repository |
| Release image set | CI-validated digest-pinned release descriptor |
| Partition assignments | Finance Routing Gateway configuration within desired state; no duplicate routing algorithm in CD |
| Private credentials and CA state | Privileged deployment-local secret storage and provisioning |
| Runtime readiness/deployment state | Reconciler and observed service health |

## Resilience, observability and performance

Provide common technical resilience configuration and adapters while keeping policies dependency-specific. Remote authority reads have bounded per-attempt network-response timeouts, bulkheads, finite replay-safe retries, dependency-specific Circuit Breakers and typed unavailable outcomes; outbox publication and projection delivery recover durably; ordinary financial commands are not blindly retried. Select suitable failure isolation for Finance routing and delivery in P9.6a/b. Metrics expose operation results and communication failures, without leaking identity or credentials. Prefer Actuator/Micrometer and established exporters for HTTP/authority latency, timeouts, retry and applicable resilience state, outstanding publication count/age, RabbitMQ depth/redelivery/dead letters, per-shard requests/errors, PostgreSQL connection/lock contention and CPU/memory utilization. Labels are bounded (service, shard, operation/outcome), never individual group/user/event IDs. Restrict management and dashboard access. Centralized logging/tracing and generalized P8 hardening remain deferred.

[P9.1a](../tasks/p9.1a-modulith-reference/specification.md) supplies rerunnable named workloads against the reference modulith. The same scenario definitions and seeds drive the final E2E performance evaluation, and each comparison reruns those scenarios on the host being measured. Stored timings from another machine are not a baseline. The workload measures real financial writes, balance and history reads, and the cross-context calls required to establish that finance state, through actual ingress. Setup performs those cross-context calls; the measured window is the finance mix. P9.1a records client-observable latency, throughput and errors. P9.4e adds CPU, memory, lock contention and resource-limit interpretation when comparing extracted, replicated and sharded topologies. Correctness checks stay separate from throughput goals.

| Experiment | Question |
| --- | --- |
| Reference modulith | What is the reference behavior and performance? |
| Extracted single-instance Finance | What overhead does distribution introduce? |
| X-scaled Finance, multiple replicas with one database | Does application replication improve aggregate processing? |
| Z-scaled Finance, at least two shards with separate databases | Does group-wise data partitioning improve independent-group throughput? |
| Hot-group control | Does group-local serialization remain the limit? |
| One shard unavailable and recovered | Do healthy shards continue, and does queued work recover? |

Every run records the topology or image revision, launcher, workload and seed, concurrency, duration and warmup, error and timeout rate, throughput and latency percentiles. P9.4e also records resource limits, CPU and memory, lock contention and how the workload distributed requests across groups. Distinguish fixed-total-resource comparisons from adding resources; explain bottlenecks and confounding factors rather than require a predetermined speedup. Single-host experiments establish logical isolation and scaling behavior, not multi-host availability. Performance testing uses a repeatable harness, not a manually assembled demonstration. P9.1a specifies the ingress client and named scenarios. Resource sampling for scaled experiments remains a P9.4e choice and stays outside the application process.

## Cross-team handoffs and shared acceptance

The backlog schedules work against this contract. Agree interfaces and fixtures early; development against fixtures does not substitute for real provider acceptance. P9.0 review owns changes to these shared contracts.

| Boundary | Owner → consumer | Shared deliverable |
| --- | --- | --- |
| Composition | P9.1b → all backend lanes | Reactor, authority client libraries, local/remote adapter selection, independent hosts and build/test boundaries |
| Publication | P9.3a → P9.3b/c, P9.6b, P9.2a | Versioned facts, producer outbox, broker resources and confirmation/retry contract |
| Service admission | P9.2b1 → P9.2b2/b3, P9.3c, P9.6b | Explicit service profile, certified identity, delegation and capability admission |
| PKI/transport | P9.2b4/b5 → hosts, gateways, deployment | Certificate identities/purposes, trust and mounted-file contracts, verified TLS and unattended renewal |
| Authority | P9.2b2/b3 → Groups/Finance extraction | Direct/delegated verify DTOs, client adapters, typed failure and resilience |
| Projection | P9.3c → P9.6b | Private Finance ingress, correlation and transaction outcomes; gateway introduced before extraction |
| Persistence | P9.2a → P9.2c1/c2/c3, P9.6c | Fresh schema baselines, roles, producer-local registries, metadata and coherent reset |
| Routing | P9.6a → P9.6b/c, P9.4a | Unified URI routing, private exposure and authoritative partition map |
| Platform | P9.1c → P9.2b4/b5, P9.4a/b | Feasibility evidence, ingress and lifecycle constraints; deployment/CI and GitOps share one release contract |
| Diagnostics/evidence | P9.4c + P9.1a → P9.4d/e | P9.1a workload definition and client-observable measurements; P9.4c metrics; P9.4e reruns the workload on the comparison host and records resource and lock evidence |

### Shared integration scenarios

These are required evidence, not executed tests. Use Unit for policy and codecs, real PostgreSQL Integration/E2E for database/transaction guarantees, real RabbitMQ and HTTPS for transport/recovery, and real deployed ingress/browser for final conformance. Task-level specifications define concrete fixtures and assertions.

| Scenario | Required evidence |
| --- | --- |
| Composition and portability | Modular dependency rules, independent artifacts/hosts and no authority implementation dependency in clients; equivalent application security outside Kubernetes; no platform-specific application API dependency. |
| Persistence / transition | New databases reproduce accepted schema, role privileges, generated metadata and constraints; source writer/listeners retired, coherent reset removes old messages/projections, independent container restart preserves volumes; optional migration preserves all selected state. |
| Publication | Producer rollback emits nothing; broker outage, nack, unroutable/uncertain confirm, concurrent relays and restart preserve durable intent; only confirmed durable routing completes it. Verify expected subscription topology before enabling publication, including a missing intended binding while another matching queue exists. Reject unauthorized broker publication, consumption or topology changes. |
| Consumer / recovery | Duplicate/reordered facts, membership before activation and removal before addition preserve projections; non-newer actor revisions abstain successfully. Producer E2E evidence establishes distinct committed membership revisions and matching facts. Lost response after commit safely redelivers; delayed retries and recoverable dead-letter transfer preserve outstanding obligations without automatic abandonment. Healthy shard deliveries progress during another shard's outage. |
| Credential security | Distinct profiles, untrusted/wrong-purpose/expired certs, signer/issuer/subject mismatch, wrong audience, malformed/oversized chain, missing or ambiguous delegated evidence and unauthorized capabilities reject. Valid independent Finance deployment certificates work without per-key consumer configuration; existing IAM/Group user, session and attestation semantics remain unchanged under certificate-backed signing and verification. |
| Authority | Direct self-scoped and permitted delegated verification return correlated current observations; non-disclosing denial, expired delegated JWT and unavailable/invalid remote response fail closed; no remote authority call holds consumer transaction open; local-miss and archival freshness preserved. |
| Exposure and TLS | Verified destination chain and hostname on deployed internal paths, no plaintext fallback or direct public backend bypass; private Finance projection and management ingress blocked publicly and by unauthorized credentials. Exhaustive Finance route policy coverage rejects both cross-policy directions without writes. Public verification remains self-scoped; real browser cookie scope, issuance/deletion and CSRF/session protections match the IAM contract. The cutover invalidates pre-transition refresh credentials; legacy browser-cookie cleanup is not required. |
| Provisioning | Approved separate-purpose certificates issued and renewed automatically; new signing key effective without changing consumer keysets; reload/restart works without SSH; root-replacement recovery removes old trust and leaves ordinary data untouched; normal GitOps does not regenerate CA or erase state. |
| Sharding | Complete nonoverlapping suffix map and subdivision behavior, same shard for REST and events, canonical path interpretation, malformed/ambiguous/unassigned paths reject, no cross-shard fallback; fresh seed or approved transfer places whole groups exactly once. Concurrency, immutable history, revision ordering and balances remain local and exact; sustained mixed traffic demonstrates healthy-shard progress during a shard outage. |
| Feature parity | Real browser journeys for implemented IAM/Group/Finance features, challenge-driven credentials, former-member repayment, lifecycle/archive and historical views; fresh reads after correlated commit see that commit or later state, with no resurrection of removed records; uncertain writes are not blindly replayed. |
| GitOps / recovery | A reviewed infrastructure MR promotes the complete validated digest-pinned release set; Flux reconciles without per-release SSH, readiness/failure visible, application CI cannot modify infrastructure configuration, private material protected and volumes survive ordinary rollout/restart. Compatible rollback and explicit destructive reset are distinct operations. |
| Performance | Named P9.1a scenarios, rerun on the comparison host, for the reference modulith and for extracted, X-scaled and Z-scaled topologies, including a hot-group control. Client-observable throughput, latency and errors, plus P9.4e's resource and lock measurements. No required speedup and no multi-host HA claim. |

## Explicit non-goals

No additional business features, File/Notification contexts, full P8 operational platform, multi-datasource modulith, mandatory historical-data migration, online CDC or automatic resharding, distributed transactions or partition consensus, shared trust database, online CA/CRL/OCSP, mandatory mTLS/service mesh, Kubernetes-issued application identity, multi-node HA, database/broker operators, distributed storage, custom orchestration/reconciliation framework or independent service release ecosystem, backup/restore tooling, mandatory staging or automated release promotion. Use established infrastructure and minimal documented procedures. The existing user/session revocation enhancement P9.5 remains deferred.
