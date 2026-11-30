# Phase 5 design handoff: Settlements and financial lifecycle

**Status:** Proposed shared contract for human P5.0 approval. P3 supplies the Finance root, actor projection, accounting types and revision allocator; the P4 backend providers are still under development. The contracts below specify the P5 target, not implemented behavior. The [backlog](../tasks/backlog.md#phase-5---settlements-and-financial-lifecycle-vertical-slice) owns task boundaries, sequencing and acceptance gates; individual tasks retain their own specifications and reviews.

**Audience:** Settlement persistence/mutation/query owners, balance and lifecycle providers, and Finance workspace frontend owners. Read this with the [P3 foundation](phase-3-foundation.md), [P4 foundation](phase-4-foundation.md), [domain model](../../data-model-design.md), [transaction architecture](../../architecture/transactions.md), [persistence architecture](../../architecture/persistence.md) and [distributed authorization contract](../../architecture/distributed-authorization.md).

## Scope and provenance

P5 completes the financial vertical: recording, correcting and removing Settlement reports, settlement-aware balances, close/reopen/terminal archival, shared historical revision navigation and expense-specific history. A Settlement reports a transfer outside ShareWise between two retained FinancialActors; it neither initiates nor confirms payment and is not matched to particular expenses. Reports may overpay or reverse balances. Counterparty confirmation, automatic settlement suggestions, external contributions, debt waivers, managed actors without IAM accounts, attachments and currency management are post-MVP concerns.

| Marker | Source / authority | Used for |
| --- | --- | --- |
| **DEC** | P5.0 decisions in this handoff and backlog | Bilateral authority, immutable parties, former-member eligibility, bounded amounts, archival and history scope |
| **DOM** | [Conceptual domain model](../../data-model-design.md) | Aggregate ownership, settlement semantics, conservation, lifecycle and audit history |
| **ER** | [Authoritative yEd ERD](../../assets/er-data-model.pdf) and P5 diagram reviewed during planning | Settlement columns, keys, journal extension and monetary domains |
| **P3/P4** | [P3](phase-3-foundation.md) and [P4](phase-4-foundation.md) handoffs | Root/actor identities, exact arithmetic, shared financial revision, immutable versions, journal and REST contracts |
| **REC/PG** | Reconciliation rationale and PostgreSQL mapping below | Migration ownership, conditional constraints, shared balance/archival and API integration details |

The yEd PDF owns the visual model; the foundation supplies mandatory additional structural and business constraints intentionally omitted from the drawing. The P5 yEd export is supplied separately by its human owner and must agree with this handoff at the P5.0 gate. No duplicate ERD is maintained here. The original [Twin Peaks sketch](../../assets/data-model-versioned.svg) supplies provenance for Settlement (`FinancialTransfer` in that sketch), not a competing schema.

## Shared monetary storage contract

P3.3 distinguishes signed arbitrary-precision `Money` (implicit EUR cents) from bounded nonnegative constituents (`ExpenseAmount` in the current Java model). Expense totals and settlement amounts are positive; allocated shares may be zero. The same range and wire representations apply to both verticals. Reuse the bounded constituent abstraction and existing codecs; naming/refactoring that abstraction is not a new P5 dependency.

| Domain | PostgreSQL base and constraint | Purpose / provenance |
| --- | --- | --- |
| `bignatural0` | `int8`, `CHECK (VALUE >= 0)` | **P3, ER:** Nonnegative revision/head, not a monetary limit. |
| `bignatural1` | `int8`, `CHECK (VALUE > 0)` | **P3, ER:** Positive version and membership revision. |
| `payment_minor0` | `bignatural0`, `CHECK (VALUE <= 2147483647)` | **DEC, ER, P3:** Nonnegative bounded allocation share. |
| `payment_minor1` | `bignatural1`, `CHECK (VALUE <= 2147483647)` | **DEC, ER, P3:** Positive bounded Expense total or Settlement amount. |

The payment domains retain the int8 representation and the inherited lower bounds. They are Finance-owned types (column-level NOT NULL still applies); reuse `finance.bignatural0`/`finance.bignatural1` and their existing least-privilege domain usage policy. `finance.expenses.total_amount_minor` and `finance.settlements.amount_minor` use `payment_minor1`; `finance.allocations.amount_minor` uses `payment_minor0`. Aggregate amounts, balance contributions and financial revisions are not narrowed to these payment domains.

P4.2a already owns the follow-up constituent-bounds migration after P4.1a. Coordinate that migration with its owner to introduce the two domains and migrate the Expense/Allocation columns instead of adding competing upper-bound DDL in P5. If the existing bound migration has already landed, preserve it and agree one subsequent Finance-owned domain-conversion migration with P4.2a/P5.1a; never rewrite applied Flyway migrations. Verify existing rows and exact boundary values without truncation or conversion of amounts. P4.2a updates the current-schema monetary domain and boundary assertions in `FinanceExpenseSchemaE2E`; preserve unrelated regressions and version-pinned historical upgrade tests. P5.1a consumes the resulting types, coordinates migration ordering and regenerates Finance's jOOQ metadata against the actual migrated PostgreSQL schema. Do not hand-edit generated metadata or suppress freshness checks.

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

Carry forward P4.1a's append-only privilege contract (EXP-S07): `sharewise_app` has only SELECT and INSERT on `finance.settlements`, not UPDATE, DELETE, TRUNCATE, REFERENCES or TRIGGER. Preserve the existing restrictions on Expense, Allocation and ChangeRecord history and the P3 root/actor privileges. P5.1a owns the Settlement privilege migration and regression coverage on real PostgreSQL, as well as adaptations of the existing `FinanceExpenseSchemaE2E` current-schema journal columns, enum and payload assertions. Extend coverage rather than discard prior valid cases.

## P5 schema extension: `finance.change_records`

P5.1a owns the Settlement extension of the existing P4 journal. All common columns, the `(group_id, revision)` PK and existing group/actor/Expense FKs remain unchanged.

| Column/type | P5 change | Provenance / why it exists |
| --- | --- | --- |
| `settlement_key` | Nullable `uuid`; composite FK `(group_id, settlement_key, revision)` → `finance.settlements(group_id, key, revision)` | **DOM, ER, P4:** Exact immutable Settlement version for the recorded operation. NULL for other subjects; use default `MATCH SIMPLE`, not `MATCH FULL`. |
| `subject` | Add `settlement` to existing `finance.change_subject` enum (`expense`, `group`) | **DEC, ER, P4:** Explicitly identifies the applicable payload/domain type. |
| `kind` | Unchanged `finance.change_kind` (`create`, `update`, `delete`) | **DEC, ER, P4:** Independent operation discriminator. Group lifecycle changes remain `update`. |
| `new_state` | Existing nullable `finance.group_state`, unchanged | **DOM, ER, P4:** Resulting lifecycle state; previous state is derived. |

The P4 named payload and subject/kind CHECK constraints are extended, preserving the existing constraints for Expense and Group records:

| Subject | `expense_key` | `settlement_key` | `new_state` | Allowed kinds |
| --- | --- | --- | --- | --- |
| `expense` | Required | NULL | NULL | `create`, `update`, `delete` |
| `settlement` | NULL | Required | NULL | `create`, `update`, `delete` |
| `group` | NULL | NULL | Required, not `provisioning` | `update` |

Both discriminators are non-nullable; invalid combinations must not pass through SQL UNKNOWN. Every version has exactly one corresponding ChangeRecord, whose subject, kind, key and revision agree with that operation (`delete` iff tombstone). The per-table unique indexes are not aggregate-wide exclusion constraints; the shared root lock, revision allocator, journal PK and atomic mutation protocol establish that invariant across all subjects. No circular FKs or second journal are introduced. A migration adding a PostgreSQL enum value must commit before the new value is used in expressions where PostgreSQL requires that boundary; P5.1a coordinates the actual Flyway sequence, existing rows and real database validation, not necessarily a single SQL migration.

## Settlement operations and authorization

A report is editable only by either of its two parties. The caller must pass the established scoped Group attestation policy and be an existing active FinancialActor; the other party must exist within the same Finance group but may be inactive. Journal authorship is derived from the admitted primary identity and may be the sender or recipient. Creation requires both non-null distinct IDs and a positive bounded amount; recording on behalf of two other actors is forbidden. Corrections can replace only the amount; the group, key, sender and recipient remain immutable. A mistake in either party requires removal and recreation. Removal appends a complete tombstone with the prior parties and amount. No payment matching, balance-dependent amount limit or confirmation by the other party is required.

| Operation | Actor eligibility |
| --- | --- |
| Expense creation | Active payer and active participants only (P4). |
| Expense correction | Active original payer; new participants active, retained participants from the immediately preceding live version may be inactive (P4). |
| Settlement creation/correction/removal | Active admitted caller who is a party; other party may be any retained same-group actor, including inactive. |
| Financial reads | Valid scoped authorization, independent of caller actor existence/activity; complete retained history including pre-join revisions. |

An inactive counterparty can repay or receive outstanding amounts through a report made by an active party. If both have left, neither has authority to mutate while inactive; no administrative override or former-member access workflow is introduced. An unknown actor fails predictably, never provisions from a request. Former-member participation in new expenses remains forbidden. Nullable parties, external accounts and waivers would alter or misrepresent the closed zero-sum ledger; they are not modeled as Settlements.

All Settlement mutations use P4's caller-owned physical transaction and the P3 root lock. Authorize first; lock the existing activated group, verify it is `open` or `closed`, resolve actors and latest logical version, check the operation's expected revision and business invariants, allocate one financial revision, persist the immutable version and common journal entry, then commit. Compare expected entity revision to that logical Settlement's latest live version, not the group head. Old versions remain unchanged and a deleted key cannot be edited or reused. Expected business rejections commit no financial changes; confirmed rollback leaves none of that mutation committed. A failed commit attempt can have an uncertain outcome. Apply P4's existing uncertainty contract: do not infer rollback or automatically retry; reconcile through authorized reads. P5.1b extends P4.1b's typed journal append contract and existing persistence adapter with the exact Settlement version reference. The shared in-segment capability remains caller-owned; it must not commit independently or introduce a second allocator or journal writer.

## Balances and archival handoff

Extend P4.3b's one authoritative balance projection with Settlement contributions. For every actor, at one financial revision and consistent database snapshot:

```text
balance = paid expense totals - assigned stored shares
        + settlements sent - settlements received
```

Select the greatest version revision per logical key at or before the bound before filtering tombstones, for both Expense and Settlement. Do not join expenses to settlements or multiply either side through allocation joins. Combine signed contributions exactly in the database, map aggregates losslessly into arbitrary-precision Money, retain inactive contributors, and preserve the P4 actor-inclusion contract. The sum of positions remains zero. `BalanceView.totalExpenses` still excludes settlements; `remaining` is the sum of positive net positions, and `items` contains the complete net positions. The wire DTO is unchanged. Current reads and explicit history bounds use the same semantics, including zero and historical lifecycle reconstruction. Membership status is current, not historically versioned.

P5.2 exposes the complete projection through a Finance-private in-segment read capability usable by both the Balance API and P5.3b archival. Agree the capability before implementing either consumer; it accepts the locked group's current revision for archival, includes inactive actors' financial contributions and reads within the caller's transaction. No nested independent transaction, public HTTP call, cached projection or second balance formula may establish archival eligibility. All financial writers serialize on the same root; the archival balance check and state change therefore cannot race an expense or settlement mutation. All positions must individually be zero, not merely sum to zero. An exact `remaining == 0` is equivalent under conservation; do not treat unavailable or invalid projections as settled.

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

Close/reopen require the admitted caller's active Finance actor and scoped Group administrator attestation. Archive additionally requires fresh authoritative administrator evidence from the existing published `GroupAuthorizationPort.verifyCurrent(groupId)` before entering the Finance transaction. Verify admitted identity/group and administrator role; denial or unavailability fails closed, without falling back to an older attestation. The port provides point-in-time Group evidence, not an IAM freshness check, authorization lease or distributed transaction. Declare only the required published Group/authorization interfaces in Finance's Modulith dependencies and verify module boundaries; do not bypass the published API. No Group SQL or authority call while the Finance lock is held. P4.5 supplies the common admission/error handling, not a second authorization infrastructure.

All lifecycle mutations compare a required **expected group-head revision** (zero permitted) against the locked current head. Unlike entity mutations, an intervening financial change requires a new review/confirmation. Under the existing Finance root lock validate readiness, caller actor, allowed transition and head; for archive also evaluate the P5.2 complete balance projection. Advance one revision, update the materialized `groups.state` and append `subject=group`, `kind=update`, `new_state=<result>` atomically. The root store extension must preserve its caller-owned segment/lock contract. `previous_state` is derived from the preceding lifecycle entry or initial `open`, and the current state equals the most recent lifecycle result after activation. No lifecycle operation rewrites existing financial records. Expected business rejections (including stale head) and confirmed rollback leave the prior state, head and journal intact. A failed commit attempt can have an uncertain outcome, including terminal archival; reconcile through authorized reads rather than infer rollback or automatically retry.

## REST and frontend handoffs

Extend the [binding P4 REST contract](phase-4-foundation.md#api-and-frontend-coordination) and existing authenticated Finance adapter rather than create a separate client. Paths use `G = /api/finance/v1/groups/{groupId}`. P4's UUID spelling, 16-character lowercase hexadecimal signed-int8 revision tokens, constituent JSON integer validation, arbitrary-precision aggregate Money decimal strings, Snapshot/ActorRef, non-cacheable responses, error/recovery and admission contracts remain binding. `maxRevision` is an optional bound on financial reads, with identical semantics to P4; no bound on current `GET G/actors`. Lifecycle expected revision is a group token and may be zero, whereas expected entity versions are positive.

| Method and path | Request | Success |
| --- | --- | --- |
| `GET G/settlements` | Optional `maxRevision` | `200 SettlementList` |
| `GET G/settlements/{settlementKey}` | Optional `maxRevision` | `200 SettlementDetail` |
| `POST G/settlements` | `SettlementInput` | `201 SettlementMutationResult` |
| `PUT G/settlements/{settlementKey}` | `CorrectSettlementInput` | `200 SettlementMutationResult` |
| `DELETE G/settlements/{settlementKey}?expectedRevision=R` | Required expected entity revision | `200 SettlementMutationResult` |
| `POST G/transitions` | `LifecycleInput` | `200 Snapshot` (committed head and resulting state) |

The following DTOs extend the existing P4 wire types; names are illustrative, field names and representations establish the handoff. Positive amounts use the existing bounded numeric codec (`ExpenseMinor` in P4); no currency or author supplied in mutation inputs.

```typescript
interface Settlement {
    key: Uuid;
    revision: Revision;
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

A successful lifecycle acknowledgment is the Snapshot of the committed transition itself: `groupId` equals the requested group, `revision` is the exact checked successor of `expectedRevision` (including zero to one), and `state` equals `newState`. Construct the result within the operation and return it only after commit; a separate unbounded post-commit read may observe another writer and is not the acknowledgment. The consumer verifies these request/response correlations using exact revision arithmetic. A malformed or mismatched success leaves the outcome uncertain and requires authorized reconciliation, not automatic retry.

List/detail actor sets include the referenced parties and caller if replicated, without duplicate identities. Effective-state lookup of absent/deleted reports returns not found. The existing journal adds a variant to its discriminated union (common revision, actorId and createdAt remain unchanged):

```typescript
{
    subject: "settlement";
    kind: "create" | "update" | "delete";
    settlementKey: Uuid;
    senderId: Uuid;
    recipientId: Uuid;
    amountMinor: ExpenseMinor;
}
```

Journal payloads come from the exact version referenced by the FK, including deletion tombstones, not from current effective Settlement state. Preserve the complete descending journal prefix and existing expense/group variants. P5.1c and P5.4a coordinate the journal provider and strict subject codec; update fixtures and decoding/response correlation tests, not the generic authentication transport. P5.2 extends `/balances` without changing the DTO.

Integrated MVP acceptance requires the migrated P5.1a schema, P5.1b mutations, P5.1c Settlement-aware journal provider, P5.2 complete balance provider and compatible P5.4a frontend together. A P4-only balance provider returns semantically incomplete positions once settlements exist, even if its DTO and zero-sum invariant remain valid; a P4-only journal consumer rejects the new subject. Intermediate WIP branches or deployments may expose partially implemented contracts, and this requirement does not block independent development, review or merge. Such a partial vertical is not accepted as complete. Once Settlement records exist, reverting to expense-only read providers is not a valid data-preserving operational rollback. No separate compatibility mechanism for already-running P4 browser tabs is required for the MVP.

Use the existing typed `ProblemDetail`/attestation challenge and uncertainty conventions. Settlement-not-found, expected-version conflict, caller-not-party, invalid amount/party, inactive/missing caller, non-writable lifecycle, stale group-head, invalid transition and unsettled archival are distinct outcomes. P5.1b/c and P5.3 agree concrete codes/statuses and fixtures with P5.4 owners in their task specifications before independent implementation; retain P4's existing readiness/actor/admission meanings and non-disclosing authorization boundary. Ordinary field errors use the existing validation mapping. Stale versions/head require a user-reviewed reload, not automatic substitution or resubmission. An ambiguous mutation outcome requires reconciliation through authorized reads. No client-side role hint or cached balance is authoritative. Authority unavailability is a retryable service failure (not a permission denial); only explicit safe pre-effect recovery is allowed by the common protocol.

The Settlement form loads current `/actors` (all retained actors, including inactive) and current detail when correcting. It allows a choice of direction relative to the admitted active caller and a distinct same-group counterparty; former members are secondary, visibly marked choices. Expense form eligibility stays unchanged. Resolve display identities through P4's existing shared profile resolution/`FinanceIdentity` presentation; current organizational roster alone is insufficient. Lifecycle controls use current role and financial state/head as UI hints, display terminal archive confirmation and outstanding-balance rejection, and rely on the server for authority and exact archival eligibility. If an empty activated group is archived, expected revision zero is valid.

## Shared historical workspace and expense history

P5.4c owns a single shared revision selection integrated into the existing workspace/`FinancialReadContext` and static-export-compatible URL/query navigation. No explicit bound means current mode; an explicit `maxRevision` selects historical read-only mode even if it equals the latest head. Propagate the same bound to expense and Settlement lists/details, balances and journal; the resolved group state and coordinate describe that financial snapshot. Each response is internally snapshot-consistent, and explicit bounds align financial facts across views; current unbounded requests may observe different committed heads. Actor activity and authorization are current, not historical. Do not use a historical actor status or lifecycle to authorize writes. In historical mode suppress mutation controls and prevent form/command dispatch, including direct route navigation; backend commands still independently check current authorization, state and revision. Returning to current clears the bound and reloads current data. Journal prefix navigation must permit returning to the head, not trap the user in an earlier prefix. Revision zero is selectable; invalid/future bounds fail predictably rather than silently falling back.

Financial views own only their requested projection and transient interaction state. After a successful correlated mutation, reload the relevant authoritative view and replace its resource state; ordinary not-found results use normal view handling. P5.4c removes the existing cross-request mutation-acknowledgment consistency checks, retained revision watermarks and acknowledgment-driven recovery redirects in the Expense workspace, and coordinates the same model with P5.4a/b. A prior mutation must not determine whether a later current or historical projection is valid. The provider owns committed read-after-write consistency: a fresh unbounded read started after a successful mutation acknowledgment must observe that commit or a later committed snapshot. The consumer retains wire and request/response correlation, transient success notifications, explicit uncertain-outcome reconciliation, draft/conflict handling and cancellation or suppression of superseded requests. Historical navigation must not display stale mutation notices or allow a response for a previous bound to replace the selected view. Update the existing acknowledgment-specific frontend tests and reconcile the [frontend architecture](../../architecture/frontend.md) and [development guidance](../../development/frontend.md) when this refactoring is implemented; the existing P4 implementation is not changed by this planning contract.

Expense-specific history is part of the MVP. Reuse the journal and existing timeline component to present the selected logical Expense's creation, edits and deletion with author, timestamp and revision. Filter by subject and logical key; the complete journal is sufficient for the small MVP workload. A dedicated targeted query is optional if the individual task establishes a need. Selecting an event can navigate the shared revision context to inspect effective state; at deletion the Expense is absent from effective detail, but its journal entry remains available. Do not invent a live version from a tombstone or require an exact-version endpoint, consecutive per-entity version numbers or field-level diffs. The timeline must remain usable from the journal for a deleted expense and respect the selected bound and scoped admission.

## Cross-team handoffs and acceptance

The backlog owns sequencing; these are the integration capabilities that enable parallel work. Approved API/port fixtures permit implementation before providers land, not a substitute for real provider acceptance. Changes to shared contracts require P5.0 coordination/review.

| Boundary | Provider → consumer | Shared deliverable |
| --- | --- | --- |
| Monetary types | P4.2a → P5.1a/b, P5.2 | Finance-owned payment domains and exact bounded constituent contract; coordinate migration/generated metadata with P4.1a. |
| Schema | P4.1a + P4.2a → P5.1a → P5.1b/c, P5.2 | One owner for Settlement table/journal extension; real migrated database and generated metadata before dependent persistence acceptance. |
| Writes | P3.1/4 + P4.1b → P5.1b, P5.3a/b | Shared root lock, checked revision allocator and single in-segment journal append; P5.1b owns the typed Settlement append/adapter extension coordinated with P4.1b; P5.3a owns lifecycle store extension. |
| Read/query | P4.3a → P5.1c | Effective-state selection and exact journal reference projection; one journal provider. |
| Balance | P4.3b → P5.2 → P5.3b | One complete in-segment exact net-position projection, including former actors, reusable for the locked archival guard. |
| Authority | P2.5/P4.5 → P5.1b/c, P5.2, P5.3 | Scoped admission, active caller eligibility for writes; Group administrator attestations and fresh archive verification outside the Finance segment. |
| Settlement API | P5.1b/c → P5.4a/c | Agreed DTOs, journal subject extension, errors and fixtures; coordinate deploy compatibility. |
| Lifecycle API | P5.3a/b → P5.4b | Shared transitions command, group-head tokens, archive guard and typed failures. |
| Workspace | P5.4c → P5.4a/b and P4 views | One revision context/URL, read-only policy and authoritative resource replacement; P5.4c owns acknowledgment simplification and coordinates shared client, codecs and workspace shell. |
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
| API/consumer | P4 and P5 journal variants and exact amounts/revision tokens round-trip; reject malformed/mismatched responses, including lifecycle acknowledgment group, exact successor (zero to one included) and state. A subsequent writer does not change the acknowledged transition. Typed denial, conflict, actor lag and uncertain-outcome handling through shared transport. |
| Committed read-after-write | With real providers, initiate fresh unbounded reads after successful correlated Expense/Settlement create, correct and remove acknowledgments and lifecycle transitions. Relevant detail/list, balance, journal and lifecycle projections reflect the acknowledged commit or a later committed snapshot, including absence after removal. Reads already in flight before acknowledgment are outside this guarantee; superseded-response protection remains consumer-owned. Coordinate coverage with P4/P5 query owners at P5.4d; no cross-request consumer watermarks. |
| Historical UI | Select revision zero and intermediate revisions across all views; historical mode never dispatches writes even at explicit head. After a correction/removal, navigate to an earlier bound in the same workspace and back to current: render the requested authoritative projection without prior-acknowledgment rejection, redirects or stale notices; superseded requests cannot replace it. Preserve mutation response correlation, normal not-found handling, current permissions and timeline deletion entries without effective-state resurrection. |
| Deployed journey | Multi-account expense, former-member repayment, correction/deletion, close/reopen, settlement to zero, archive and historical reconstruction through actual ingress. Verify that committed settlements affect both journal and exact current/historical balances with all P5 providers and compatible frontend present; partial WIP integration is not acceptance. Reuse P4.4c smoke/acceptance harness, record human review and manual acceptance. |

The [P5 backlog](../tasks/backlog.md#phase-5---settlements-and-financial-lifecycle-vertical-slice) tracks work ownership and review gates. P5.0 approval establishes the shared contract, not implementation acceptance.
