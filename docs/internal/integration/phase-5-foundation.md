# Phase 5 design handoff: Settlements and financial lifecycle

**Status:** Shared P5 target contract. The task owner approved the read-contract refinements and error mappings for independent P5.4 development; the frontend consumer implements these contracts and has mock-backed human acceptance. P3 supplies the Finance root, actor projection, accounting types and revision allocator; P4.2 supplies Expense mutations and bounded payment domains. P5.1a implements the Settlement table, journal extension and generated Finance metadata, and P4.3a implements the Expense and group parts of the read contract; P5.1b/c implements Settlement mutations and reads, extending the shared journal and monetary workflow. P4.3b and P5.2 implement the complete balance projection and API; P5.3a implements closing and reopening; P5.3b archival remains a separate task. Implementation status does not establish integrated acceptance. P5.0 cross-team coordination, compatible provider implementation and live conformance remain separate obligations. The [backlog](../tasks/backlog.md#phase-5---settlements-and-financial-lifecycle-vertical-slice) owns task boundaries, sequencing and acceptance gates; individual tasks retain their own specifications and reviews.

**Audience:** Settlement persistence/mutation/query owners, balance and lifecycle providers, and Finance workspace frontend owners. Read this with the [P3 foundation](phase-3-foundation.md), [P4 foundation](phase-4-foundation.md), [domain model](../../data-model-design.md), [transaction architecture](../../architecture/transactions.md), [persistence architecture](../../architecture/persistence.md) and [distributed authorization contract](../../architecture/distributed-authorization.md).

## Scope and provenance

P5 completes the financial vertical: recording, correcting and removing Settlement reports, settlement-aware balances, close/reopen/terminal archival, shared historical revision navigation and entity-specific Expense and Settlement history. A Settlement reports a transfer outside ShareWise between two retained FinancialActors; it neither initiates nor confirms payment and is not matched to particular expenses. Reports may overpay or reverse balances. Counterparty confirmation, automatic settlement suggestions, external contributions, debt waivers, managed actors without IAM accounts, attachments and currency management are post-MVP concerns.

| Marker | Source / authority | Used for |
| --- | --- | --- |
| **DEC** | P5.0 decisions in this handoff and backlog | Bilateral authority, immutable parties, former-member eligibility, bounded amounts, archival and history scope |
| **DOM** | [Conceptual domain model](../../data-model-design.md) | Aggregate ownership, settlement semantics, conservation, lifecycle and audit history |
| **ER** | [Authoritative yEd ERD](../../assets/er-data-model.pdf) and P5 diagram reviewed during planning | Settlement columns, keys, journal extension and monetary domains |
| **P3/P4** | [P3](phase-3-foundation.md) and [P4](phase-4-foundation.md) handoffs | Root/actor identities, exact arithmetic, shared financial revision, immutable versions, journal and REST contracts |
| **REC/PG** | Reconciliation rationale and PostgreSQL mapping below | Migration ownership, conditional constraints, shared balance/archival and API integration details |

The yEd PDF owns the visual model; the foundation supplies mandatory additional structural and business constraints intentionally omitted from the drawing. The P5 yEd export agrees with the Settlement schema and monetary domains described here. No duplicate ERD is maintained here. The original [Twin Peaks sketch](../../assets/data-model-versioned.svg) supplies provenance for Settlement (`FinancialTransfer` in that sketch), not a competing schema.

## Shared monetary storage contract

P3.3 distinguishes signed arbitrary-precision `Money` (implicit EUR cents) from bounded nonnegative constituents (`ExpenseAmount` in the current Java model). Expense totals and settlement amounts are positive; allocated shares may be zero. The same range and wire representations apply to both verticals. Reuse the bounded constituent abstraction and existing codecs; naming/refactoring that abstraction is not a new P5 dependency.

| Domain | PostgreSQL base and constraint | Purpose / provenance |
| --- | --- | --- |
| `bignatural0` | `int8`, `CHECK (VALUE >= 0)` | **P3, ER:** Nonnegative revision/head, not a monetary limit. |
| `bignatural1` | `int8`, `CHECK (VALUE > 0)` | **P3, ER:** Positive version and membership revision. |
| `payment_minor0` | `bignatural0`, `CHECK (VALUE <= 2147483647)` | **DEC, ER, P3:** Nonnegative bounded allocation share. |
| `payment_minor1` | `bignatural1`, `CHECK (VALUE <= 2147483647)` | **DEC, ER, P3:** Positive bounded Expense total or Settlement amount. |

The payment domains retain the int8 representation and the inherited lower bounds. They are Finance-owned types (column-level NOT NULL still applies); reuse `finance.bignatural0`/`finance.bignatural1` and their existing least-privilege domain usage policy. `finance.expenses.total_amount_minor` and `finance.settlements.amount_minor` use `payment_minor1`; `finance.allocations.amount_minor` uses `payment_minor0`. Aggregate amounts, balance contributions and financial revisions are not narrowed to these payment domains.

P4.2's Finance migration `V202612010910__finance_payment_domains` introduces the two domains and converts the Expense and Allocation columns; an existing amount above the bound makes it fail instead of being truncated or converted. `FinanceHistorySchemaE2E`, `FinanceExpenseSchemaE2E` and `FinanceSettlementSchemaE2E` assert the current-schema domains and boundaries; `FinanceHistoryMigrationE2E` covers the pinned upgrades. P5 reuses these domains instead of adding competing upper-bound DDL and never rewrites the applied migration; preserve unrelated regressions and version-pinned historical upgrade tests. P5.1a reuses the existing types and adds `V202612031430__finance_settlement_subject` followed by `V202612031431__finance_settlements_and_journal`. Finance's committed jOOQ metadata includes the resulting schema. Do not hand-edit generated metadata or suppress freshness checks.

## P5 schema reference: `finance.settlements`

A logical Settlement is identified by `(group_id, key)` and an immutable version by `(group_id, key, revision)`, exactly as for Expense. One operation affects one logical entity or the group's lifecycle. Every version uses the allocated group financial revision, and the common ChangeRecord identifies that exact version. All Settlement columns are NOT NULL.

| Column | PostgreSQL type and constraints | Provenance / why it exists |
| --- | --- | --- |
| `group_id` | `uuid`; first part of PK; FK → `finance.groups(id)` | **DOM, ER, P3:** Group aggregate ownership and shared prefix of group-local FKs. |
| `key` | `uuid`; second part of PK; no default | **DEC, ER, P4:** Stable logical Settlement identity, generated once and preserved across corrections/removal. No surrogate version-row ID. |
| `revision` | `bignatural1`; third part of PK | **DEC, ER, P4:** Group financial coordinate of this version, not a per-Settlement counter. |
| `sender_id` | `uuid`; composite FK `(group_id, sender_id)` → `finance.actors(group_id, user_id)` | **DOM, ER:** Actor who sent the reported transfer; immutable across versions. |
| `recipient_id` | `uuid`; composite FK `(group_id, recipient_id)` → `finance.actors(group_id, user_id)` | **DOM, ER:** Actor receiving the transfer; immutable across versions and distinct from sender. |
| `amount_minor` | `payment_minor1` | **DEC, DOM, ER, P3:** Positive reported transfer in implicit EUR cents, at most 2147483647. |
| `deleted` | `boolean DEFAULT false` | **DOM, ER, P4:** Complete COW deletion version; no destructive removal or resurrection of the logical key. |

`PRIMARY KEY (group_id, key, revision)` expresses version identity; `UNIQUE (group_id, revision)` expresses one Settlement version per operation. `CHECK (sender_id <> recipient_id)` and the composite FKs enforce distinct, existing, same-group parties, including retained inactive actors. No additional cross-context FK, nullable party, expense link, currency, confirmation flag, or independent timestamp is required. The journal supplies authorship and timestamps. The PK supports group-scoped logical/version lookups; add indexes only for demonstrated query patterns.

Carry forward P4.1a's append-only privilege contract (EXP-S07): `sharewise_app` has only SELECT and INSERT on `finance.settlements`, not UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER or MAINTAIN; SELECT and INSERT have no grant options. Preserve the existing restrictions on Expense, Allocation and ChangeRecord history and the P3 root/actor privileges. The focused history schema E2E tests verify the physical privilege contract, including existing history-table restrictions; `FinanceJournalSchemaE2E` enumerates all 180 subject/kind/payload combinations.

## P5 schema extension: `finance.change_records`

The P5.1a migrations extend the existing P4 journal. All common columns, the `(group_id, revision)` PK and existing group/actor/Expense FKs remain unchanged.

| Column/type | P5 change | Provenance / why it exists |
| --- | --- | --- |
| `settlement_key` | Nullable `uuid`; composite FK `(group_id, settlement_key, revision)` → `finance.settlements(group_id, key, revision)` | **DOM, ER, P4:** Exact immutable Settlement version for the recorded operation. NULL for other subjects; use default `MATCH SIMPLE`, not `MATCH FULL`. |
| `subject` | Extend `finance.change_subject` to (`expense`, `settlement`, `group`) | **DEC, ER, P4:** Explicitly identifies the applicable payload/domain type. |
| `kind` | Unchanged `finance.change_kind` (`create`, `update`, `delete`) | **DEC, ER, P4:** Independent operation discriminator. Group lifecycle changes remain `update`. |
| `new_state` | Existing nullable `finance.group_state`, unchanged | **DOM, ER, P4:** Resulting lifecycle state; previous state is derived. |

The P4 named payload and subject/kind CHECK constraints are extended, preserving the existing constraints for Expense and Group records:

| Subject | `expense_key` | `settlement_key` | `new_state` | Allowed kinds |
| --- | --- | --- | --- | --- |
| `expense` | Required | NULL | NULL | `create`, `update`, `delete` |
| `settlement` | NULL | Required | NULL | `create`, `update`, `delete` |
| `group` | NULL | NULL | Required, not `provisioning` | `update` |

Both discriminators are non-nullable; invalid combinations must not pass through SQL UNKNOWN. Every version has exactly one corresponding ChangeRecord, whose subject, kind, key and revision agree with that operation (`delete` iff tombstone). The per-table unique indexes are not aggregate-wide exclusion constraints; the shared root lock, revision allocator, journal PK and atomic mutation protocol establish that invariant across all subjects. No circular FKs or second journal are introduced. The enum addition commits in a separate transactional Flyway migration before the new value is used in the replacement checks. During that intermediate state the old checks reject the new subject. The subsequent migration preserves existing journal entries with a NULL `settlement_key`. `FinanceHistoryMigrationE2E` covers the intermediate and complete upgrades. The [persistence architecture](../../architecture/persistence.md#financial-ledger-and-change-journal) describes the implemented schema and current write capability.

## Settlement operations and authorization

A report is editable only by either of its two parties. The caller must pass the established scoped Group attestation policy and be an existing active FinancialActor; the other party must exist within the same Finance group but may be inactive. Journal authorship is derived from the admitted primary identity and may be the sender or recipient. Creation requires both non-null distinct IDs and a positive bounded amount; recording on behalf of two other actors is forbidden. Corrections can replace only the amount; the group, key, sender and recipient remain immutable. A mistake in either party requires removal and recreation. Removal appends a complete tombstone with the prior parties and amount. No payment matching, balance-dependent amount limit or confirmation by the other party is required.

| Operation | Actor eligibility |
| --- | --- |
| Expense creation | Active payer and active participants only (P4). |
| Expense correction | Active original payer; new participants active, retained participants from the immediately preceding live version may be inactive (P4). |
| Settlement creation/correction/removal | Active admitted caller who is a party; other party may be any retained same-group actor, including inactive. |
| Financial reads | Valid scoped authorization, independent of caller actor existence/activity; complete retained history including pre-join revisions. |

An inactive counterparty can repay or receive outstanding amounts through a report made by an active party. If both have left, neither has authority to mutate while inactive; no administrative override or former-member access workflow is introduced. An unknown actor fails predictably, never provisions from a request. Former-member participation in new expenses remains forbidden. Nullable parties, external accounts and waivers would alter or misrepresent the closed zero-sum ledger; they are not modeled as Settlements.

All Settlement mutations use P4's caller-owned physical transaction and the P3 root lock. Authorize first; lock the existing activated group, verify it is `open` or `closed`, resolve actors and latest logical version, check the operation's expected revision and business invariants, allocate one financial revision, persist the immutable version and common journal entry, then commit. Compare expected entity revision to that logical Settlement's latest live version, not the group head. Old versions remain unchanged and a deleted key cannot be edited or reused. Expected business rejections commit no financial changes; confirmed rollback leaves none of that mutation committed. A failed commit attempt can have an uncertain outcome. Apply P4's existing uncertainty contract: do not infer rollback or automatically retry; reconcile through authorized reads. P5.1b implements this contract through the shared `FinancialLedgerStore` and the common monetary mutation protocol; the typed append includes the exact Settlement version reference. The shared in-segment capability remains caller-owned; it must not commit independently or introduce a second allocator or journal writer.

## Balances and archival handoff

The joint P4.3b/P5.2 balance provider implements one authoritative projection for both monetary subjects. For every actor, at one financial revision and consistent database snapshot:

```text
balance = paid expense totals - assigned stored shares
        + settlements sent - settlements received
```

Select the greatest version revision per logical key at or before the bound before filtering tombstones, for both Expense and Settlement. Do not join expenses to settlements or multiply either side through allocation joins. Combine signed contributions exactly in the database, map aggregates losslessly into arbitrary-precision Money, retain inactive contributors, and preserve the P4 actor-inclusion contract. The sum of positions remains zero. `BalanceView.totalExpenses` still excludes settlements; `remaining` is the sum of positive net positions, and `items` contains the complete net positions. The wire DTO is unchanged. Current reads and explicit history bounds use the same semantics, including zero and historical lifecycle reconstruction. Membership status is current, not historically versioned.

The complete projection is exposed through the Finance-private [BalanceReader](../../architecture/persistence.md#balance-projection), used by the Balance API and available to P5.3b archival. For archival, the caller passes the locked group's current revision and must require the resolution to match its locked group, revision and state before evaluating `Balances.isSettled()`. The projection includes inactive actors' financial contributions and reads within the caller's transaction. No nested independent transaction, public HTTP call, cached projection or second balance formula may establish archival eligibility. All financial writers serialize on the same root; the archival balance check and state change therefore cannot race an expense or settlement mutation. All positions must individually be zero, not merely sum to zero. An exact `remaining == 0` is equivalent under conservation; do not treat unavailable or invalid projections as settled.

## Financial lifecycle

The existing group states and P4 journal representation suffice. Provisioning is technical and rejects all group-scoped business operations, including reads; the technical activation is not a financial revision. Activated revision zero is an empty financial snapshot with initial `open` lifecycle. Group metadata and membership remain Group-owned; Finance state changes neither delete nor modify the organizational Group.

| Operation | `open` | `closed` | `archived` |
| --- | --- | --- | --- |
| Authorized financial reads | Yes | Yes | Yes |
| Expense create/correct/remove | Yes | No | No |
| Settlement create/correct/remove | Yes | Yes | No |
| Close / reopen | Close | Reopen | No |
| Archive | If all balances zero | If all balances zero | No |

Technical membership replication continues in all states, including `archived`. Close/reopen are reversible, do not require settled balances, and freeze/unfreeze expense mutations only. Archive is terminal, requires every balance (including departed actors) to be settled, and blocks all future financial business writes. Direct archival from either `open` or `closed` is supported; no-op or unsupported transitions are rejected without advancing history. Organizational Group deletion and retention remain separate deferred policies.

Close/reopen require the admitted caller's active Finance actor and scoped Group administrator attestation. Archive additionally requires fresh authoritative administrator evidence from the existing published `GroupAuthorizationPort.verifyCurrent(groupId)` before entering the Finance transaction. Verify admitted identity/group and administrator role; denial or unavailability fails closed, without falling back to an older attestation. The port provides point-in-time Group evidence, not an IAM freshness check, authorization lease or distributed transaction. Declare only the required published Group/authorization interfaces in Finance's Modulith dependencies and verify module boundaries; do not bypass the published API. No Group SQL or authority call while the Finance lock is held. Use P2.5's existing authorization capabilities and coordinate common HTTP denial mapping and live acceptance with P4.5; lifecycle-specific freshness orchestration belongs to P5.3.

All lifecycle mutations compare a required **expected group-head revision** (zero permitted) against the locked current head. Unlike entity mutations, an intervening financial change requires a new review/confirmation. Under the existing Finance root lock validate readiness, caller actor, allowed transition and head; for archive also evaluate the P5.2 complete balance projection. Advance one revision, update the materialized `groups.state` and append `subject=group`, `kind=update`, `new_state=<result>` atomically. The root store extension must preserve its caller-owned segment/lock contract. `previous_state` is derived from the preceding lifecycle entry or initial `open`, and the current state equals the most recent lifecycle result after activation. No lifecycle operation rewrites existing financial records. Expected business rejections (including stale head) and confirmed rollback leave the prior state, head and journal intact. A failed commit attempt can have an uncertain outcome, including terminal archival; reconcile through authorized reads rather than infer rollback or automatically retry.

## REST and frontend handoffs

Extend the [binding P4 REST contract](phase-4-foundation.md#api-and-frontend-coordination) and existing authenticated Finance adapter rather than create a separate client. Paths use `G = /api/finance/v1/groups/{groupId}`. The P5 read DTO and history endpoint refinements below supersede the corresponding P4 wire shapes at the P5 provider/consumer integration boundary. The preparation increment preserves the existing P4 executable contract; coordinate the breaking read-shape migration before integrating P5 providers. P4's UUID spelling, 16-character lowercase hexadecimal signed-int8 revision tokens, constituent JSON integer validation, arbitrary-precision aggregate Money decimal strings, Snapshot/ActorRef, non-cacheable responses, error/recovery and admission contracts remain binding. `maxRevision` is an optional bound on financial reads, with identical semantics to P4; no bound on current `GET G/actors`. Lifecycle expected revision is a group token and may be zero, whereas expected entity versions are positive.

| Method and path | Request | Success |
| --- | --- | --- |
| `GET G/settlements` | Optional `maxRevision` | `200 SettlementList` |
| `GET G/settlements/{settlementKey}` | Optional `maxRevision` | `200 SettlementDetail` |
| `GET G/history` | Optional `maxRevision` | `200 JournalView` (revised P5 payloads) |
| `GET G/expenses/{expenseKey}/history` | Optional `maxRevision` | `200 JournalView` |
| `GET G/settlements/{settlementKey}/history` | Optional `maxRevision` | `200 JournalView` |
| `POST G/settlements` | `SettlementInput` | `201 SettlementMutationResult` |
| `PUT G/settlements/{settlementKey}` | `CorrectSettlementInput` | `200 SettlementMutationResult` |
| `DELETE G/settlements/{settlementKey}?expectedRevision=R` | Required expected entity revision | `200 SettlementMutationResult` |
| `POST G/transitions` | `LifecycleInput` | `200 Snapshot` (committed head and resulting state) |

The following DTOs extend or replace the indicated P4 read types; names are illustrative, field names and representations establish the handoff. Positive amounts use the existing bounded numeric codec (`ExpenseMinor` in P4); no currency or author supplied in mutation inputs.

### Version provenance

`ChangeMetadata` is a reusable read projection of the exact ChangeRecord for an immutable entity version. It contains the responsible actor UUID, positive financial revision and recorded operation timestamp. Serialize timestamps as ISO 8601 UTC (with `Z`); clients localize them for presentation. The database timestamp (`timestamptz DEFAULT now()`) is transaction-start time, not necessarily commit time or the external payment date. Revision remains the ordering coordinate.

```typescript
interface ChangeMetadata {
    actorId: Uuid;
    revision: Revision;              // positive
    createdAt: Instant;              // UTC
}
interface VersionedFinancialEntity {
    key: Uuid;
    change: ChangeMetadata;
}
interface ExpenseSummary extends VersionedFinancialEntity {
    payerId: Uuid;
    name: string;
    description: string | null;
    totalAmountMinor: ExpenseMinor;  // positive
    splitStrategy: SplitStrategy;
    participantCount: number;
}
interface Settlement extends VersionedFinancialEntity {
    senderId: Uuid;
    recipientId: Uuid;
    amountMinor: ExpenseMinor;       // positive
}
interface SettlementList extends Snapshot {
    items: Settlement[];             // descending revision
    actors: ActorRef[];
}
interface SettlementDetail extends Snapshot {
    settlement: Settlement;
    actors: ActorRef[];
}
interface SettlementInput {
    senderId: Uuid;
    recipientId: Uuid;
    amountMinor: ExpenseMinor;
}
interface CorrectSettlementInput {
    amountMinor: ExpenseMinor;
    expectedRevision: Revision;
}
interface SettlementMutationResult {
    groupId: Uuid;
    key: Uuid;
    revision: Revision;
}
interface LifecycleInput {
    newState: FinancialState;
    expectedRevision: Revision;      // group head, zero allowed
}
```

The existing P4 `ExpenseList` and `ExpenseDetail` wrappers (including allocations), and the Settlement wrappers above, use these P5 entity shapes. `change.revision` replaces the former top-level entity `revision`; `Snapshot.revision`, command `expectedRevision` and mutation acknowledgment `revision` retain their existing meanings and representation. All fields are required. The entity metadata describes the selected version, not the creation revision unless that is the selected version. List ordering and entity concurrency use `change.revision`. Effective-state detail lookup of an absent/deleted Expense or Settlement returns the ordinary typed not-found result. Include the change author in the list/detail `actors` sets alongside referenced parties, allocation participants where applicable and the replicated caller, deduplicated; actor status is current. No profile names or organizational roles are added to Finance DTOs.

Resolve provenance by joining the effective version to its exact ChangeRecord on `(group_id, revision)` within the same consistent database snapshot, not by reading the latest journal entry separately. Reuse existing keys and immutable records; no schema columns or independent timestamps are required. P4.3a supplies the P5 Expense read migration; P5.1c supplies Settlement reads. Existing P4 consumers and providers must migrate together to the revised wire shape; no dual-field fallback or version-guessing decoder is required for MVP.

### Lifecycle acknowledgment

A successful lifecycle acknowledgment is the Snapshot of the committed transition itself: `groupId` equals the requested group, `revision` is the exact checked successor of `expectedRevision` (including zero to one), and `state` equals `newState`. Construct the result within the operation and return it only after commit; a separate unbounded post-commit read may observe another writer and is not the acknowledgment. The consumer verifies these request/response correlations using exact revision arithmetic. A malformed or mismatched success leaves the outcome uncertain and requires authorized reconciliation, not automatic retry.

### Polymorphic journal and entity history

All three history endpoints return the same `JournalView` envelope and subject-discriminated entry union. The common metadata is kept at entry level (the same fields as `ChangeMetadata`); the nested subject payload carries only the compact exact-version data required for history presentation. This replaces P4's flat expense label fields and the originally proposed flat Settlement fields. Use typed subject variants (for example a sealed Java interface with record implementations); do not introduce a DTO permitting arbitrary nullable subject payloads.

```typescript
type EntityChangeKind = "create" | "update" | "delete";
interface ExpenseJournalPayload {
    key: Uuid;
    name: string;
    payerId: Uuid;
    totalAmountMinor: ExpenseMinor;  // positive
}
interface SettlementJournalPayload {
    key: Uuid;
    senderId: Uuid;
    recipientId: Uuid;
    amountMinor: ExpenseMinor;       // positive
}
type JournalEntry = ChangeMetadata & (
    | { subject: "expense"; kind: EntityChangeKind; expense: ExpenseJournalPayload }
    | { subject: "settlement"; kind: EntityChangeKind; settlement: SettlementJournalPayload }
    | { subject: "group"; kind: "update"; newState: FinancialState }
);
interface JournalView extends Snapshot {
    items: JournalEntry[];
}
```

All metadata and payload properties are required; the discriminator determines the only valid payload. Resolve payloads from the exact version referenced by the ChangeRecord FK, including complete removal tombstones, never from current effective state. The journal does not embed allocation sets or duplicate version metadata inside the payload. The previous lifecycle state follows from the preceding lifecycle entry (initially `open`); derive it from the full journal before any client-side subject filtering. Profile resolution includes authors and all referenced parties/payers using the existing IAM capability; it does not depend on the current Group roster.

The general journal returns every revision from the resolved group coordinate down to one, empty at zero. Entity history restricts the same projection to the requested subject and logical key in the authorized group, retaining descending revision order (nonconsecutive entity revisions are valid). Apply the restriction in the database; expose specialized application operations/endpoints over shared snapshot and journal query infrastructure, not independent history engines. All three resolve the same optional `maxRevision` and return the resolved **group** revision and lifecycle, even when the most recent matching entry predates that revision. Enforce scoped admission and root readiness before entity lookup. A key with no matching version at or before the resolved bound (including a key from another group, an unknown key or a bound before creation) returns the subject's ordinary typed not-found result after admission. Once created, the entity's history remains available at and after deletion, although effective detail returns not found. No exact-version detail endpoint is required. General subject filtering, if introduced, operates locally on the already loaded complete group journal, not on additional server requests.

P4.3a implements the Expense projections, the general journal with its Expense and group variants, and the Expense history endpoint in these shapes, on shared snapshot, effective-version and journal query infrastructure ([persistence architecture](../../architecture/persistence.md#revision-aware-reads)). P5.1c implements the Settlement variant in the same journal and supplies Settlement history and effective projections. The dedicated reader ports compose the shared relational primitives described in the persistence architecture. Settlement writes and the Settlement-aware journal must be released together; an Expense-only journal cannot present a stored Settlement entry. Reuse P4's read admission and response correlation contracts; the consumer additionally correlates every entity-history entry's subject/key with the requested endpoint and validates the bound. Verify exact version metadata and payloads, complete group and restricted prefixes, pre-creation/not-found and deletion behavior, current actor status, wrong-group isolation and consistency in real provider tests. The joint P4.3b/P5.2 provider implements `/balances` with both monetary subjects without changing the DTO.

Integrated MVP acceptance requires the migrated P5.1a schema, P5.1b mutations, P5.1c Settlement-aware journal provider, P5.2 complete balance provider and compatible P5.4a frontend together. A P4-only balance provider returns semantically incomplete positions once settlements exist, even if its DTO and zero-sum invariant remain valid; a P4-only read consumer cannot decode the revised entity or journal shapes. Intermediate WIP branches or deployments may expose partially implemented contracts, and this requirement does not block independent development, review or merge. Such a partial vertical is not accepted as complete. Once Settlement records exist, reverting to expense-only read providers is not a valid data-preserving operational rollback. No separate compatibility mechanism for already-running P4 browser tabs is required for the MVP.

Use the existing typed `ProblemDetail`/attestation challenge and uncertainty conventions. Settlement-not-found, expected-version conflict, caller-not-party, invalid amount/party, inactive/missing caller, non-writable lifecycle, stale group-head, invalid transition and unsettled archival are distinct outcomes. The following new code/status pairs are the agreed P5 target for P5.1b/c and P5.3. Reconcile any provider refinements with P5.4 and update the shared fixtures before integrated acceptance; retain P4's existing readiness/actor/admission meanings and non-disclosing authorization boundary. Ordinary field errors use the existing validation mapping. Stale versions/head require a user-reviewed reload, not automatic substitution or resubmission. An ambiguous mutation outcome requires reconciliation through authorized reads. No client-side role hint or cached balance is authoritative. Authority unavailability is a retryable service failure (not a permission denial); only explicit safe pre-effect recovery is allowed by the common protocol.

| Code | HTTP status | Meaning |
| --- | ---: | --- |
| `finance_settlement_not_found` | 404 | No matching Settlement detail/history after scoped admission. |
| `finance_settlement_version_conflict` | 409 | Expected entity version is stale. |
| `finance_settlement_party_required` | 403 | Active admitted caller is not a party to the report. |
| `finance_group_archived` | 409 | Settlement mutation or lifecycle transition forbidden in terminal state. Expense writes retain the P4 not-open contract. |
| `finance_group_revision_conflict` | 409 | Expected lifecycle group head is stale. |
| `finance_invalid_transition` | 409 | Requested transition is not available from the current state. |
| `finance_group_unsettled` | 409 | Archive rejected because at least one exact net position is nonzero. |
| `finance_administrator_required` | 403 | Valid member evidence where Group administration is required (close, reopen, archive); a terminal denial, not a renewable challenge. Added by P5.3a. |
| `finance_authority_unavailable` | 503 | Fresh Group authority verification failed before entering the mutation segment; no automatic command replay. |

These mappings are target contracts approved for independent frontend implementation; provider conformance is pending. Reuse P4's scoped attestation/administrator-denial and validation protocol, including `validation_failed` for malformed inputs. No caller-not-party information is exposed before scoped admission.

The Settlement form loads current `/actors` (all retained actors, including inactive) and current detail when correcting. It allows a choice of direction relative to the admitted active caller and a distinct same-group counterparty; former members are secondary, visibly marked choices. Expense form eligibility stays unchanged. Resolve display identities through P4's existing shared profile resolution/`FinanceIdentity` presentation; current organizational roster alone is insufficient. Lifecycle controls use current role and financial state/head as UI hints, display terminal archive confirmation and outstanding-balance rejection, and rely on the server for authority and exact archival eligibility. If an empty activated group is archived, expected revision zero is valid.

## Shared historical workspace and entity history

P5.4c owns a single shared revision selection integrated into the existing workspace/`FinancialReadContext` and static-export-compatible URL/query navigation. The preceding preparation increment removes retained acknowledgment tracking and consolidates the Group header/description and responsive information toggle without changing the P4 wire contract. No explicit bound means current mode; an explicit `maxRevision` selects historical read-only mode even if it equals the latest head. Propagate the same bound to expense and Settlement lists/details, balances and journal; the resolved group state and coordinate describe that financial snapshot. Each response is internally snapshot-consistent, and explicit bounds align financial facts across views; current unbounded requests may observe different committed heads. Actor activity and authorization are current, not historical. Do not use a historical actor status or lifecycle to authorize writes. In historical mode suppress mutation controls and prevent form/command dispatch, including direct route navigation; backend commands still independently check current authorization, state and revision. Returning to current clears the bound and reloads current data. Journal prefix navigation must permit returning to the head, not trap the user in an earlier prefix. History entries are the sole user-facing revision selector, including a synthetic initial-state entry for revision zero (no timestamp). The shared workspace banner displays the selected revision and its recorded journal timestamp when available, with Back to current and Show in history (focus the selected entry). Resolve metadata from the bounded general journal for direct links; do not infer a date from an unrelated entity version. Invalid/future bounds fail predictably rather than silently falling back.

Financial views own only their requested projection and transient interaction state. After a successful correlated mutation, reload the relevant authoritative view and replace its resource state; ordinary not-found results use normal view handling. The P5.4 preparation increment establishes this model in the Expense workspace without cross-request mutation-acknowledgment consistency checks, retained revision watermarks or acknowledgment-driven recovery redirects. P5.4a/b reuse the same model. A prior mutation must not determine whether a later current or historical projection is valid. The provider owns committed read-after-write consistency: a fresh unbounded read started after a successful mutation acknowledgment must observe that commit or a later committed snapshot. The consumer retains wire and request/response correlation, transient success notifications, explicit uncertain-outcome reconciliation, draft/conflict handling and cancellation or suppression of superseded requests. Historical navigation must not display stale mutation notices or allow a response for a previous bound to replace the selected view. The [frontend architecture](../../architecture/frontend.md) and [development guidance](../../development/frontend.md) describe the implemented consumer behavior. Preparation preserves the P4 wire contract; the P5.4 feature increment consumes the revised P5 read DTOs and specialized journal endpoints. Providers must migrate compatibly before live integration; the frontend has no dual-shape fallback.

Expense- and Settlement-specific history are MVP requirements. Detail views load the specialized entity history endpoint and compose the same timeline as general History. The timeline accepts decoded entries independently of acquisition; a shared item shell owns common revision, author, timestamp and navigation while a statically composed, exhaustively typed subject renderer registry supplies subject-specific content. Entity detail shows the effective version's change metadata and can obtain creation provenance from the first entity history entry; align those financial reads to the detail's resolved group revision. Selecting an event navigates the shared revision context. At deletion the entity is absent from effective detail but its history remains accessible independently through the journal. Do not invent a live version from a tombstone or require field-level diffs. The [P5.4 specification](../tasks/p5.4-finance-workspace/specification.md) owns frontend layout, route semantics and acceptance criteria.

## Cross-team handoffs and acceptance

The backlog owns sequencing; these are the integration capabilities that enable parallel work. Approved API/port fixtures permit implementation before providers land, not a substitute for real provider acceptance. Changes to shared contracts require P5.0 coordination/review.

| Boundary | Provider → consumer | Shared deliverable |
| --- | --- | --- |
| Monetary types | P4.2a → P5.1a/b, P5.2 | Finance-owned payment domains and exact bounded constituent contract; coordinate migration/generated metadata with P4.1a. |
| Schema | P4.1a + P4.2a → P5.1a → P5.1b/c, P5.2 | One owner for Settlement table/journal extension; real migrated database and generated metadata before dependent persistence acceptance. |
| Writes | P3.1/4 + P4.1b → P5.1b, P5.3a/b | Shared root lock, checked revision allocator and single in-segment journal append; P5.1b supplies the typed Settlement append through the unified ledger; P5.3a owns lifecycle extension. |
| Read/query | P4.3a → P5.1c | Effective-state selection, exact ChangeRecord provenance, compact subject payloads and specialized entity history, implemented by P4.3a for Expenses; P5.1c supplies the Settlement variant and dedicated reader ports; P5.2 composes the shared snapshot/effective-version selection for balance SQL. |
| Balance | P4.3b + P5.2 → P5.3b | Implemented `BalanceReader` provides one complete in-segment exact net-position projection, including former actors, reusable for the locked archival guard. |
| Authority | P2.5 → P5.1b/c, P5.2, P5.3; P4.5 cross-cutting acceptance | Existing scoped admission capabilities, active caller eligibility for writes; Group administrator attestations and fresh archive verification outside the Finance segment. P4.5 owns Finance-wide authorization integration and live acceptance, not monetary admission prerequisites. |
| Settlement API | P5.1b/c → P5.4a/c | Agreed P5 Expense/Settlement provenance, polymorphic journal DTOs, specialized history endpoints, errors and fixtures; coordinate deploy compatibility. |
| Lifecycle API | P5.3a/b → P5.4b | Shared transitions command, group-head tokens, archive guard and typed failures. |
| Workspace | P5.4 preparation → P5.4a/b/c; P5.4c → P5.4a/b and P4 views | Merge acknowledgment simplification and workspace header refactoring before new features; then one revision context/URL, read-only policy, typed client/codecs and shared timeline. |
| Acceptance | P4.4c + all P5 lanes → P5.4d | Real providers, reusable deployed harness, regression and multi-account user journey. |

### Shared integration scenarios

The following are acceptance obligations, not executed tests. Use Unit tests for policy/validation and PostgreSQL Integration/E2E for actual DDL, exact projections, transaction outcomes and lock ordering. Exercise the real HTTP/admission and browser workflow at final acceptance.

| Scenario | Required evidence |
| --- | --- |
| Schema/upgrade | Existing P4 rows preserved; amount boundaries (0 only for allocation, max accepted, max+1 rejected), wrong-group/distinct-party FKs/checks, unique revision and subject/payload/kind constraints; enum migration and generated metadata fresh on PostgreSQL; runtime role can read/append all history but cannot modify or truncate it. |
| Settlement authority | Each active party can create/correct/remove its report; unrelated caller, inactive caller, unknown/wrong-group parties, self-transfer and attempted party changes rejected. Retained inactive counterparty allowed; expense creation still rejects former participants. Scoped authorized reader without actor can read, but not mutate. |
| COW/order | Create/update/delete leave old versions untouched; journal references exact Settlement version, deletion remains in journal but not effective state. Competing expected entity versions yield one winner; unrelated entity writes do not conflict. Expense/Settlement/lifecycle revisions share one gapless group sequence. |
| Atomicity | Inject pre-commit failures after allocation, version/state update or journal work; confirmed rollback leaves head and all effects unchanged. Successful operations acknowledged only after commit; failed commit acknowledgment is treated as uncertain, with authorized reconciliation and no automatic replay. |
| Balances | Partial/full/overpayment, transfer without expenses, correction/removal, inactive counterparties, historical bounds before/after each operation, zero sum and exact large aggregates; no duplicate contributions or recomputation of expense shares. |
| Lifecycle/readiness | Missing/provisioning reject business operations after admission; zero is valid after activation. Close freezes all Expense writes but permits settlements; reopen restores them. Same-state/invalid/stale-head commands reject. Archived groups stay readable, reject all monetary/lifecycle writes, still replicate membership. |
| Archive | Deny non-admin, downgraded or unavailable authoritative Group verification; valid stale attestation cannot substitute. Reject any nonzero position even if sum zero, including inactive actor debt; settled or empty groups may archive from open/closed. Race archival with monetary mutation under the shared lock; no stale balance decision or partially committed state. |
| Provenance/history | Exact effective-version author/revision/timestamp, exact tombstone payloads, subject/key isolation and bounded specialized histories (including before creation and after deletion); no N+1 queries or metadata from later versions. |
| API/consumer | Revised P5 journal variants and exact amounts/revision tokens round-trip; reject malformed/mismatched responses, including lifecycle acknowledgment group, exact successor (zero to one included) and state. A subsequent writer does not change the acknowledged transition. Typed denial, conflict, actor lag and uncertain-outcome handling through shared transport. |
| Committed read-after-write | With real providers, initiate fresh unbounded reads after successful correlated Expense/Settlement create, correct and remove acknowledgments and lifecycle transitions. Relevant detail/list, balance, journal and lifecycle projections reflect the acknowledged commit or a later committed snapshot, including absence after removal. Reads already in flight before acknowledgment are outside this guarantee; superseded-response protection remains consumer-owned. Coordinate coverage with P4/P5 query owners at P5.4d; no cross-request consumer watermarks. |
| Historical UI | Select revision zero and intermediate revisions across all views; historical mode never dispatches writes even at explicit head. After a correction/removal, navigate to an earlier bound in the same workspace and back to current: render the requested authoritative projection without prior-acknowledgment rejection, redirects or stale notices; superseded requests cannot replace it. Preserve mutation response correlation, normal not-found handling, current permissions and timeline deletion entries without effective-state resurrection. |
| Deployed journey | Multi-account expense, former-member repayment, correction/deletion, close/reopen, settlement to zero, archive and historical reconstruction through actual ingress. Verify that committed settlements affect both journal and exact current/historical balances with all P5 providers and compatible frontend present; partial WIP integration is not acceptance. Reuse P4.4c smoke/acceptance harness, record human review and manual acceptance. |

The [P5 backlog](../tasks/backlog.md#phase-5---settlements-and-financial-lifecycle-vertical-slice) tracks work ownership and review gates. P5.0 approval establishes the shared contract, not implementation acceptance.
