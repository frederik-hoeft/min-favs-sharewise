# Phase 4 design handoff: Expenses, history and balances

**Status:** Approved shared schema and domain design (P4.0). The REST contract below is the required provider handoff. The P4 frontend consumer and fixtures implemented the revised monetary and revision representations from [P3.3](../tasks/p3.3-fixed-unit-accounting/plan.md); that task also supplies the pure Java accounting model and revision codec. The P5.4 consumer extends this contract as described in the [P5 foundation](phase-5-foundation.md#rest-and-frontend-handoffs). The physical schema of `finance.expenses`, `finance.allocations` and `finance.change_records` described below is implemented (P4.1a), and so is the shared in-segment write capability for it (P4.1b, [specification](../tasks/p4.1b-shared-writes/specification.md)). P4.2 implements the bounded payment domains and the expense mutation routes ([specification](../tasks/p4.2-expense-mutations/specification.md)). P5.1a extends the physical schema with Settlement history; the P4 schema reference below describes the original Expense and Group subject contract, superseded for the current journal by the [P5 schema extension](phase-5-foundation.md#p5-schema-extension-financechange_records). P4.3a implements the expense, actor and journal read routes in the shapes of the P5 read contract ([specification](../tasks/p4.3a-expense-queries/specification.md)). P5.1b/c supplies the Settlement mutation and query extensions through the same ledger, snapshot and journal mechanisms; see the [P5 foundation](phase-5-foundation.md). P4.3b and P5.2 implement the complete Expense and Settlement balance read through a single [balance provider](../../architecture/persistence.md#balance-projection). The frontend's authorization integration (P4.5) and live provider conformance (P4.4c) remain separate acceptance obligations. This document owns the shared schema, domain invariants and integration guarantees. The [backlog](../tasks/backlog.md#phase-4---expenses-history-and-balances-vertical-slice) owns task sequencing, ownership and acceptance gates. Individual implementation tasks retain their own specifications and reviews.

**Audience:** Owners of Finance persistence, expense mutations, financial projections, frontend integration and the subsequent Settlement vertical. Read this with the [Phase 3 foundation](phase-3-foundation.md), [conceptual domain model](../../data-model-design.md), [transaction architecture](../../architecture/transactions.md), [persistence architecture](../../architecture/persistence.md), [security design](../../stack/security.md) and [frontend architecture](../../architecture/frontend.md).

## Scope and provenance

P4 establishes three Finance-owned tables (`expenses`, `allocations`, `change_records`), expense creation/correction/removal, revision-aware expense and balance queries, and the corresponding user-facing workflows. Existing `finance.groups` and `finance.actors` retain their P3 schema and contracts. Settlement operations and lifecycle mutation workflows belong to P5; P4 reserves the journal representation for lifecycle changes without implementing those operations. Percentage splits, attachments, currency management and elaborate history comparison UI are outside the P4 MVP scope. Backend reads support explicit revision bounds; P4.4b presents the current change journal, with interactive historical selection and expense-specific history deferred to P5.4. P4.4a/b may merge independently of P4.4c live integration and acceptance.

| Marker | Source / authority | Used for |
| --- | --- | --- |
| **DEC** | P4.0 decisions captured in this handoff and the backlog, pending human approval | Unified revisions, payer-only mutations, equal/fixed strategies, COW, participant eligibility, scope reduction |
| **DOM** | [Conceptual domain model](../../data-model-design.md) | FinancialGroup consistency boundary, stored allocations, logical identity, immutable financial history, balance semantics |
| **ER** | [Authoritative yEd ERD](../../assets/er-data-model.pdf) and the P4 diagram reviewed during planning | Table/column names, physical keys, types, nullability and enum choices |
| **P3** | [Phase 3 foundation](phase-3-foundation.md) | Actor identity, root lock, financial revision allocation, monetary unit, authorization separation |
| **REC/PG** | Reconciliation rationale and PostgreSQL mapping in this handoff | Constraint enforcement, indexing, transaction semantics and integration details |

The yEd PDF is the single authoritative visual ERD, providing the technical model and its principal structural constraints. The column tables and invariants in this foundation complement it with mandatory structural constraints (including journal CHECK constraints), domain rules and integration guarantees intentionally omitted from the drawing for readability. Implementations must satisfy both artifacts; omission from the ERD does not make a requirement optional. The earlier [Twin Peaks relational sketch](../../assets/data-model-versioned.svg) provides design provenance, not a competing physical schema.

## Shared identity and revision model

A logical Expense is identified by `(group_id, key)`. Its immutable version is identified by `(group_id, key, revision)`. The application generates the key once at creation using the [shared UUIDv7 generator](../../architecture/persistence.md#logical-identity-generation), then retains it for every correction and deletion. A version's `revision` is the FinancialGroup's allocated financial revision, not an independently incremented expense counter. Versions of one logical entity are strictly increasing but need not be consecutive. The same coordinate system applies to future Settlement versions and journal entries, so no per-entity counter or revision translation is required.

Every committed financial mutation allocates exactly one group revision and appends exactly one ChangeRecord. Committed group revisions are consecutive from 1 through the current head, without rollback gaps; individual entity versions and filtered histories need not be consecutive. In P4/P5 a mutation affects one Expense, one Settlement or the group's business lifecycle. The Expense version PK expresses logical version identity independently of this operation cardinality; `UNIQUE(group_id, revision)` expresses the current one-version-per-operation policy within the Expense table. The shared journal PK and transactional write protocol enforce aggregate-wide ordering across subjects. Neither membership synchronization nor `provisioning → open` allocates a financial revision.

Expense and Settlement correction/removal compare the caller's expected revision with the latest live version of the **affected logical entity**, not `groups.current_revision`. Unrelated group changes therefore do not cause false edit conflicts. P5 lifecycle mutations instead compare the expected group-head revision (zero permitted) with the locked current head, as defined in the [P5 lifecycle contract](phase-5-foundation.md#financial-lifecycle). Revision tokens are opaque to clients; timestamps and UUID order do not establish financial order.

The schema below describes the implemented constraints. P4.1's initial migration created the tables; P4.2's follow-up Flyway migration `V202612010910__finance_payment_domains` converted the monetary columns to the shared bounded payment domains of the [P5 monetary contract](phase-5-foundation.md#shared-monetary-storage-contract) without changing the stored representation. No revision storage change is required.

## P4 schema reference: `finance.expenses`

Each row is one complete immutable version of an Expense, including deletion tombstones. The group and logical key are stable across revisions; the payer is immutable in the MVP. All columns are NOT NULL unless explicitly nullable. Types `bignatural0` and `bignatural1` reuse the P3 signed `int8` nonnegative/positive constraints or equivalent column checks.

| Column | PostgreSQL type and constraints | Provenance / why it exists |
| --- | --- | --- |
| `group_id` | `uuid`; first part of PK; FK → `finance.groups(id)` | **DOM, ER, P3:** Aggregate ownership and shared prefix of group-local FKs. |
| `key` | `uuid`; second part of PK; no default | **DEC, DOM, ER:** Stable logical Expense identity, generated explicitly once and copied unchanged. No separate physical row UUID. |
| `revision` | `bignatural1`; third part of PK | **DEC, P3, ER:** Financial revision assigned by the shared group-local allocator; identifies the exact version. |
| `payer_id` | `uuid`; composite FK `(group_id, payer_id)` → `actors(group_id, user_id)` | **DOM, DEC, ER:** The actor who paid; same-group integrity, distinct from general journal authorship. Caller is the payer in the MVP. |
| `name` | `varchar(128)`; CHECK `length(btrim(name)) > 0` | **ER, DEC:** User-visible required expense label. Application validation rejects blank names. |
| `description` | `varchar(1024)` nullable | **ER, DEC:** Optional user-visible description, versioned with the Expense. |
| `total_amount_minor` | `payment_minor1` (positive `int8`, at most 2147483647) | **DOM, P3, ER:** Exact positive total in the fixed implicit MVP minor unit. |
| `split_strategy` | `finance.split_strategy` enum (`equal`, `fixed`) | **DEC, DOM, ER:** Preserves the chosen input strategy for display and editing. No percentage feature or percentage column. |
| `deleted` | `boolean DEFAULT false` | **DOM, ER:** Complete COW tombstone; historical versions remain available. |

`PRIMARY KEY (group_id, key, revision)` and `UNIQUE (group_id, revision)` supply the initial indexes. The PK supports group-scoped logical history and latest-version lookups; additional indexes require a demonstrated query need. Expense timestamps belong to the corresponding ChangeRecord, not a second independent timestamp source.

## P4 schema reference: `finance.allocations`

One materialized participant share per Expense version. Allocations are immutable children of that version; the participant set reconstructs the equal-split input, and stored amounts reconstruct fixed-split input. The stored shares are authoritative for historical accounting.

| Column | PostgreSQL type and constraints | Provenance / why it exists |
| --- | --- | --- |
| `group_id` | `uuid`; first part of PK and both composite FKs | **P3, ER:** Common group scope enforces that the expense and participant belong to the same Finance aggregate. |
| `expense_key` | `uuid`; second part of PK | **DEC, DOM, ER:** Logical Expense identity; explicit rather than relying on uniqueness of the revision alone. |
| `expense_revision` | `bignatural1`; third part of PK | **DEC, DOM, ER:** References the exact immutable parent version. |
| `participant_id` | `uuid`; fourth part of PK | **DOM, ER:** FinancialActor receiving the share, retained even after departure. |
| `amount_minor` | `payment_minor0` (nonnegative `int8`, at most 2147483647) | **DOM, P3, ER:** Materialized nonnegative share; zero is valid, including when equal-split rounding produces zero. |

`PRIMARY KEY (group_id, expense_key, expense_revision, participant_id)` prevents duplicate participants. The composite FK `(group_id, expense_key, expense_revision)` references `expenses(group_id, key, revision)`; `(group_id, participant_id)` references `actors(group_id, user_id)`. No surrogate Allocation ID, percentage input, cross-context FK or independent lifecycle is needed. Do not physically cascade deletion of financial history.

Every Expense version has at least one allocation and its shares sum exactly to the positive expense total, including complete deletion versions. A payer may also be a participant. These aggregate invariants are enforced by the shared transactional write operation and P3.3's exact arithmetic, not by an ordinary row-local PostgreSQL CHECK over other rows. Equal shares and remainder distribution follow the deterministic P3.3 contract; fixed shares are provided explicitly, nonnegative and sum to the total. Do not use floating-point calculations or recalculate stored historical allocations.

## P4 schema reference: `finance.change_records`

One immutable entry per committed financial revision, shared by Expense, future Settlement and financial lifecycle operations. Explicit subject and operation discriminators encode intent independently; nullable payload columns are constrained by the declared subject. This intentional row-local redundancy enables direct type dispatch and named structural checks without depending on another record for discriminator consistency.

| Column | PostgreSQL type and constraints | Provenance / why it exists |
| --- | --- | --- |
| `group_id` | `uuid`; first part of PK; FK → `groups(id)` | **DOM, P3, ER:** Group-local journal ownership. |
| `revision` | `bignatural1`; second part of PK | **DEC, DOM, ER:** Unique position in the financial history, shared with the affected version. |
| `subject` | `finance.change_subject` enum (`expense`, `group`) | **DEC, ER:** Declared subject, selects required payload and legal operation kinds. P5 extends this enum for settlements. |
| `kind` | `finance.change_kind` enum (`create`, `update`, `delete`) | **DEC, ER:** Operation, independent of subject; group state transitions are `update`. |
| `actor_id` | `uuid`; composite FK `(group_id, actor_id)` → `actors(group_id, user_id)` | **DOM, ER:** Modifying actor; retained historical authorship. Equals payer for MVP expense operations, but not necessarily for other subjects. |
| `created_at` | `timestamptz DEFAULT now()` | **DOM, ER, PG:** Diagnostic operation timestamp, not the ordering authority (transaction-start semantics as in P3). |
| `expense_key` | `uuid` nullable | **DEC, DOM, ER:** Logical subject key; composite FK `(group_id, expense_key, revision)` → `expenses(group_id, key, revision)`. |
| `new_state` | `finance.group_state` nullable | **DEC, DOM, ER:** Resulting financial lifecycle state for a group update. Previous state is derived from the earlier transition or the initial `open` baseline. |

`PRIMARY KEY (group_id, revision)` prevents duplicate journal positions. The nullable Expense FK uses PostgreSQL `MATCH SIMPLE`, allowing `expense_key` to be NULL for group updates; the subject constraints make the reference mandatory for Expense changes. `MATCH FULL` would incorrectly reject the partially NULL group-update reference.

The following are mandatory row-local invariants (constraint names and SQL formulation are adapter/migration details):

| Subject | Expense key | New state | Allowed kinds |
| --- | --- | --- | --- |
| `expense` | Required | NULL | `create`, `update`, `delete` |
| `group` | NULL | Required, not `provisioning` | `update` |

Enforce payload validity and subject/kind compatibility as separate named CHECK constraints. Both discriminators are NOT NULL; the checks must reject unexpected enum/payload combinations, not accidentally accept SQL UNKNOWN for an invalid required field. The P4 migrations do not introduce a Settlement table, field or FK. The current schema includes the [P5.1a extension](phase-5-foundation.md#p5-schema-extension-financechange_records), with a nullable `settlement_key`, exact version FK, expanded subject enum and exclusive-payload checks.

An Expense journal entry references exactly the version created by its operation. Conversely, every committed Expense version must have exactly one journal entry, with the corresponding operation kind and deletion flag (`delete` iff `deleted=true`). A `create` establishes a previously absent logical key; `update` and `delete` require an existing live version. The journal FK alone does not enforce the reverse existence or these cross-row invariants. The shared atomic write protocol enforces them; do not introduce circular FKs solely for reverse existence in the MVP.

For an activated group, financial revision zero represents the initial `open` business state. Historical lifecycle at revision R is the latest group update at or before R, or `open` if none exists. `groups.state` is the materialized current state; future P5 lifecycle operations validate the transition against that locked row, update it, allocate the revision and append the new state atomically. No `previous_state` column is needed. Technical provisioning is excluded from this historical timeline; a provisioning root is not represented as an activated group at revision zero.

## Mutation, authorization and failure contracts

The Finance application operation authorizes access through the [verified, Group-issued, session-bound attestation policy](../../architecture/distributed-authorization.md). The actor projection is not the authorization authority; an authorized reader need not have a replicated FinancialActor. A monetary mutation additionally requires an existing, active caller actor and an `open` FinancialGroup. Never provision actors or roots from a user request or arbitrary UUID. No Group-owned SQL or synchronous Group lookup inside the Finance transaction. Caller identity comes from the verified primary credential, never from a caller-selected payer or journal actor ID. A stale attestation remains subject to the existing bounded-validity policy; local actor eligibility is a distinct check.

| Operation | Shared business contract |
| --- | --- |
| Create | Caller is payer. Generate a new logical key; all participants must be existing active actors in the group. |
| Correct | Caller is original payer; payer/key unchanged. Require expected revision of latest live version and a complete valid replacement. Previously referenced former participants may remain or have their shares corrected. Newly introduced participants must be active, including a former participant removed from the immediately preceding version and later reintroduced. |
| Remove | Caller is original payer; require expected revision of latest live version. Append a complete deleted version with its preceding allocations, without requiring historic participants to become active. |
| Read | Valid scoped authorization, not actor existence/activity. Authorized Group members may inspect the complete retained financial history, including revisions predating their membership, subject to the existing attestation validity policy. Retained former-member actor identity alone grants no access. Preserve historical payer/participant references and balances even for departed actors. |

The participant checks belong to the application/domain operation, not just the HTTP adapter. Membership eligibility is the accepted Finance projection under the shared root lock; the system does not claim zero-lag authoritative participant state. A newly added member can read before their actor replicates, but a mutation needing that actor must fail predictably until replication. A departed payer cannot mutate while inactive; rejoin restores eligibility subject to current authorization. There is no payer-transfer or administrative override in the MVP.

All expense mutations use the same group-local operation boundary:

1. Verify scoped authorization and syntactic input; begin one physical `Transactions` segment for the mutation.
2. Lock the existing Finance group using P3.1b/P3.4's shared protocol; check lifecycle, actor eligibility, latest logical version and expected revision under that lock.
3. Validate complete replacement state and shares. Reuse P3.3 pure allocation logic when split inputs change. Display-only edits copy persisted shares exactly, without recalculation or revalidating retained former actors as newly added participants.
4. Allocate the next group financial revision through the [P3.4 root-store capability](phase-3-foundation.md#p34-financial-revision-contract), passing the current locked snapshot. Use the returned `FinancialRevision` for the immutable Expense and all its allocations, then append its ChangeRecord at the same coordinate. The shared persistence capability participates in the caller's segment and never starts a nested or independently committed segment.
5. Commit all effects together and return the committed logical key/version. Rejection, conflict or overflow must not commit a partial mutation; confirmed rollback after any failure leaves no new committed version, allocations, journal entry or counter increment. A failed commit attempt can have an uncertain outcome; do not infer rollback or retry automatically.

Every successful edit, including name/description changes, is a financial-domain revision even if balances do not change. Full COW preserves historical labels and allocations; no separate metadata history or structurally shared allocation set is introduced. A deletion is terminal for that logical Expense in the MVP; a new expense requires a new key. No in-place updates of historical Expense/Allocation/ChangeRecord rows.

Distinguish typed unauthorized/forbidden, absent/not-ready, invalid input, stale-version conflict and infrastructure failure through the existing application result and HTTP ProblemDetail conventions. Unauthorized callers must not learn group or expense existence. A missing actor is an eligibility/not-ready outcome, not grounds for refreshing IAM credentials or implicitly creating a row. The exact error codes and HTTP paths are defined in the [shared REST contract](#api-and-frontend-coordination); do not expose successful results before physical commit. An ambiguous transport failure after dispatch is not permission to automatically retry creation (a separate idempotency-key feature is not assumed).

## Read and accounting contracts

Effective-state projections share one selection rule: for each logical key in the group, select the greatest version revision at or before the requested committed group revision, then exclude its tombstone. Filtering `deleted=false` before latest-version selection incorrectly resurrects removed records. Latest Expense detail uses this rule at the current group revision.

Journal entries identify the exact immutable subject version, including deletion versions; inspecting such a version, if exposed, must not substitute an earlier live version or confuse a deletion tombstone with effective state. The complete history remains persisted. P4.3a exposes the effective expense list and detail, the group journal and the per-expense history of the P5 read contract; exact-version inspection is not exposed, and a separate exact-version operation or endpoint is not an MVP requirement. Version references use the existing logical key and group revision, not independent entity version numbers; journal timestamps can supply human-readable history labels. No current-row flag, balance cache or second history engine is required.

The [P3 lifecycle/readiness contract](phase-3-foundation.md#lifecycle-versus-replication-readiness) applies before resolving any financial snapshot: after scoped authorization, a missing or provisioning root yields a not-ready result, regardless of revision. An activated revision-zero root is a valid empty financial snapshot. An omitted revision selects the current committed group revision. An explicit revision must be between zero and the group's current revision inclusive; invalid/future revisions are rejected predictably. A response includes the resolved group revision. Read the revision and all contributing data from a single consistent database snapshot (one SQL statement or suitable transaction isolation); independent read-committed statements are not a snapshot. Use targeted database-side projections via Finance-owned ports, not aggregate graph loading. Current and historical queries can be developed against invariant-preserving fixtures before the mutation service is available.

The [domain balance formula](../../data-model-design.md#current-balances) reduces in P4 to paid expense totals minus assigned stored shares. Aggregate contributions without multiplying expense totals by their allocation count. Include all currently active actors, retained actors with financial contributions in the effective snapshot (even if their net balance is zero), and the replicated caller if present. Membership itself is not versioned by the financial revision; do not claim to reconstruct past organizational rosters or their zero-balance actors; keep this distinction explicit in historical results. Group balances sum to zero. At activated revision zero the expense total, remaining amount and all actor balances are zero; replicated zero-balance actors are allowed. Provider tests verify both invariants, journal prefix completeness and consistent snapshots; consumers do not recompute these invariants during response decoding. Use exact PostgreSQL `numeric` for aggregation and intermediate arithmetic (widen before any potentially overflowing operation); map jOOQ `BigDecimal` results through `toBigIntegerExact()` or an equivalent exact converter to Money. Fractional results violate the integer-minor-unit contract and fail observably. Treat an empty sum according to the zero projection contract, not as an arbitrary missing value. There is no fixed-width aggregate ceiling; do not narrow sums to int8 or round through floating point. Actual implementation resource limits must fail explicitly rather than wrap or truncate. Constituent reads use checked conversion to ExpenseAmount; P4.2 validates its bound before inserting. The combined P4.3b/P5.2 provider includes signed Settlement contributions (`sent - received`) using the same revision and snapshot without matching them to expenses or recalculating allocations.

## API and frontend coordination

**P5 evolution:** The following wire contract describes P4. The [P5 read contract](phase-5-foundation.md#rest-and-frontend-handoffs) replaces the Expense entity revision field with nested change metadata, extends journal entries with compact subject-specific payloads and requires dedicated Expense and Settlement history endpoints. P4.3a serves these P5 shapes for the Expense and group subjects, including the Expense history endpoint, and P5.1c extends the same query provider with Settlements. P4 write, accounting, admission and revision semantics remain binding.

The following required wire contract is derived from the approved P4.4a/b consumer specification and its implemented adapter and REST fixtures. P4.2 owns the mutation routes, P4.3a the expense, actor and journal reads, and P4.3b the balance read. The three mutation routes are implemented: they require a matching Group membership attestation and answer its absence with the standard challenge protocol. P4.3a's read routes are implemented in the P5 shapes described above; the joint P4.3b/P5.2 balance route implements the unchanged BalanceView shape with both monetary subjects. P4.5 completes the frontend's authorization integration and its live and deployed acceptance. Incompatible changes require shared contract review; P4.4c verifies live conformance. The DTOs describe operation-specific projections rather than persistence rows.

### Routes and operations

Paths are relative to the existing `/api` ingress and use the Finance namespace `/finance/v1/groups/{groupId}` (abbreviated `G` below). UUIDs use canonical lowercase hyphenated spelling. `maxRevision` is an optional query parameter on all revision-aware financial reads; `expectedRevision` is the required entity version on correction/removal. Do not send a request body with GET or DELETE. All responses are JSON except existing authorization/error protocol handling; protected responses are non-cacheable. The external URL prefix is `/api/finance/v1/groups/{groupId}`. Correction and removal require a positive entity version. The actor endpoint intentionally has no revision parameter: membership status is current and is not financially versioned.

| Method and path | Request | Success |
| --- | --- | --- |
| `GET G/expenses` | Optional `maxRevision` | `200 ExpenseList` |
| `GET G/expenses/{expenseKey}` | Optional `maxRevision` | `200 ExpenseDetail` |
| `GET G/actors` | None (current actor eligibility) | `200 ActorList` (current financial head/state and actors) |
| `POST G/expenses` | `ExpenseInput` | `201 ExpenseMutationResult` |
| `PUT G/expenses/{expenseKey}` | `CorrectExpenseInput` | `200 ExpenseMutationResult` |
| `DELETE G/expenses/{expenseKey}?expectedRevision=R` | Required `expectedRevision` | `200 ExpenseMutationResult` |
| `GET G/balances` | Optional `maxRevision` | `200 BalanceView` |
| `GET G/history` | Optional `maxRevision` | `200 JournalView` |

**API-01:** Reads require scoped admission independently of FinancialActor existence. After authorization, missing/provisioning root returns typed not-ready; activated revision zero is valid. Omission of `maxRevision` selects the current committed revision. Explicit bounds resolve exactly to that committed group coordinate, including zero; malformed, negative or future revisions are invalid. Return the resolved group revision and financial lifecycle at that coordinate. For each logical expense select the latest version at or before that bound, then exclude deleted versions. A missing/deleted expense in the authorized group returns not found. Journal reads return the complete group-wide prefix from the resolved revision down to 1 (empty at zero), using the exact referenced version for label projection; a tombstone may appear in journal but not effective list/detail. This task does not require an exact-version inspection endpoint. Use one consistent database snapshot for all financial facts within each response. Membership is not financially versioned; actor status in responses is explicitly current as observed by the provider snapshot, even at historical bounds. Actor list is always current and includes the current financial head/state and retained actors so the UI can distinguish inactive from not-yet-replicated without loading the expense ledger. Its current actor status is not versioned by that head; it does not claim complete synchronization with Group Management or take a financial revision bound.

**API-02:** Write commands are operation DTOs, not editable persistence entities. Derive payer/author from the verified caller, scope every key and actor to the group, require an active caller and open root, and enforce original payer for correction/removal. Validate active creation participants and correction's preceding-version retention policy. Under the shared group lock, compare expected revision with the affected latest entity version, not the group head. A successful operation returns only after committed atomic allocation of one revision, insertion of a complete immutable version/allocation set and journal append. All business rejection paths leave those effects unchanged; a failed write cannot reserve a committed revision. Unrelated entity mutations do not spuriously conflict. Stale live versions return conflict; if the logical expense is no longer live, return expense-not-found and retain enough client-side context to explain removal. No idempotency key is assumed.

Expense creation and correction validate raw name/description using the [shared Unicode text policy](../../stack/security.md#human-readable-text-validation) (`shared.validation.UnicodeTextValidator`) before trimming can hide unsupported characters. Normalize using Java `String.strip()`: the single-line name is required, contains at least one letter or number and has at most 128 normalized Unicode code points; the optional description permits LF/CRLF and has at most 1024 normalized code points, with an empty normalized description stored as `null`. Reject unsupported text through field errors rather than stripping or rewriting characters. Test normalized limits, supplementary letters, unsupported symbols, default-ignorable/bidi controls and invalid raw whitespace on the authoritative provider.

### Wire DTOs

**API-03:** The following TypeScript-like declarations describe JSON, not the domain classes. All listed properties are required except explicit query omissions; nullable values are sent as JSON `null`. Expense totals and allocations use JSON integer numbers in `0..2147483647`, with totals strictly positive. Providers reject noninteger JSON tokens, quoted numbers and out-of-range values without lossy coercion; JavaScript consumers check the decoded numeric value is an exact safe integer in the appropriate bounded range. `MoneyDto.amountMinor` is a canonical signed ASCII base-10 integer string: `0` or nonzero digit followed by digits, optionally prefixed with `-` for negative values (no `-0`, leading zeros, plus sign, whitespace, exponent or fractional form). Money has no fixed-width aggregate limit and no currency property; EUR remains implicit for all financial amounts. Every financial revision token uses exactly 16 lowercase ASCII hex digits representing the nonnegative signed int8 coordinate in big-endian order (first digit `0..7`, no prefix). Zero is valid for group snapshots/bounds, not entity versions or expected entity write revisions. P5 lifecycle commands use an expected group-head revision, for which zero is valid. This representation applies equally to query parameters and JSON fields. Ordering of canonical tokens is ordinal lexicographic; decimal labels are presentation only. DTO names are illustrative; field names and representations are binding. Unknown enum/subject values fail predictably rather than being misinterpreted. Structural decoding, representation checks and correlation remain distinct from provider-owned business validation.

```typescript
type Uuid = string;
type Revision = string;              // exactly 16 lowercase hex digits, first 0..7
// Version is a Revision greater than zero.
type ExpenseMinor = number;          // integer 0..2147483647
interface MoneyDto {
    amountMinor: string;             // canonical signed arbitrary-precision integer
}
type Instant = string;               // ISO 8601 timestamp with offset

type FinancialState = "open" | "closed" | "archived";
type SplitStrategy = "equal" | "fixed";
type ActorStatus = "active" | "inactive";

interface Snapshot {
    groupId: Uuid;
    revision: Revision;              // resolved group revision, not entity version
    state: FinancialState;           // lifecycle at revision
}

interface ActorRef {
    userId: Uuid;
    status: ActorStatus;             // current Finance projection, not historical
}

interface ActorList extends Snapshot {
    items: ActorRef[];
}

interface Allocation {
    participantId: Uuid;
    amountMinor: ExpenseMinor;
}

interface ExpenseSummary {
    key: Uuid;
    revision: Revision;              // positive expense version
    payerId: Uuid;
    name: string;
    description: string | null;
    totalAmountMinor: ExpenseMinor;          // positive
    splitStrategy: SplitStrategy;
    participantCount: number;        // positive safe JSON integer
}

interface ExpenseList extends Snapshot {
    items: ExpenseSummary[];         // descending revision
    actors: ActorRef[];               // referenced payers and caller if replicated
}

interface ExpenseDetail extends Snapshot {
    expense: ExpenseSummary & { allocations: Allocation[] };
    actors: ActorRef[];               // all referenced actors and caller if replicated
}

type ExpenseInput = {
    name: string;
    description: string | null;
    totalAmountMinor: ExpenseMinor;
} & (
    | { splitStrategy: "equal"; participantIds: Uuid[] }
    | { splitStrategy: "fixed"; allocations: Allocation[] }
);

type CorrectExpenseInput = ExpenseInput & { expectedRevision: Revision };

interface ExpenseMutationResult {
    groupId: Uuid;
    key: Uuid;
    revision: Revision;              // committed entity and group revision
}

interface BalanceView extends Snapshot {
    totalExpenses: MoneyDto;             // nonnegative
    remaining: MoneyDto;                 // nonnegative; sum of positive balances
    items: (ActorRef & { balance: MoneyDto })[];
}

type JournalEntry = {
    revision: Revision;              // positive, exact subject version coordinate
    actorId: Uuid;
    createdAt: Instant;
} & (
    | { subject: "expense"; kind: "create" | "update" | "delete";
        expenseKey: Uuid; expenseName: string }
    | { subject: "group"; kind: "update"; newState: FinancialState }
);

interface JournalView extends Snapshot {
    items: JournalEntry[];           // descending revision
}
```

**API-04:** `ExpenseList` and `ExpenseDetail` carry minimal actor status for determining action availability without depending on an additional current actor request. Their actor sets contain the referenced identities and caller if replicated, with no duplicate IDs; a missing caller is not an implicit active actor. `ActorList` supplies the complete current set for participant choice and is loaded for forms. It is not a historical snapshot and can change without financial revision movement. A detail/form load cannot guarantee the actor set remains valid through submission. A new expense loads current actor choices, which also supply readiness, lifecycle and caller eligibility; a direct link must work without earlier route data or fetching the entire ledger. Correction loads current detail and current actor choices. Failure to load either prevents submission. The frontend may display independently authorized detail where safe; an atomically admitted correction form can instead fail as a whole with a retry or return path. Terminal admission denials clear protected data. If the actor projection reports a newer financial head, that alone is not an edit conflict; the expected entity revision remains the one from detail. Current lifecycle from actor choices controls form availability. Server authority is not weakened by these UI hints. If future historical UI is added, writes must be unavailable for an explicit bound regardless of the returned state.

**API-05:** All expense and journal keys are scoped to the group. The provider guarantees distinct actor/expense/participant IDs, version bounds, count consistency, positive expense totals, nonnegative shares and exact allocation conservation. Provider balance projections have unique actor IDs, exact sum zero, a remaining amount equal to the sum of positive positions, and nonnegative aggregate totals. Provider journal projections preserve complete revision order and valid subject/kind combinations. Verify these semantic guarantees in provider tests. The frontend adapter checks wire structure and representation (including subject/kind discriminators), response `groupId`, requested logical key where present, resolved bound and mutation acknowledgment correlation, following the [frontend validation guidelines](../../development/frontend.md#validation-at-frontend-boundaries). It neither revalidates the business invariants nor calculates authoritative balances from client expense records. A malformed or mismatched response must not trigger writes based on guessed/defaulted values. `BalanceView.items` includes every currently active actor (including zero) and retained actors with financial contribution in the effective snapshot, even if their net position is zero. Include the caller if replicated, regardless of status or contribution; other inactive actors with no effective contribution may be omitted. Historical actor inclusion is explicitly not a historic roster. The caller's personal net position is its corresponding row when present; absence means its actor has not replicated, rather than an invented zero balance. P5 adds settlement contributions without changing `balance` semantics. Journal labels are sourced from exact immutable expense versions using the existing journal FK, not the latest effective expense. No profile names or organizational role fields are stored in or supplied by Finance.

### Example create and correction

An equal expense of EUR 10.00 for two actors transmits a positive total in minor units. The server derives payer and allocates stored shares.

```json
{
    "name": "Lunch",
    "description": null,
    "totalAmountMinor": 1000,
    "splitStrategy": "equal",
    "participantIds": [
        "00000000-0000-4000-8000-000000000001",
        "00000000-0000-4000-8000-000000000002"
    ]
}
```

A correction of that logical expense (with current entity revision 7, even if unrelated operations advanced the group head) switches to a fixed split. Zero remains an explicit allocation.

```json
{
    "expectedRevision": "0000000000000007",
    "name": "Lunch",
    "description": "Corrected allocation",
    "totalAmountMinor": 1000,
    "splitStrategy": "fixed",
    "allocations": [
        { "participantId": "00000000-0000-4000-8000-000000000001", "amountMinor": 1000 },
        { "participantId": "00000000-0000-4000-8000-000000000002", "amountMinor": 0 }
    ]
}
```

The mutation result returns the stable logical key and committed revision, not an uncommitted allocation preview. Reload the relevant view to obtain the authoritative version and shares. A subsequent operation may have changed or removed the record; display the returned effective state or handle not found normally. The [P5 workspace contract](phase-5-foundation.md#shared-historical-workspace-and-entity-history) supersedes the P4 cross-request acknowledgment checks in the P5.4 preparation increment: retain operation-local mutation-response correlation and transient user feedback, but do not validate later projections against retained mutation acknowledgments. The preparation increment preserves the P4 wire contract.

### Example balance projection and revision bounds

The response contains Money objects even when a value fits in an ordinary integer. The resolved revision and every revision query/body token share the same encoding; for example `GET G/balances?maxRevision=0000000000000100` selects decimal revision 256. A removal with expected entity version 7 uses `DELETE G/expenses/{expenseKey}?expectedRevision=0000000000000007`. The maximum token is `7fffffffffffffff`; `8000000000000000` is outside the domain. The example below illustrates a large group aggregate (a possible projection after many expenses, not a single expense).

```json
{
    "groupId": "00000000-0000-4000-8000-000000000003",
    "revision": "0000000300000000",
    "state": "open",
    "totalExpenses": { "amountMinor": "18446744073709551614" },
    "remaining": { "amountMinor": "500" },
    "items": [
        { "userId": "00000000-0000-4000-8000-000000000001", "status": "active", "balance": { "amountMinor": "500" } },
        { "userId": "00000000-0000-4000-8000-000000000002", "status": "active", "balance": { "amountMinor": "-500" } }
    ]
}
```

### Errors, authorization and recovery

**API-06:** Use the existing HTTP `ProblemDetail` mapping, machine-readable `code` and field errors (not message-text parsing). The following Finance codes/statuses are required; existing IAM/Group admission and attestation challenge codes remain owned by the shared protocol. Field errors use the existing `{ field, code, message }` entries; field paths are request-property names (`name`, `description`, `totalAmountMinor`, `splitStrategy`, `participantIds`, `allocations`) and indexed nested paths such as `allocations[1].amountMinor`. Unknown field paths appear as form-level errors rather than being dropped. No protected resource information appears in unauthorized failure bodies. For valid authenticated requests, scoped membership denial uses the common P4.5 non-disclosing policy; not-ready and domain-specific not-found results are emitted only after admission. The frontend classifies by status/code, handles unknown errors safely and does not treat an arbitrary 401/403 as permission to refresh or replay.

| HTTP | Required code or existing class | UI behavior |
| --- | --- | --- |
| 400 | `validation_failed` (existing validation mapping) | Retain draft, map errors to field/step; malformed input is not a retryable outage |
| 400 | `finance_invalid_revision` | Reject invalid/future read bound; no fallback to current without explicit choice |
| 401/403/404 | Existing primary/supplementary authorization protocol and non-disclosing admission denial | Shared recovery only as documented; terminal denial clears inaccessible data and disables actions |
| 404 | `finance_expense_not_found` | Detail not available; edit/delete reports disappeared expense and preserves draft only while still admitted |
| 409 | `finance_group_not_ready` | Finance initialization pending; retry read, not an empty ledger |
| 409 | `finance_actor_not_ready` | Caller or requested actor not yet present; reload choices/eligibility and preserve draft |
| 409 | `finance_actor_inactive` | Caller or requested actor no longer eligible; refresh choices, explain restrictions, require correction of draft |
| 409 | `finance_group_not_open` | Reload state, show read-only; no retry mutation until eligible |
| 409 | `finance_expense_version_conflict` | Retain draft, load latest expense, show explicit reconciliation; no automatic revision replacement |
| 403 | `finance_payer_required` | Caller is not original payer; reload detail, remove write actions, retain only permitted data |
| 500 | `finance_aggregate_out_of_range` (if exact aggregate cannot be represented) | Show unavailable financial data; never truncate, wrap or present a partial total |
| 5xx, network, invalid response | Existing infrastructure/transport errors | Retry reads explicitly; uncertain mutations require reconciliation, never blind replay |

**API-07:** A stale correction keeps the draft and the original revision for comparison; reload latest authorized detail, explain conflict and allow the user to discard/restart or explicitly rebase their complete draft onto the newly displayed version after reviewing changes. Revalidate retained former-actor eligibility against the latest committed version before allowing re-submit. A stale removal requires a new confirmation against current detail. A missing/deleted expense cannot be corrected or removed by retry. No automatic overwrite, silent revision substitution or resubmission. If Finance admission is denied (including an ambiguous non-disclosing 404), clear inaccessible Finance projections and drafts rather than presenting them as retryable; use a message that does not distinguish absent resources/providers from denied access; revalidate the organizational workspace through its owner if Group membership may have been lost. Only the Group workspace admission result controls whether the organizational aside remains visible. Missing current Finance caller actor does not imply loss of read access. When a transport failure, cancellation after dispatch, unparseable success or server error leaves commit outcome uncertain, explicitly say the result is unknown, refresh the authoritative list/detail/history as appropriate, and let the user decide what to do next; a matching name/amount is not proof of a particular creation. Do not present an automatic create retry or generate a new operation with identical contents without user confirmation. Shared transport pre-dispatch authorization recovery is allowed only as specified by the existing protocol.

Use the [existing authenticated workspace/API boundary](../../architecture/frontend.md#browser-api-boundary) and [shared attestation acquisition and recovery](../../architecture/distributed-authorization.md#frontend-recovery-and-session-lifetime). Feature components do not manage JWTs, session identities or refresh. Reuse the static-export-compatible Group workspace route and [shared IAM profile resolution and identity presentation](../../architecture/frontend.md#user-profile-resolution-and-presentation). Resolve the distinct actor IDs referenced by Finance, including departed actors in historical records, rather than restricting name resolution to the current Group roster. Use collision-aware secondary identifiers in participant selections and confirmations, with safe fallback labels on missing or unavailable profiles. Finance retains authoritative actor IDs and does not read IAM/Group tables or introduce its own authentication coordinator. The UI submits inputs and displays persisted amounts; server validation and allocation remain authoritative. Handle loading, no expenses, not-ready/actor lag, permission denial, conflicts and transport errors explicitly. P4.4a/b implement current expense, balance and journal views; historical navigation belongs to P5.4. The frontend does not contain a production fixture fallback. Live integration and deployed acceptance belong to P4.4c.

## Cross-team handoffs and acceptance

The backlog defines the implementation order. The REST and accounting contracts allow provider implementation without waiting for frontend integration. Fixtures establish consumer behavior; provider-owned PostgreSQL/HTTP checks and P4.4c establish live integration acceptance.

| Boundary | Provider → consumer | Shared deliverable |
| --- | --- | --- |
| P3 root/actors/revision | P3.1/2/4 → P4.1–4.3 | Shared root lock and allocator in the same transaction; projected actors, no second lock or competing sequence. |
| Accounting | P3.3 → P4.2, P5 | [Binding P3.3 accounting contract](phase-3-foundation.md#p33-accounting-contract) and shared vectors; no percentage dependency. |
| Persistence | P4.1a → P4.1b/P4.2/P4.3 | One migration owner, exact composite identities, generated metadata as required, journal constraints; no competing DDL. |
| Constituent bounds | P4.2a → P4.2b/P4.3 | Follow-up migration to bounded payment domains on existing int8 columns; verify constraint boundaries and generated metadata freshness. Coordinate P5.1a; no change to P4.1 scope. |
| Financial writes | P4.1b → P4.2a/b, P5 | Shared in-segment atomic persistence/journal capability; mutations own business validation and transaction outcome, not a duplicate write protocol. |
| API authorization | P2.5 → P4.2/P4.3/P4.4 | Real verified attestations and shared frontend transport; live authorization acceptance in P4.5 and P4.4c. |
| Query/API | P4.3 → P4.4 and P5.2 | Consistent revision-qualified projections; P4.3b and P5.2 supply one complete balance implementation. |
| Frontend | P4.2/P4.3 + P2 Group workspace → P4.4 | Shared REST contract, implemented consumer and fixture evidence from P4.4a/b; live integration, deployed smoke and manual multi-account acceptance in P4.4c. |

P5 design can start once P4.0's revision/journal contracts are agreed; Settlement persistence extends the journal after P4.1a's migration (coordinate migration ordering), and its operations depend on the common write/revision boundary, not the completed expense UI. The joint P4.3b/P5.2 provider implements the shared balance query contract for both monetary subjects; no second accounting projection is required. The [P5 foundation](phase-5-foundation.md) specifies bilateral Settlement authority, lifecycle authorization/archival and historical workspace contracts, subject to P5.0 approval. Any proposed deferral of lifecycle operations or history UI beyond the existing MVP commitment needs explicit human scope approval.

### Shared integration scenarios

These are acceptance obligations, not executed tests. Unit/property tests establish pure arithmetic and operation validation; PostgreSQL Integration/E2E tests establish actual constraints, committed atomicity, consistent snapshots and locking. HTTP and browser tests verify authorization and live frontend handoffs.

| Scenario | Required evidence |
| --- | --- |
| Schema/subject constraints | Reject wrong-group actor/expense FKs, duplicate participants, invalid revision/amount/name (including first constituent above 2147483647), invalid discriminator/payload/kind; allow valid group journal payload with nullable Expense FK. |
| COW and conservation | Equal/fixed creation, zero shares, complete corrections/deletion, description-only copy, positive totals and exact conserved shares; old rows unchanged. No percentage requests accepted. |
| Authorization/replication | Cross-group or mismatched credentials fail closed; non-payer mutation denied; attested reader without actor permitted on an activated root, including pre-join history; former actor without valid scoped authorization denied; mutation without active payer rejected; new expenses reject former participants; corrections retain former participants per approved policy. |
| Conflicts and concurrency | Same-entity racing edits with identical expected revision yield one winner; unrelated expenses do not spuriously conflict; projection and financial mutation share root lock; different groups do not share a global lock. |
| Atomic failure | Inject failure after revision allocation and after partial persistence/journal work; committed counter, versions, allocations and history remain unchanged. Verify commit completion, not just rollback-only fixtures. |
| Readiness | Authorized business operations reject missing/provisioning roots; an activated revision-zero root returns a valid empty financial snapshot. Unauthorized callers receive no existence/readiness information. |
| Historical queries | Reconstruct creation/correction/deletion at selected revisions, including zero and gaps between entity versions; no resurrection from early tombstone filtering; stored shares used; reads remain snapshot-consistent during concurrent writes. Any exposed version inspection distinguishes exact journal references (including deletion versions) from effective-state lookup; separate exact-version inspection is not required in P4. |
| Balance correctness | Include retired actors' contributions, no double counting, exact sum zero, aggregates beyond int8 and exact numeric mapping; P5 verifies Settlement contributions at the same revision. |
| Browser/API integration | Authorized user creates, edits and removes own expense, sees current balances and basic history, handles conflict and replication lag through the shared client. P4.4c requires live Group attestation and deployed static frontend smoke; no simulated provider substitutes for vertical acceptance. |

The [P4 backlog](../tasks/backlog.md#phase-4---expenses-history-and-balances-vertical-slice) tracks review and ownership. P4.0 approval does not approve individual implementation specifications or establish that these features already exist.
