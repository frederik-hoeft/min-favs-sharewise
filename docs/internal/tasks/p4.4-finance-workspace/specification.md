# P4.4: Expense, balance and history workspace

**Status:** Target-state specification approved by the task owner. The owner additionally assigned P4.4 authority to define the P3.3 consumer accounting contract; the binding rule in M-04 below is recorded for review with the implementation plan. Concrete API contracts remain subject to joint P4.0/P4.2/P4.3/P4.5 agreement. Neither this document nor a mock implementation establishes live Finance integration.

**Scope:** P4.4a (expense workflows) and P4.4b (balance overview and basic change journal). Read with the [P4 foundation](../../integration/phase-4-foundation.md), [P3 foundation](../../integration/phase-3-foundation.md), [domain model](../../../data-model-design.md), [frontend architecture](../../../architecture/frontend.md), [distributed authorization architecture](../../../architecture/distributed-authorization.md), [design foundation](../../../design/sharewise-design-foundation.md), [frontend development guide](../../../development/frontend.md) and [backlog](../backlog.md#phase-4---expenses-history-and-balances-vertical-slice). Those documents own the shared architecture and financial invariants; this specification defines the consumer requirements and proposed concrete HTTP handoff.

## 1. Scope and ownership

The group workspace is the entry point for financial activity. Group Management supplies the organizational workspace and membership, IAM supplies authenticated identity and profile resolution, and Finance supplies its own financial lifecycle, actors, immutable expenses, allocations, journal and net balances. The frontend composes these projections without assuming that organizational membership, financial eligibility and authorization are equivalent.

| Slice | User-visible deliverable | Provider dependencies |
| --- | --- | --- |
| P4.4a | Expense ledger, detail, three-step creation/correction, removal and recovery | P4.2a/b, P4.3a, P3.3, P4.5 |
| P4.4b | Net balance overview and basic revision-ordered change history | P4.3a/b, P4.5 |

Both slices can be exercised against the same approved REST fixtures without waiting for the real Finance provider. They share monetary types, the typed Finance API adapter, route/context composition, actor presentation and problem handling. Balance/history views must not depend on expense editor internals. No backend migrations, generated SQL metadata, settlement operations, group lifecycle mutation, payment execution, percentage/weighted splitting, attachments, currency management, individual contribution analytics, pairwise debts or settlement suggestions are implemented by this task.

**Scope decision (S-01):** The History tab displays the committed change journal only. Expense detail contains a non-actionable expense-history placeholder. Interactive historical revision selection, historical mode banners, comparison and per-expense history inspection are deferred; read contracts remain revision-aware. This narrows the existing P4.4b backlog requirement by the task owner's explicit direction. Reconcile the backlog and P4 handoff after specification approval, including where deferred UI work is tracked (proposed P5.4). Backend historical-read obligations are unchanged.

## 2. Workspace composition and navigation

**UI-01:** Retain the P2 `GroupWorkspaceLayout`, generic `ApplicationShell`, `GroupWorkspaceContext`, responsive aside/Drawer, breadcrumbs, current Group Information and existing theme. The center workspace exposes Expenses, Balances and History in that order. Expenses replaces the overview placeholder and is the default when following existing group links. Group Information remains current organizational information; a Finance error must not replace a successfully authorized Group Information view unless access to the group itself is lost. No second application sidebar or separate Finance workspace.

| Static route (all under `/app/groups/view`) | Required query | Behavior |
| --- | --- | --- |
| `/app/groups/view` | `id` | Expenses; default tab |
| `/app/groups/view/expenses/detail` | `id`, `expenseKey` | Expense detail |
| `/app/groups/view/expenses/new` | `id` | New expense |
| `/app/groups/view/expenses/edit` | `id`, `expenseKey` | Correct expense |
| `/app/groups/view/balances` | `id` | Balance overview |
| `/app/groups/view/history` | `id` | Journal |

**UI-02:** Reuse/extend `lib/navigation/group-routes.ts` for typed/static link construction and breadcrumb composition. Validate UUID query identifiers before issuing requests. Preserve group ID in all links, ancestor breadcrumbs, browser navigation and authentication return paths. Mark Expenses active on detail/form routes; do not generate dead intermediate breadcrumbs for the `/expenses` segment (link to the expense list). Keep form steps local to the form rather than separate routes. Successful creation/correction navigates to the committed expense detail, removal to the ledger. Cancel returns to the originating list/detail; leaving a dirty draft within application navigation requires confirmation. Drafts are not persisted across reload/session change. No dynamic Next.js server route or server-only API proxy is required for static export.

**UI-03:** Use Mantine primitives and existing theme tokens, spacing, icons and focus conventions. Desktop uses the existing aside; intermediate/mobile view uses its Drawer and the central region's available width. Use accessible compact rows rather than wide overflowing tables; actions and form controls remain usable at narrow widths. Local section navigation uses accessible links with an active-page indication. Provide loading, empty, retryable and terminal error states per resource. Keep status text and sign meaningful without reliance on color alone. Verify light/dark/system appearance and keyboard/focus behavior in a real browser. Preserve the Quiet clarity visual language: indigo for interaction, existing semantic status tokens for financial directions and errors; avoid independent accent palettes.

## 3. Frontend responsibilities and data flow

**AR-01:** Add a domain-first `core/finance/` boundary (models, Money/Currency, split calculation, Finance API and error classification). A shared `useFinanceApi` composition hook supplies a session-scoped `FinanceApi` using `useAuthenticatedApis().api`, consistent with `useGroupsApi`. The typed adapter owns canonical routes, DTO encoding/decoding and conversion at the HTTP boundary. Use `lib/api` for HTTP, timeouts, challenge-driven attestation acquisition, IAM recovery and cancellation. Feature components do not manage credentials or implement their own transport or retries.

**AR-02:** Compose a small Finance read context containing group ID and optional `maxRevision` under the group workspace. Keep it a typed parameter rather than creating a global mutable revision store; in P4.4 its bound is always omitted by user-facing routes. Future revision selection can supply this context to all relevant queries. Organizational membership and actor eligibility are current, not historically reconstructed. Do not expose a user-selectable revision via URL in this scope. Financial queries must report the actual resolved revision and lifecycle; when a view combines independently loaded financial projections, pin subsequent reads to the first resolved revision or request a coherent combined projection. After a successful write, invalidate/reload affected current views from the provider, not optimistic local accounting. Do not compare revision strings lexicographically or derive the next revision client-side.

**AR-03:** Resource ownership follows the route/view boundary. Reuse existing group resource, profile and exclusive-operation patterns where suitable. Abort superseded reads; suppress results from old group, expense, revision or session contexts (including late response parsing/profile lookup/mutation completion). Reset drafts and financial data when the group or authenticated lifetime changes; same-session bearer rotation must not discard the draft. Never adopt a replacement session for an in-progress workflow. Do not put protected projections or draft content in persistent browser storage or cacheable static assets.

**AR-04:** Use the Finance actor user UUID as identity, not Group membership ID, display name or array index. Resolve distinct referenced IDs via `useUserProfiles` at the view boundary, including departed actors and journal authors. Reuse `UserIdentity`, `UserAvatar` and collision-aware secondary identifiers for consequential selection, detail and confirmation. Fall back to safe identity labels when a profile is unavailable; name-resolution failure does not invalidate financial records. Actor status comes from Finance's current projection and must not be inferred from IAM name resolution or Group role. Do not join provider schemas or issue per-row profile requests.

```mermaid
flowchart TD
    GW[Group workspace and current organizational context] --> V[Finance route views and form draft]
    V --> F[FinanceApi and exact domain models]
    V --> I[Shared IAM profile resolver]
    F --> A[Session-scoped authenticated API facade]
    I --> A
    A --> T[Shared HTTP transport and recovery]
    T --> P[Finance REST provider or isolated fixture]
```

## 4. Monetary value objects and split calculation

**M-01:** Define immutable frontend `Money` and `Currency` value objects. `Money` holds an exact signed `bigint` minor amount; `Currency` owns code, display symbol, minor digits and locale-aware formatting. One immutable application-wide currency instance (`EUR`, `€`, two minor digits) is the default for all Money values. Do not expose per-expense currency selection or transmit a currency field; P3 uses a single implicit denomination. Currency metadata has one owner. Use `Money` for expense totals, allocations, previews and signed balances, with pure arithmetic/comparison operations as needed. Zero and negative Money are valid general values; operation-specific constructors/validators enforce positive totals, nonnegative allocations and expense bounds. Do not silently mix currencies, round submitted input, convert through floating point or use JavaScript `number` for monetary values. Formatting must preserve all minor digits and sign even above `Number.MAX_SAFE_INTEGER`; parse user input as text into exact minor units. Keep draft text (including temporarily invalid input) separate from valid Money objects. Use a locale-appropriate display convention and accept a documented, unambiguous two-decimal input format (proposed decimal point with digits and no grouping for the initial English UI); reject exponent notation, excess fractional digits, negative expense inputs, empty required values and out-of-range values. Zero is valid for an explicitly selected fixed share.

**M-02:** Use canonical decimal integer strings at the JSON boundary, not JSON numbers or serialized classes. Individual expense totals and shares fit signed `int8` (`0` to `9223372036854775807`, total strictly positive); balances and aggregate totals may exceed that range and require exact signed arbitrary-precision representations. Financial revisions are nonnegative signed-64-bit group coordinates (entity versions positive), represented as a separate opaque token type; only exact equality and validated ordering/bounds are needed. See section 7 for wire types. All decoding is explicit; reject malformed or contradictory projections as unavailable rather than displaying a partial or incorrect monetary value. The backend remains responsible for authoritative input and aggregate validation.

**M-03:** Separate pure strategy calculation/validation from React. A typed, strategy-specific input contract accepts a fixed Money total, unique immutable actor UUID set and configuration, and returns a validated allocation preview or typed validation issues. A discriminated union and exhaustive dispatch are sufficient for equal/fixed; adding a strategy entails an independent calculator and editor, not changes throughout the form. No generic plugin system is needed. The parent owns the draft and stable inputs; a strategy editor receives those inputs and emits its configuration, not requests or authoritative accounting. Equal requests transmit participants only; fixed requests transmit explicit shares. Persisted allocations, not client-side recomputation, are authoritative for detail, history and balances.

**M-04:** P4.4 defines the cross-language accounting contract; P3.3 implements it in Java and P4.4 implements its equivalent preview in TypeScript. Both are pure, independent of HTTP, persistence, authorization and current membership. Inputs are a positive total in signed-64-bit minor units, a nonempty distinct set of canonical lowercase UUIDs, and either equal strategy (no additional input) or fixed strategy (exactly one explicitly supplied nonnegative signed-64-bit share per selected UUID). Reject invalid totals, malformed IDs, duplicate IDs, missing/extra fixed shares and nonconservation; validate the sum with exact arithmetic, including when a malicious input sum exceeds int8. Return either a complete allocation for each selected actor, including zero, or typed validation issues; never a partial allocation. The canonical result order is ascending UUID lexical order (ASCII lowercase hyphenated representation), independent of input order. Do not use Java UUID signed comparison or locale collation. For equal, divide total by participant count in integer arithmetic; assign one extra minor unit to the first `total mod count` UUIDs in that order. Fixed preserves the supplied amounts exactly. No floating-point conversion, percentage or weighted splits. The wire strategy contract in API-03 remains unchanged. P3.3 may choose idiomatic Java type names and validation-result structure, but must preserve these observable semantics and pass the same language-neutral vectors as the frontend. The shared vectors will be checked in during phase A of the [plan](plan.md), including the exact expected results and invalid cases. EUR and two minor digits are fixed for the MVP. If a correction leaves total, strategy, selected actors and fixed amounts semantically unchanged, show stored allocations unchanged and submit complete equivalent inputs. The server copies stored shares for metadata-only changes; a changed split is recalculated by the server. A preview is nonauthoritative until the server confirms the persisted result, not a provisional rounding rule.

## 5. P4.4a: Expense workflows

### Expense ledger and detail

**EX-01:** Show a compact ledger ordered by effective expense version revision descending (deterministic modification order), with name, payer identity, amount and optional participant count. Provide client-side case-insensitive search over name and description of the loaded collection; distinguish no results from empty ledger. A journal timestamp, if shown, is labeled as last changed, never payment date. A row is an accessible link to detail. Add expense is prominent when the caller can create; while actor eligibility is unavailable or inactive, explain why writes are unavailable and offer a retry when applicable. The initial MVP uses complete group-scoped collections; pagination is a future contract change if volume warrants it.

**EX-02:** Detail shows name, description, total, immutable payer, split strategy, version and persisted allocations (including zero shares and former actors), with an allocation total. The expense-specific history link/section is a labeled non-interactive placeholder, not a dead navigation target. Edit and removal (overflow action with confirmation) are offered only for the original payer when the current financial root is open and the caller's Finance actor is active. Administrator role is not a payer override. Revalidate at submission on the server. Deletion confirmation identifies the expense and warns that it leaves the current ledger while retained history remains. Successful deletion is terminal for that key. Do not optimistically remove it before the committed response.

### Embedded three-step wizard

**EX-03:** Create and correct use a shared `ExpenseForm` with a visible metadata section and embedded Mantine `Stepper` (or equivalent accessible responsive representation), preserving one draft across steps. Name is required, nonblank, at most 128 characters; optional description at most 1024 characters; use the existing text policy for hints and backend validation authority. Total is required and strictly positive in minor units. Payer is shown but never editable or caller-selected in a command. The form never auto-submits through Enter on participant search or step navigation. The primary action changes from Next to explicit create/save; Back is available on steps 2/3. Earlier completed steps are reachable without losing valid draft state; unvalidated future steps cannot be skipped.

| Field | 1. Participants | 2. Configure split | 3. Review |
| --- | --- | --- | --- |
| Name, description | Editable | Editable | Read-only |
| Total | Editable | Read-only | Read-only |
| Payer | Read-only | Read-only | Read-only |
| Participants | Editable | Fixed input | Read-only |
| Strategy/configuration | Not shown | Editable | Read-only |
| Allocation preview | Not required | Strategy-specific | Read-only |

**EX-04:** Step 1 presents a searchable Mantine `MultiSelect`, using `renderOption`/`renderPill` and shared identity presentation; prefer native components, falling back to `Combobox`/`PillsInput` if accessibility or selection behavior requires it. Options contain display names, avatars and disambiguating identifiers; selection is UUID-based, client-side filtering includes secondary identity labels. Select all/deselect all operate on eligible actors, not just the current search matches, with at least one selection required to proceed. Creation defaults to all active Finance actors selected (including caller); payer may be excluded. Inactive actors cannot be newly selected. Correction initializes from the effective persisted version; former participants from that version may be retained, adjusted or removed according to the P4.0 policy. They are labeled former and may be reselected within the same unsaved draft if they were present in the authoritative initial version; after a committed removal from the preceding version, they may not be reintroduced unless active. Do not omit a retained actor when its profile cannot resolve. Organizational members missing from Finance are not selectable; if observed, indicate replication lag without claiming that the root is fully caught up. Server validates the latest eligibility under its lock.

**EX-05:** Step 2 exposes a Mantine `Select` with equal (default for creation) and fixed strategies. The selected strategy mounts an independent editor with frozen total and participant set. Equal shows calculated per-actor shares and conserved sum. Fixed displays a text-compatible monetary input per actor, total allocated and signed remaining amount, with explicit zero supported and over/under-allocation blocking Next. Use exact arithmetic; choose `NumberInput` only if verified to preserve text/minor precision across the supported range, otherwise use `TextInput`. Strategy-specific calculations and validation are pure and independently testable. The parent owns inputs, step progression and command submission. Keep configuration when moving Back with no constraint change or editing metadata. On participant-set change, remove departed draft entries, preserve unchanged fixed inputs and initialize newly selected shares as unset; changed total revalidates fixed inputs without automatically redistributing them. Equal recomputes when allocation inputs change. Switching strategies may restore that strategy's draft, but it must be reconciled against current frozen constraints before progression. No stale allocation may survive an incompatible input change.

**EX-06:** Step 3 reviews complete metadata, payer, strategy, selected identities and every exact preview share, including zero, and shows the sum. Submit only a valid complete draft through the domain adapter, at most one in-flight mutation per form. Correct includes the original loaded entity revision, not the current group revision; it submits a complete replacement with no payer transfer. Disable incompatible actions while pending. Field errors map back to the relevant step with the draft retained and focus directed to the issue. Server-confirmed results replace preview data; after ambiguous failure, do not treat the preview as committed. A metadata-only correction preserves the existing allocations exactly (M-04).

## 6. P4.4b: Balance and journal views

**BH-01:** Balances displays authoritative signed net group positions, not independently payable pairwise debts. P4 computes `paid totals - assigned stored shares`; P5 extends the same projection with `settlements sent - settlements received`. A positive balance is owed money overall, a negative balance owes money overall, zero is settled. No bilateral payment claim is implied. Pairwise contribution history may later provide transparency without becoming a second authoritative balance model. Suggested settlements are a future derived recommendation, not an outstanding debt graph.

**BH-02:** Show the caller's net balance prominently, total effective group expenses, remaining amount to settle (sum of positive net positions), and compact per-actor rows with shared identity presentation, direction labels and signed amounts. Diverging bars may visualize magnitude using a shared zero-centered scale and exact ratios converted only for bounded visual widths; never use visual approximations for displayed amounts. Handle all-zero scales and an empty ledger. Include active zero-balance actors and former actors with financial contributions; identify former actors with current projection status. A caller not yet replicated can still read; show an explicit no-actor/not-yet-available personal state, not an invented zero balance. Group net positions sum exactly to zero; group aggregate totals are authoritative server projections, not recomputed from expense list pages. Reserve conceptual space for P5 recommendations, without rendering a nonfunctional settlement feature.

**BH-03:** History displays journal entries newest revision first, with subject label, operation, actor identity, timestamp and revision. An expense label is the name from the exact version referenced by the journal, including deletion tombstones; corrections must not rename past entries. Group-state events use their resulting state. Render human-readable operation labels and dates/times; timestamps are not ordering authority. Initial revision zero is an empty journal, not a fabricated change event. The view handles empty state and errors independently of the expense editor. No revision picker, snapshot links, time-travel banner, historical comparisons or exact-version inspection in this release. Design the DTO as a discriminated subject/kind union so P5 can extend it without introducing a second journal model.

## 7. Proposed shared REST contract

The following is the proposed wire contract for the P4.2/P4.3 providers and P4.4 consumers. It derives from the P4 foundation's composite identity, stored allocations, actor projection and journal references, rather than exposing database rows directly. Approval freezes these routes, exact types, status codes and fixture semantics together; any incompatible change returns to shared contract review. P4.5 integrates the real authorization policy using the standard challenge protocol. No new credential format is introduced.

### Routes and operations

Paths are relative to the existing `/api` ingress and use the proposed Finance namespace `/finance/v1/groups/{groupId}` (abbreviated `G` below). UUIDs use canonical lowercase hyphenated spelling. `maxRevision` is an optional query parameter on all revision-aware financial reads; `expectedRevision` is the required entity version on correction/removal. Do not send a request body with GET or DELETE. All responses are JSON except existing authorization/error protocol handling; protected responses are non-cacheable.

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

**API-01:** Reads require scoped admission independently of FinancialActor existence. After authorization, missing/provisioning root returns typed not-ready; activated revision zero is valid. Omission of `maxRevision` selects the current committed revision. Explicit bounds resolve exactly to that committed group coordinate, including zero; malformed, negative or future revisions are invalid. Return the resolved group revision and financial lifecycle at that coordinate. For each logical expense select the latest version at or before that bound, then exclude deleted versions. A missing/deleted expense in the authorized group returns not found. Journal reads include all entries at or before the bound, using the exact referenced version for label projection; a tombstone may appear in journal but not effective list/detail. This task does not require an exact-version inspection endpoint. Use one consistent database snapshot for all financial facts within each response. Membership is not financially versioned; actor status in responses is explicitly current as observed by the provider snapshot, even at historical bounds. Actor list is always current and includes the current financial head/state and retained actors so the UI can distinguish inactive from not-yet-replicated without loading the expense ledger. Its current actor status is not versioned by that head; it does not claim complete synchronization with Group Management or take a financial revision bound.

**API-02:** Write commands are operation DTOs, not editable persistence entities. Derive payer/author from the verified caller, scope every key and actor to the group, require an active caller and open root, and enforce original payer for correction/removal. Validate active creation participants and correction's preceding-version retention policy. Under the shared group lock, compare expected revision with the affected latest entity version, not the group head. A successful operation returns only after committed atomic allocation of one revision, insertion of a complete immutable version/allocation set and journal append. All business rejection paths leave those effects unchanged; a failed write cannot reserve a committed revision. Unrelated entity mutations do not spuriously conflict. Stale live versions return conflict; if the logical expense is no longer live, return expense-not-found and retain enough client-side context to explain removal. No idempotency key is assumed.

### Wire DTOs

**API-03:** The following TypeScript-like declarations describe JSON, not the domain classes. All listed properties are required except explicit query omissions; nullable values are sent as JSON `null`. Numeric strings are canonical ASCII base-10: `0` or nonzero digit followed by digits; signed values may additionally use a leading `-` for negative numbers (no `-0`, leading zeros, plus sign, whitespace, exponent or fractional form). Revisions and individual amounts obey signed `int8` bounds, with positive versions/totals and nonnegative shares. Signed aggregate values are arbitrary precision within the provider's documented exact supported range; the consumer must not assume signed `int8` bounds for them. UUID, enum, discriminator, amount, revision and required-field validation occur at the boundary before use; DTO names are illustrative TypeScript names, field names are the proposed wire spelling. Unknown enum/subject values fail predictably rather than being misinterpreted.

```typescript
type Uuid = string;
type Revision = string;              // canonical nonnegative int8
// Version is a Revision greater than zero.
type Minor = string;                 // canonical nonnegative int8
type AggregateMinor = string;        // canonical signed arbitrary-precision integer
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
    amountMinor: Minor;
}

interface ExpenseSummary {
    key: Uuid;
    revision: Revision;              // positive expense version
    payerId: Uuid;
    name: string;
    description: string | null;
    totalAmountMinor: Minor;          // positive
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
    totalAmountMinor: Minor;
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
    totalExpensesMinor: AggregateMinor; // nonnegative
    remainingMinor: AggregateMinor;     // nonnegative; sum of positive balances
    items: (ActorRef & { balanceMinor: AggregateMinor })[];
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

**API-04:** `ExpenseList` and `ExpenseDetail` carry minimal actor status for determining action availability without depending on an additional current actor request. Their actor sets contain the referenced identities and caller if replicated, with no duplicate IDs; a missing caller is not an implicit active actor. `ActorList` supplies the complete current set for participant choice and is loaded for forms. It is not a historical snapshot and can change without financial revision movement. A detail/form load cannot guarantee the actor set remains valid through submission. A new expense loads current actor choices, which also supply readiness, lifecycle and caller eligibility; a direct link must work without earlier route data or fetching the entire ledger. Correction loads current detail and current actor choices; a failure to load either prevents submission while keeping authorized detail visible where safe. If the actor projection reports a newer financial head, that alone is not an edit conflict; the expected entity revision remains the one from detail. Current lifecycle from actor choices controls form availability. Server authority is not weakened by these UI hints. If future historical UI is added, writes must be unavailable for an explicit bound regardless of the returned state.

**API-05:** All expense and journal keys are scoped to the group. The adapter verifies response `groupId`, requested logical key where present, resolved bound, distinct actor/expense/participant IDs, version bounds, count consistency and exact allocation conservation where allocations are present. Validate balance uniqueness, exact sum zero, remaining amount consistency and nonnegative aggregate totals; do not calculate authoritative balances from client expense records. Validate journal order, subject/kind compatibility and version bounds. A malformed response must not trigger writes based on guessed/defaulted values. `BalanceView.items` includes every currently active actor (including zero) and retained actors with financial contribution in the effective snapshot, even if their net position is zero. Include the caller if replicated, regardless of status or contribution; other inactive actors with no effective contribution may be omitted. Historical actor inclusion is explicitly not a historic roster. The caller's personal net position is its corresponding row when present; absence means its actor has not replicated, rather than an invented zero balance. P5 adds settlement contributions without changing `balanceMinor` semantics. Journal labels are sourced from exact immutable expense versions using the existing journal FK, not the latest effective expense. No profile names or organizational role fields are stored in or supplied by Finance.

### Example create and correction

An equal expense of EUR 10.00 for two actors transmits a positive total in minor units. The server derives payer and allocates stored shares.

```json
{
    "name": "Lunch",
    "description": null,
    "totalAmountMinor": "1000",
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
    "expectedRevision": "7",
    "name": "Lunch",
    "description": "Corrected allocation",
    "totalAmountMinor": "1000",
    "splitStrategy": "fixed",
    "allocations": [
        { "participantId": "00000000-0000-4000-8000-000000000001", "amountMinor": "1000" },
        { "participantId": "00000000-0000-4000-8000-000000000002", "amountMinor": "0" }
    ]
}
```

The mutation result returns the stable logical key and committed revision, not an uncommitted allocation preview. Reload detail to obtain the authoritative version and shares. If a subsequent operation has already changed it, display the latest effective state and indicate it changed if the returned version differs from the acknowledged one; a subsequent deletion leads to the ledger with an explanatory state.

### Errors, authorization and recovery

**API-06:** Use the existing HTTP `ProblemDetail` mapping, machine-readable `code` and field errors (not message-text parsing). The following Finance codes/statuses are proposed; existing IAM/Group admission and attestation challenge codes remain owned by the shared protocol. Field errors use the existing `{ field, code, message }` entries; proposed field paths are request-property names (`name`, `description`, `totalAmountMinor`, `splitStrategy`, `participantIds`, `allocations`) and indexed nested paths such as `allocations[1].amountMinor`. Unknown field paths appear as form-level errors rather than being dropped. No protected resource information appears in unauthorized failure bodies. For valid authenticated requests, scoped membership denial uses the common P4.5 non-disclosing policy; not-ready and domain-specific not-found results are emitted only after admission. The frontend classifies by status/code, handles unknown errors safely and does not treat an arbitrary 401/403 as permission to refresh or replay.

| HTTP | Proposed code or existing class | UI behavior |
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

**API-07:** A stale correction keeps the draft and the original revision for comparison; reload latest authorized detail, explain conflict and allow the user to discard/restart or explicitly rebase their complete draft onto the newly displayed version after reviewing changes. Revalidate retained former-actor eligibility against the latest committed version before allowing re-submit. A stale removal requires a new confirmation against current detail. A missing/deleted expense cannot be corrected or removed by retry. No automatic overwrite, silent revision substitution or resubmission. If Finance admission is denied, clear inaccessible Finance projections and drafts rather than presenting them as retryable; revalidate the organizational workspace through its owner if Group membership may have been lost. Only the Group workspace admission result controls whether the organizational aside remains visible. Missing current Finance caller actor does not imply loss of read access. When a transport failure, cancellation after dispatch, unparseable success or server error leaves commit outcome uncertain, explicitly say the result is unknown, refresh the authoritative list/detail/history as appropriate, and let the user decide what to do next; a matching name/amount is not proof of a particular creation. Do not present an automatic create retry or generate a new operation with identical contents without user confirmation. Shared transport pre-dispatch authorization recovery is allowed only as specified by the existing protocol.

## 8. Fixture boundary and integration

**F-01:** Exercise real `FinanceApi`, codecs and session-scoped client through the existing injectable fetch pipeline. Keep deterministic fixtures and mutable simulated provider state outside the production runtime. A browser-only development harness, if needed, is explicit and disposable, not enabled by ordinary production builds or fallback on real API errors. Do not route components to an alternate mock-specific API interface. Preserve the actual origin/path normalization, header/challenge and response status behavior of the shared transport. Use isolated fixture state per test/session, with explicit setup for active/retained/missing actors, open/read-only/not-ready roots, revisions and multiple groups; include revision-zero groups. The fixture commits complete version/allocation/journal state together, maintains stable keys, uses entity expected versions and supports revision-bounded effective reads, exact journal labels and net balance projections. Mock arithmetic is a reference for UI tests, not evidence that the actual backend is correct. Provide scripted lag, denial, conflict and lost-response outcomes. Do not introduce a production financial accounting engine on the frontend.

**F-02:** Coordinate provider/consumer contract tests with P4.2/P4.3: shared JSON examples, malformed payloads, boundary monetary/revision values, P3.3 rounding vectors, error code/status pairs and revision fixtures. P4.5 verifies live scoped attestation issuance/recovery and committed effects. Backend providers retain ownership of migrations, locking, allocation/version/journal transaction semantics and SQL snapshot/aggregate correctness. The frontend mock gate does not waive these prerequisites or close P4.4. Final integration replaces the fixture at the transport boundary without replacing form/view responsibilities. Coordinate ingress routing for the Finance namespace with the deployment owner; fixture tests do not establish that the real ingress routes Finance requests.

## 9. Central acceptance cases

Each case specifies observable behavior. Add focused implementation tests for technical helpers; run Vitest/React Testing Library through the actual identity guard and injected transport for protected workflows. Unit/component/contract evidence may use fixtures; the real provider must independently demonstrate database and HTTP guarantees. Manual cases exercise the integrated HTTPS deployment. `A`/`B` identify the independently reviewable P4.4a/b slices, `C` their shared foundation.

| ID | Setup and action | Expected outcome | Evidence |
| --- | --- | --- | --- |
| C01 | Open an authorized group via existing link; navigate tabs, detail, back/forward and deep links; switch to another group | Correct static routes, active tab, group-aware breadcrumbs and existing aside; no cross-group state or broken links | Component, static export, browser |
| C02 | Active empty root at revision zero; missing/provisioning root; admitted reader without actor | Empty vs retryable not-ready distinguished; reader sees permitted financial state, no write action without active actor | Contract/component, live HTTP |
| C03 | Duplicate display names, colliding short identifiers, missing profile, retired actor; search/select/confirm | Stable UUID targets and collision-aware identity labels; no profile failure drops financial data | Component, browser |
| C04 | Parse/format `0`, `1`, `-1`, `9007199254740993`, `9223372036854775807` minor units and aggregate above int8; malformed numeric string/JSON number | Exact cents/sign and round-trip; reject invalid input/range without rounding or truncation; one currency source | Unit, codec contract |
| C05 | Supersede slow requests by switching group, expense or authenticated lifetime; rotate same-session bearer | Old results/drafts do not leak; cancellation and stale guard work; same-session rotation retains draft | Component, transport |
| C06 | Fixture returns invalid group/key, duplicates, invalid allocations, unknown enum, nonconserving balances or wrong revision | Reject projection and display safe failure; no guessed/defaulted writes or partial amounts | Contract/component |
| A01 | Create equal split with payer and two other active actors; total 1000 minor; navigate steps | Stable participants and metadata; deterministic 334/333/333 preview per approved ordering; explicit POST without payer/fixed amounts, committed detail reloaded | Unit, component, live HTTP/browser |
| A02 | Equal split of 1 minor among three actors; permute selection order | Exactly one 1 and two zeros; same actor receives remainder in all orders; persisted zero rows visible | Unit/shared vectors, component, live API |
| A03 | Fixed shares empty, negative, excessive precision, under/overallocated, duplicate, then valid including explicit zero | Next/submit blocked until valid; exact sum and remaining; correct wire shape and zero persistence | Unit, component, live API |
| A04 | Go Back without changing inputs; edit name; change total; add/remove actor; switch strategy | Stable metadata, unchanged fixed values retained, removed entries discarded, new unset; no silent redistribution or stale configuration; invalid future steps inaccessible | Component |
| A05 | Load expense correction with former participant; edit description only, then separately change split | Stored allocations unchanged for metadata-only edit; full replacement includes original expected revision; permitted retained actor remains available; newly introduced inactive actor rejected | Component, provider transaction/HTTP |
| A06 | Nonpayer administrator, inactive payer, closed/archived group; attempt direct edit route and forged write | UI hides/disables mutations, server rejects independently; reads remain available where admitted | Component, live HTTP/browser |
| A07 | Unrelated expense changes after edit loaded; then two edits target same expense version | First unrelated update does not conflict; one same-entity edit wins; stale draft preserved and explicit reconcile required | Fixture/component, real concurrent provider tests |
| A08 | Confirm deletion; cancel first, then commit; stale removal; later load effective detail | No mutation on cancel; stale requires renewed confirmation; success leaves ledger but journal retains exact deletion reference; no resurrection | Component, provider HTTP/PostgreSQL |
| A09 | Newly joined actor not yet replicated; actor becomes inactive during form; unknown write outcome after dispatch | No implicit actor creation; eligibility retry/reconciliation preserves safe draft; no automatic duplicate write or false success | Contract/component, live integration |
| A10 | Backend rejects name/amount/participant validation at review step; dirty draft navigation | Field issue surfaced in appropriate step, draft retained, focus usable; no accidental Enter submission or discard without confirmation | Component, browser |
| B01 | Fixtures: Bob owes Alice 5000 and Alice owes Charlie 4000 in underlying expense attribution | Net balances Alice +1000, Bob -5000, Charlie +4000; remaining 5000; no pairwise debt claims | Contract/component, provider exact aggregate tests |
| B02 | All zero; active zero actors; retired actor with contribution; caller absent; totals beyond int8 | Correct zero/empty state, retained former actor, explicit missing personal state, exact aggregate rendering and bounded graph scale | Unit/component, live API |
| B03 | Create expense, correct name/amount, remove; inspect journal | Newest revision first even if timestamps out of order; original names and deletion name remain correct; no revision picker or dead link | Component, provider PostgreSQL/HTTP |
| B04 | Query historical revision zero, prior version, revision gap between entity changes and current tombstone; invalid future bound | Exact resolved coordinate; correct effective state, exact journal prefix/labels and balances; no resurrection; UI remains current-only | Codec/fixture contract, real provider snapshot tests |
| B05 | P5 compatibility vector: net balances settle after cross-actor external payments | Same signed-balance DTO and rendering support zero net without claiming original bilateral obligations remain due; no settlement operations implemented in P4.4 | Contract design/review; live verification in P5 |
| C07 | Real deployed browser with multiple accounts; actual attestation challenge, permission loss, profile resolution, mutation, refresh, history | Authenticated same-origin requests, shared challenge/recovery, authoritative committed data and no unauthorized leakage | Live HTTPS deployment/browser |
| C08 | Desktop/intermediate/mobile, long names, narrow widths, keyboard, light/dark/system; wizard and Group Information Drawer | No horizontal overflow; accessible labels/focus order, keyboard selection/removal, visible status without color alone, no duplicate active controls | Browser/manual |

The manual acceptance journey uses distinct registered users: create a group, await Finance readiness, add actors, create equal/fixed expenses, inspect authoritative details and net balances, correct own expense, reject nonpayer action, exercise a stale correction and removal, verify history and compare with persisted committed revisions. Include lag and permission-loss cases and inspect light/dark responsive appearance. The task owner records tested revision, environment, outcomes and remaining limitations. Use the existing deployed smoke (`cd deploy && ./scripts/test-compose.sh`) with representative Finance workflows after providers integrate; verify actual ingress/authorization and real PostgreSQL Integration/E2E evidence. A mock-only browser does not satisfy this gate.

## 10. Approval and handoffs

The task owner approved this specification and authorized P4.4 to define the P3.3 accounting contract. The next human gate is approval of the [implementation plan](plan.md), including the recorded accounting clarification and autonomous execution scope. Obtain the concrete cross-lane API agreement before parallel provider/consumer implementation; provider integration remains a separate prerequisite to live acceptance. The following decisions distinguish approved consumer requirements from outstanding shared commitments:

| Decision | Proposed resolution / owner |
| --- | --- |
| Exact wire shapes, Finance namespace, `maxRevision`/`expectedRevision`, deletion response, error status/code mapping | Adopt section 7 jointly with P4.2/P4.3/P4.5; verify ingress and existing `ProblemDetail`/authorization conventions |
| Money denomination and P3.3 rounding | EUR, two minor digits and immutable Money/Currency value objects; M-04 is the required cross-language rule; P3.3 must implement it and pass shared vectors before live acceptance |
| Aggregate range | Arbitrary-precision decimal strings for signed balances and group totals; provider agrees supported bounds and explicit overflow result, never silent truncation |
| Retained former participants | Confirm the P4.0 preceding-version policy, including reselect within unsaved correction vs reintroduce after committed removal |
| Historical UI scope | Record approved P4.4b deferral in backlog/P4 handoff; preserve revision-aware backend reads and track historical UI in P5.4 or separate task |
| Collection size and projections | Complete collections for MVP, minimal caller/actor status, total/remaining amounts and exact journal label; revisit pagination only with coordinated snapshot contract |
| Form and presentation details | Approved: default active participant selection, local three-step wizard, read-only total/participants after step 1, exact fixed input behavior, and conflict reconciliation |

The separate [implementation plan](plan.md) defines the reviewable phases and gates. This document does not approve the implementation sequence or authorize execution before plan approval. Retain the independent review, deployment smoke, manual acceptance and merge authorization gates defined by the [AI development workflow](../../../development/ai-development-workflow.md). No task is marked complete on fixture results alone.
