# P5.1b/c - Settlement mutations and revision-aware queries

**Status:** Maintainer-approved; implementation proceeds under the autonomous plan. **Scope:** [P5.1b/c](../backlog.md#phase-5---settlements-and-financial-lifecycle-vertical-slice), delivered together. **Plan:** [Implementation plan](plan.md).

The binding contracts are the [Phase 5 foundation](../../integration/phase-5-foundation.md), [Phase 4 foundation](../../integration/phase-4-foundation.md), [Phase 3 foundation](../../integration/phase-3-foundation.md) and [distributed authorization architecture](../../../architecture/distributed-authorization.md). This specification defines their Settlement provider and the consolidation of the existing monetary mutation workflow. A Settlement records a reported external transfer between two retained FinancialActors; it neither executes nor confirms a payment, matches debts, nor limits payment by balance.

## Starting point and boundaries

P5.1a supplies the Settlement schema, constraints, append-only grants and committed jOOQ metadata. P3 supplies root locking, actor replication, checked revision allocation and exact accounting types. P4.1b/P4.2 supply the single history writer and Expense mutation protocol. P4.3a supplies revision-aware Expense and actor reads, P5 Expense DTOs, snapshot and effective-version selection, exact provenance, the general journal and specialized Expense history. Its journal deliberately fails on a Settlement subject. P5.4 consumes the approved P5 shapes against fixtures.

P5.1b owns the consolidation of `ExpenseMutationProtocol`, migration of its three Expense consumers, Settlement-specific rules and the typed append extension. P5.1c owns Settlement projections and the Settlement variant of the existing journal. No second revision allocator, writer, read engine or Expense DTO migration is required. The branch is released only with both providers present. Balances (P4.3b/P5.2), lifecycle mutations (P5.3), frontend changes and Finance-wide authorization acceptance (P4.5/P5.4d) remain separate. The complete MVP also requires the settlement-aware balance provider and compatible frontend; reverting to an Expense-only journal or balance provider after Settlement records exist is not a data-preserving operational rollback.

No schema migration, generated-source change, new dependency or public cross-module API is expected. Shared contract changes require the applicable foundation review. Work remains within Finance's private application and adapter boundaries, consuming only published IAM/Group capabilities.

## Design decisions

### D1 - Authorization follows the operation

P2.5 already supplies verified ingress, `IdentityContext`, `GroupAuthorizationContext` and the shared challenge protocol. Monetary mutations require scoped member evidence and an active local actor who is entitled to the specific change. Reads require scoped member evidence but no local actor. A retained actor is not evidence of organizational membership; an attestation is not a substitute for the asynchronously replicated actor. Neither ordinary operation calls synchronous IAM/Group verification or provisions an actor. A valid attestation may outlive removal until expiry; a caught-up inactive projection prevents monetary mutation but is not a read denial.

The operation selects its required authorization capability explicitly, including through a meaningful shared monetary workflow. Do not introduce a forwarding `FinanceAdmission` facade. P4.5 is a parallel integration workstream, not a blocking code prerequisite: coordinate common failures and HTTP mappings, route inventory and live acceptance with its owner. P5.3 retains responsibility for administrator-only lifecycle policy and authoritative archive verification outside the Finance segment. Preserve primary credential and attestation distinctions at ingress; use the existing `group-membership` requirement and `path_affine` challenge, without exposing Finance state before admission.

### D2 - One monetary mutation workflow

Evolve the existing operation-scoped `ExpenseMutationProtocol` into a Finance-private, subject-neutral monetary mutation mechanism. It directly requires member evidence, resolves the verified caller, evaluates semantic input validation, executes a single caller-owned write segment and locks the existing root. It establishes readiness and invokes a subject-specific decision under the lock. Only acceptance allocates one revision, constructs a typed change at that revision, appends through `FinancialHistoryStore` with the verified caller as author, and returns a committed coordinate after physical commit. Preserve the existing separation of `Rule<I>` and `PendingChange` (decision before allocation, construction after allocation). Keep the common mechanism free of Expense/Settlement-specific dependencies and avoid a generic command framework.

```mermaid
flowchart TD
    A[Expense or Settlement operation] --> B[Scoped member evidence and caller identity]
    B --> C[Validate input]
    C --> D[One write segment: lock root and check readiness]
    D --> E[Subject decision: lifecycle, actor facts, entity authority, revision]
    E -->|Reject| F[Roll back without advancing]
    E -->|Accept pending change| G[Advance revision once]
    G --> H[Construct typed version and append through shared history store]
    H --> I[Physical commit]
    I --> J[Return committed group, key and revision]
```

Lifecycle and subject authority remain explicit in the consuming operations or cohesive subject helpers: Expense requires open state, original payer and its established participant policy; Settlement permits open or closed and either party. The common locked context conveys the ready root and verified caller, not an assertion that the caller or any participant is already active. The subject decision establishes the relevant actor facts using narrow queries and common pure eligibility checks. Do not generalize `lockOpenGroup()`, `editableVersion()` or the payer-author assertion into universal rules. Retain the Expense payer invariant and check Settlement authorship against either party before append. Unexpected failures propagate, including failures during construction, persistence or commit; do not convert uncertain completion to a typed rejection or retry.

P5.3 may reuse relevant primitives later but need not conform to the monetary template: lifecycle commands compare group-head revisions, update root state and may require different external authorization and locked balance checks.

### D3 - Failure composition and precedence

Use the existing `Result` infrastructure and a small shared typed monetary failure contract for admission, validation, root readiness and actor eligibility. The default design is a sealed monetary failure root with shared variants and typed Expense/Settlement-specific variants, used directly as the shared workflow result error type. A narrower subject-specific result composition is acceptable if Java's sealed-type/`Result` constraints allow it without unchecked casts, reflective dispatch, factory-per-failure or conversion chains. This favors an exhaustive common mapping over unnecessary error-type plumbing; keep subject decisions responsible for producing only their own and common variants. Keep Expense and Settlement lifecycle, entity not-found, authority and revision conflicts subject-specific. `FinanceProblems` owns shared transport mapping; monetary failure mapping remains exhaustive (one common dispatch with subject mappings where useful), and the same Settlement not-found mapping serves queries and writes. The exact internal signatures are implementation choices within these constraints. Read-side failure types need not be migrated merely for symmetry. Preserve all existing Expense typed meanings, observable wire codes and precedence, including validation and participant eligibility. Any change to those semantics requires review.

The proposed Settlement order below is a decision for specification approval, including overlapping rejection conditions. HTTP ingress and structural decoding follow [P4.2 failure ordering](../p4.2-expense-mutations/specification.md#failures): invalid credentials at ingress, malformed JSON/wrong token types/unknown properties and invalid path identifiers through existing structural validation, then semantic membership and command validation. The ordering below describes a decoded application command; no protected persistence access before admission.

| Order | Predicate | Expected failure |
| --- | --- | --- |
| 1 | Scoped membership | Existing admission/challenge outcome |
| 2 | Valid input: canonical IDs, positive bounded amount, distinct parties for creation, positive expected entity revision for edits | `400 validation_failed` with field errors |
| 3 | Locked root exists and is activated | `409 finance_group_not_ready` |
| 4 | Root not archived | `409 finance_group_archived` |
| 5 | Caller actor exists, then is active | `409 finance_actor_not_ready`, then `409 finance_actor_inactive` |
| 6a | Create: caller is one of the proposed parties, then other party exists in this group | `403 finance_settlement_party_required`, then `409 finance_actor_not_ready` |
| 6b | Correct/remove: latest version exists and is live, then caller is a party, then expected revision equals that version | `404 finance_settlement_not_found`, `403 finance_settlement_party_required`, `409 finance_settlement_version_conflict` in that order |

An unknown/wrong-group counterparty uses the existing actor-not-ready code (not a new code or a claim that the actor exists in another group). An inactive retained counterparty is eligible. A tombstone is not found regardless of supplied revision, and an unrelated caller learns no version information from a conflict. An admin who is not a party has no override. Preserve missing vs invalid primary credentials and the shared attestation protocol; domain 403/404 does not by itself mean loss of workspace admission.

### D4 - Locked relational facts and single history writer

All mutable Finance facts used to decide a change are read in the caller's write segment after acquiring the group root lock, with fresh statements under `READ COMMITTED`. Creation reads caller and counterparty state in a single narrow set-based projection (`FinancialActorStore.findStates`); evaluate failures in D3 order even when both facts are returned at once. Correction/removal read caller state and the latest complete version (including its deletion flag). Its composite actor foreign keys establish the existence of the parties, so do not query the counterparty again. Do not move local eligibility to an external preflight. For Expense creation, investigate fetching required participant and caller states together; for correction reuse the known caller state, query only newly required actors and preserve the existing failure order (missing before inactive among required participants). Retain full actor lookup for replication where membership revision is relevant.

Introduce immutable `SettlementVersion` (group, logical key, positive revision, distinct sender/recipient, positive bounded `ExpenseAmount`, deletion flag) and `SettlementChange` with the kind/tombstone invariant in the sealed `FinancialChange` hierarchy. Reuse existing bounded constituent and revision types, not new monetary representations. `FinancialHistoryStore.latestSettlementVersion` returns the latest version including tombstones, in one statement without locking; called under the already held root lock. Extend `append(advanced, actorId, change)` and its existing jOOQ adapter's exhaustive dispatch to persist the complete version and one exact ChangeRecord. Store methods require the caller's active segment; they never allocate revisions, commit, start independent segments or retry.

Preserve P4.1b's independent append guard: coordinate agrees with the advanced snapshot and persisted root head; CREATE requires unused key, UPDATE/DELETE a latest live version older than the allocated revision. The journal PK rejects a duplicate group coordinate across subjects. Share the lifecycle check and preferably project the latest revision/deletion facts together rather than separate scalar probes; do not remove the guard because the application already performed a lookup. Preserve exception translation and pre-write guard behavior. No generic CRUD repository, generated jOOQ types outside adapters or unnecessary actor existence checks. Parties stay immutable by construction in business operations; never rewrite history or resurrect a key.

Expected successful Settlement paths target six application SQL statements for creation and seven for correction/removal: root lock, actor state projection, optional latest version, allocation, independent guard, version insert, journal insert. These are source-derived targets excluding transaction/ingress infrastructure, not measured results or hard caps. Capture actual statements for both subjects, explain deviations and avoid N+1 or unnecessary repeated actor facts. Keep correctness-critical statement boundaries even if that costs a round trip.

### D5 - One snapshot and effective-state foundation

Reuse `FinancialReadProtocol`, `FinancialReadStore`, `SnapshotQuery`, `ChangeProvenance` and `ActorSets` from P4.3a. Each read port invocation executes exactly one SQL statement under `READ COMMITTED`, without a write lock. It returns root/readiness facts, the head and the resolved projection; the application decides readiness, bound validity, then operation-specific not-found. No actor admission prerequisite or separate projection fetch. Preserve P4.3a's exception semantics for corrupt data. Optional `maxRevision` resolves to the current head when absent; explicit zero is valid, future bounds reject, lifecycle is the state at the resolved revision, and actor activity is current even for historical reads.

Extend `EffectiveVersions` using typed relational building blocks so Expense and Settlement share the latest-per-key predicate at a bound before filtering tombstones. Keep thin typed entry points if useful; no parallel algorithms or application materialization. The resulting predicate is available to P5.2 inside its own balance statement without mapping entity DTOs. The candidate and later-version probe must correlate group and key, respect the same bound, and include deleted later rows in the probe. Do not join effective Expenses and Settlements to each other. Do not introduce an index without measured evidence and separate schema review.

Settlement list and detail select the exact effective version, joining its exact ChangeRecord for author, timestamp and revision. List orders by descending version revision. Detail returns typed not-found for absent/deleted/wrong-group keys or a bound before creation. Actor refs are the deduplicated referenced parties, selected change authors and caller if replicated, with current status and existing canonical order. Empty lists and a reader without a replicated actor are valid. No profile lookup or role data in these projections. One statement observes all facts including actor status, root lifecycle and provenance; multiple unbounded requests may observe different committed heads.

### D6 - One polymorphic journal

Extend P4.3a's sealed `JournalEntry`, `JournalQuery`, store and exhaustive response mapper, replacing the intentional Settlement failure branch. Join Settlement by the exact journal FK `(group_id, settlement_key, revision)`, including deletion versions. A missing or contradictory referenced payload is an unexpected contract failure, not an omitted entry. Preserve Expense/group mapping and the complete group-prefix invariant (every revision descending from resolved coordinate to one; empty at zero). The Settlement history operation adds a database-side subject and key restriction to the same query. Restricted histories may be nonconsecutive; they return the resolved group coordinate/state, not the latest matching entry's revision. No entry at/before bound yields typed Settlement not-found, including before creation and wrong-group keys. History remains available at/after removal; effective detail does not. No separate journal engine, per-entry lookups, exact-version endpoint or allocation payload extension.

## Requirements and API

The following requirements define the provider obligations; D1-D6 establish the implementation constraints and decisions. All routes are relative to `G = /api/finance/v1/groups/{groupId}` and use the existing operation dispatcher, verified credential ingress and non-cacheable responses.

| ID | Operation | Input | Success |
| --- | --- | --- | --- |
| ST-W01 | `POST G/settlements` | `senderId`, `recipientId`, `amountMinor` | 201 `SettlementMutationResult` |
| ST-W02 | `PUT G/settlements/{settlementKey}` | `amountMinor`, `expectedRevision` | 200 `SettlementMutationResult` |
| ST-W03 | `DELETE G/settlements/{settlementKey}` | Required `expectedRevision` query | 200 `SettlementMutationResult` |
| ST-R01 | `GET G/settlements` | Optional `maxRevision` | 200 `SettlementList` |
| ST-R02 | `GET G/settlements/{settlementKey}` | Optional `maxRevision` | 200 `SettlementDetail` |
| ST-R03 | `GET G/settlements/{settlementKey}/history` | Optional `maxRevision` | 200 `JournalView` |
| ST-R04 | `GET G/history` | Optional `maxRevision` | 200 `JournalView` with all three variants |

Use the exact [P5 DTOs and error mappings](../../integration/phase-5-foundation.md#rest-and-frontend-handoffs), P4 codecs and frontend fixtures. UUIDs retain canonical spelling; revisions are 16-character lowercase hexadecimal signed-int8 tokens (positive entity/metadata revisions, nonnegative snapshot/bound); amounts are JSON integers 1 through 2147483647 in implicit EUR cents. Preserve strict JSON decoding: reject fractional/exponent/quoted numeric tokens, duplicate or unknown properties (including attempted sender/recipient changes on correction), oversized parser tokens and repeated expected-revision/bound parameters using existing structural/field validation mappings. Out-of-range integer values are field errors, never truncated. Use existing P4.3a bound semantics. Correction accepts amount only (no party reassignment); deletion retains the latest parties and amount in a complete tombstone. Mutation acknowledgment is `{groupId,key,revision}` from this operation's committed version, not a later head. `Settlement` is `{key,senderId,recipientId,amountMinor,change}`; `change` is `{actorId,revision,createdAt}` from the exact entry with UTC timestamp, not payment/commit time. List/detail carry the existing Snapshot fields and `actors`, plus `items`/`settlement` respectively. The journal variant has top-level `ChangeMetadata`, `subject: "settlement"`, entity `kind` and `settlement: {key,senderId,recipientId,amountMinor}`; no nested version metadata. Existing Expense/group shapes remain unchanged. Coordinate fixtures with P5.4, not a dual-shape fallback.

| ID | Invariant |
| --- | --- |
| ST-I01 | D1/D3: scoped admission before protected access; active caller only for mutations; no synchronous authority calls or reconciliation. |
| ST-I02 | D2/D4: single locked transaction, one shared group revision and one exact journal entry per accepted change, immutable versions, no key reuse or balance-dependent limit. |
| ST-I03 | Expected revision compares the latest live entity, not group head; unrelated writes do not conflict. All financial writers serialize on the same root. |
| ST-I04 | Expected failure or confirmed rollback leaves head, versions and journal unchanged. Acknowledgment only after commit; uncertain commit propagates and is reconciled through authorized reads without replay. |
| ST-I05 | D5/D6: each read is one statement, exact effective selection/provenance, group-scoped isolation, complete or restricted prefixes and current actor status. |
| ST-I06 | A fresh unbounded read begun after successful acknowledgment observes that commit or a later committed snapshot; historical reads remain valid independently of prior acknowledgments. |
| ST-I07 | Existing Expense mutation/read contracts, architecture, schema/privileges and generated metadata remain valid; no release with an Expense-only journal. |

## Core test design

Use [test architecture](../../../architecture/tests.md) and [test guide](../../../development/tests.md). Unit tests cover typed decisions, validation, orchestration and HTTP mapping using scoped recording fixtures; PostgreSQL Integration tests exercise actual projections/guards and statement capture; E2E tests exercise committed state, concurrent operations, real transport and transaction outcomes. Use the existing Finance fixtures, transaction failure injection and `JooqStatementCapture` where applicable. Do not emulate PostgreSQL with another dialect. Test rejection effects and exact historical facts, not private helper structure. Seed coherent committed history or use real operations, except deliberate corruption tests; isolate fixtures at CI parallelism.

| ID | Scenario and assertion | Level |
| --- | --- | --- |
| ST-T01 | Missing/wrong-scope evidence on all six routes; direct calls deny before Finance access/segment; invalid bearer/attestation preserve shared ingress codes; no synchronous authority call. | Unit, HTTP E2E |
| ST-T02 | Canonical IDs, null/missing/invalid fields, same parties, 0/negative/max/max+1 amounts, fractional/exponent/quoted numbers, duplicate or unknown properties including attempted party changes, huge numbers, missing body, malformed or zero expected revision, repeated query parameters, invalid bounds; preserve field paths and no writes. | Unit, HTTP E2E |
| ST-T03 | Every mutation with absent/provisioning/open/closed/archived root; missing and inactive caller; each active party including recipient can create/correct/remove, inactive retained counterparty allowed, unrelated member/admin denied, unknown/wrong-group counterparties rejected. Reader without actor admitted. | Unit, IT/E2E |
| ST-T04 | Competing failures in D3; denied scope plus invalid semantic command, readiness vs lifecycle/actor, inactive caller vs missing version, unrelated caller vs stale version, tombstone vs stale token, nonparty creation vs unknown actor; unchanged Expense precedence and actor rules. | Unit, HTTP/IT |
| ST-T05 | Create, correct amount, remove retain immutable parties and old versions; exact author (sender or recipient), kind and FK, stable key, complete tombstone, transfer without expenses and overpayment permitted; no key reuse. Test guard independently for unused/live/removed keys, wrong head/coordinate, occupied cross-subject revision and kind mismatch. | Unit, IT/E2E |
| ST-T06 | Two corrections, correction vs removal, mixed Expense/Settlement writes on same group; one winner for same expected entity version, unrelated keys succeed, gapless shared revision sequence; another group independent; actor state changes serialize via root lock and fresh post-lock read. Use deterministic coordination, not sleeps. | PostgreSQL E2E |
| ST-T07 | Inject failure after revision allocation, version insert and journal work; confirm rollback of head/rows and no success; commit acknowledgment failure before/after actual commit treated as uncertain, no retry, read reconciliation. Preserve existing transaction exception semantics. | Unit, PostgreSQL E2E |
| ST-T08 | At all bounds 0..head, list/detail before creation, corrected amount, deletion/after deletion, current/unbounded and above-head; exact metadata incl timestamp at stored precision, descending list, actor refs dedup/current with inactive author/party and optional caller, no wrong-group leak. Seed lifecycle entries and assert historical state, no new lifecycle commands. | IT/E2E |
| ST-T09 | Mixed journal full prefix and restricted Expense/Settlement histories; exact payload of each old/deleted version, group variant unchanged, subject/key isolation even with same logical UUID across subjects/groups, empty general at zero, specialized not-found before creation. Gap and invalid payload fail closed. | IT/E2E |
| ST-T10 | Fresh read-after-write after each successful create/correct/remove; concurrent committed writer cannot mix head, lifecycle, version, provenance or actor facts inside a response; historical bound after later write unaffected; readers acquire no root lock. | PostgreSQL E2E |
| ST-T11 | Statement capture for successful/rejected write paths of both subjects, combined actor lookup, no redundant caller/party materialization, independent append guard; every list/detail/journal/history read exactly one statement across empty/large and failure cases. Inspect representative plans if selection changes; no N+1. | IT/E2E |
| ST-T12 | HTTP statuses, no-store, exact DTOs/UTC/revision/amount encoding, shared challenge, typed not-found/conflict/uncertain paths, actual response compatibility with P5.4 fixtures; all existing Expense/actor/journal regression tests and Modulith checks. | Unit, HTTP E2E, frontend contract regression |

A common committed fixture can drive ST-T05/08/09/10: R0 empty/open; R1 Expense create; R2 sender reports Settlement 5000; R3 Expense correction; R4 recipient corrects to 7500; R5 Settlement removal; optional later Expense or seeded lifecycle revision. At R3 the effective Settlement is R2 with original provenance; at R4 it is R4; at R5 it is absent. General journal at R5 is 5,4,3,2,1; restricted Settlement history is 5,4,2 and returns the resolved group revision even at R3 (entry 2 only). Assert old physical rows remain unchanged; current actor activity may change without advancing financial history.

## Acceptance

All requirements and tests above must pass on the integrated revision with applicable real PostgreSQL Integration/E2E, complete CI (including jOOQ freshness), API/consumer conformance and human deployment smoke/manual acceptance. Local Unit success alone does not establish database correctness. The human reviews and accepts the aggregate implementation before steady-state documentation reconciliation, then independently reviews and authorizes merge per the [workflow](../../../development/ai-development-workflow.md). P4.5/P5.4d retain Finance-wide live acceptance; this task must still prove its own real provider behavior. No task completion checkbox or release of Settlement writes before the shared journal is Settlement-aware. Full balance/lifecycle/user-journey acceptance remains the later integrated MVP gate.
