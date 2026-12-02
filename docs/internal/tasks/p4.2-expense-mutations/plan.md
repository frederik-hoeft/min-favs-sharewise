# P4.2 - Expense mutation operations and HTTP API: implementation plan

**Status:** Approved by the maintainer (2026-11-30). Phases A to D are complete and approved; see the [phase records](#phase-records). The [P4.1b gate](#gate---p41b-available) was passed against the complete but unmerged P4.1b branch on the maintainer's instruction, Phases E to J are complete and approved (2026-12-02); the implementation behavior is accepted. Follows the approved [specification](specification.md). Checkboxes denote verified and human-approved work, not merely written code. The [AI development workflow](../../../development/ai-development-workflow.md) applies in its default human-gated form; no autonomous execution is authorized.

## Approach

Everything that does not touch expense persistence comes first: the bounds migration, the input rules, the actor lookup and the HTTP representation. Then the work **stops until P4.1b is merged**. The operations follow in three steps (create, then correct and remove, then the routes), so no route exists before its authorization and its transaction protocol are in place.

```mermaid
flowchart LR
    A["A: Bounds migration"] --> B["B: Expense input"]
    B --> C["C: Actor lookup"]
    C --> D["D: HTTP representation"]
    D --> G1{{"Gate: P4.1b merged"}}
    G1 --> E["E: Create"]
    E --> F["F: Correct and remove"]
    F --> G["G: Routes"]
    G --> H["H: Concurrency and failure"]
    H --> I["I: Acceptance"]
    I --> J["J: Documentation"]
    J --> K["K: Review and merge"]
```

The operations are deliberately not started against a locally invented write port. That port belongs to P4.1b, and a second definition would have to be reconciled later. The pure rules they need (input, shares, participant eligibility) are written in Phases B and C without it.

### Structure

| Package | Content |
| --- | --- |
| `finance.internal.expense` | Expense name and description, split input, validation, share and participant rules, commands, results, failures and the application operations. |
| `finance.internal.actor`, `finance.internal.persistence` | Set-based actor lookup on the existing port and adapter. |
| `finance.internal.api` | Request and response DTOs, decoding, problem mapping, controller; next to the existing `FinancialRevisionCodec`. |

Class names below are working names. The final placement next to P4.1b's types is settled at its gate.

Phases B to D add code that production does not call yet. It stays package-private or unregistered where possible, is fully tested, and is either used by Phase G or removed.

### Working rules

- Each phase is one focused change set, staged for human review with a self-review record and a review guide. The next phase starts after approval.
- During the phases, only tests affected by the change run. **The maintainer runs the full Unit, Integration and E2E suites in Phase I**; CI runs them on every push. The plan records any suite that has not run as outstanding.
- The engineering-quality skill is reread at the start of every phase; the documentation skill before Phase J.
- Java code uses explicit local types, and generated sources are never edited.
- No new dependency, POM change or frontend change is expected. If one becomes necessary, it returns to review first.

## Baseline and prerequisites

- [x] Maintainer approves the specification, including D1 to D6 (2026-11-30).
- [x] Create `task/p4.2-expense-mutations` from `main` at `6a3ea45`; commit and push the specification (`c34d6f0`).
- [x] Maintainer approves this plan, including PQ1 and PQ2 (2026-11-30); it is committed and pushed before implementation.
- [ ] Update the branch from `main` if it has advanced, and confirm a green pipeline on the resulting baseline.
- [ ] Send WRT-01 to WRT-05 to the P4.1b owner and record the answer here. This does not block Phases A to D.
- [ ] Inform the P5.1a owner about the migration order (U2).

## Phase A - Constituent bounds migration

**Covers:** EXM-M01 to M05; EXM-T01, T02.

- [x] Add `db/migration/finance/V<timestamp>__finance_payment_domains.sql`, versioned after every migration on `main` (currently `V202611281610`). It creates both domains with named checks, sets the type privileges, and changes the two columns. It contains no data statement.
- [x] Regenerate the Finance jOOQ metadata with the `finance` execution of the `jooq-codegen` profile, as described in the [development guide](../../../development.md#database). Use a disposable database: the migration may be renumbered before the merge, and a renumbered version must not remain in a shared development database.
- [x] Adapt `FinanceExpenseSchemaE2E`: the two column domains and the amount boundaries. Keep the runtime privilege, journal and referential cases and the upgrade test pinned to `P41A_VERSION`.
- [x] Add the upgrade tests: in-range rows including the maximum survive unchanged; a row with 2147483648 makes the migration fail and leaves the previous version with the data intact.
- [x] Run `FinanceExpenseSchemaE2E`, `FinanceSchemaE2E` and the new test; repeat the generation and confirm that it produces no further diff.

**Suggested commit:** `P4.2-A: Bound expense and allocation amounts`

**Gate A:** Human reviews the migration, its failure on excessive amounts, the generated diff (domains and column types only) and the changed assertions.

## Phase B - Expense input and share rules

**Covers:** EXM-I01 to I05, I08, O06; EXM-T03, T04, and the share rule behind T08.

- [x] Add `ExpenseName` and `ExpenseDescription`, modeled on the Group values: `UnicodeTextValidator` on the raw text, then `strip()`, limits of 128 and 1024 code points. They are Finance-owned; nothing is shared with Groups beyond the validator.
- [x] Add the input conversion as a `DomainObjectFactory` from raw, transport-neutral input to a validated expense input. It collects every field error in one `ValidationErrors`, with request property names and indices.
- [x] Use `SplitCalculator` for all share results. Detect index-specific errors (invalid participant ID, duplicate, share out of range) before calling it, so the calculator's remaining issues map to one field each. Check that detection and calculator cannot disagree.
- [x] Add the share rule: copy the stored shares if strategy, total and split input are equivalent, otherwise calculate. It takes plain values and no persistence type.
- [x] Unit tests, including the shared split corpus and an equal split whose stored remainder distribution differs from the algorithm.
- [x] Add `shared::validation` to Finance's `allowedDependencies` and run `ApplicationModuleStructureTests`.

**Suggested commit:** `P4.2-B: Validate expense input and determine shares`

**Gate B:** Human reviews the limits, the field paths and the copy rule.

## Phase C - Actor lookup and participant eligibility

**Covers:** EXM-O03 and O05 (eligibility rules), the parameter-limit rule; parts of EXM-T06, T09, T22.

- [x] Extend `FinancialActorStore` with a lookup of the states of a set of users in one group, under the port's existing root-lock precondition. The adapter binds the IDs as one array, so the statement does not grow with the request, and issues exactly one query.
- [x] Extend `RecordingFinanceStores` accordingly.
- [x] Add the participant rule as a pure function: given the required participants, the participants of the preceding version and the actor states, report eligible, not ready or inactive; unknown takes precedence over inactive.
- [x] Unit tests for the rule (keep, drop, add again, introduce, other group). `JooqFinancialActorStoreIT`: subset, unknown IDs, another group's actor with the same user ID, empty set, and more than 65535 IDs.
- [x] Verify the single statement with `JooqStatementCapture`.

**Suggested commit:** `P4.2-C: Resolve participant eligibility`

**Gate C:** Human reviews the port contract and the eligibility rule against EXM-O05.

## Phase D - HTTP representation

**Covers:** EXM-I03, I04, I06, I07, D2 to D5; the decoding and problem part of EXM-T14 and T21. No route is registered.

- [x] Add request records with `BigInteger` amounts, so an integer of any size reaches validation as a field error while other tokens fail decoding under the existing strict JSON settings. Both split lists are nullable properties, which lets validation report a wrong list by name.
- [x] Add canonical UUID parsing that rejects noncanonical spellings, and decoding of the expected revision through `FinancialRevisionCodec`. Values that belong to the path are rejected at once; all others travel in the command and are reported after the membership check (EXM-A04).
- [x] Add the typed operation failures and their mapping to `ProblemDetail`: fixed texts without request detail, codes and statuses exactly as in the specification, and the attestation challenge with a stable requirement ID and `path_affine`.
- [x] Add `ExpenseMutationResult` with the existing revision encoding.
- [x] Component test against the application's configured JSON mapper: the frontend's fixture payloads, `1.0`, `1e3`, `"1000"`, huge integers, `null` elements, unknown fields, missing lists. This is where the strict settings are confirmed for `BigInteger`; if they do not hold, the fix is proposed before it is made, because the settings are shared.
- [x] Add `groups`, `shared::claims` and `shared::web` to `allowedDependencies` and run `ApplicationModuleStructureTests`.

**Suggested commit:** `P4.2-D: Represent expense mutations over HTTP`

**Gate D:** Human compares codes, statuses and field paths with the [REST contract](../../integration/phase-4-foundation.md#errors-authorization-and-recovery).

## Gate - P4.1b available

Mandatory stop. Phases E to K do not start before all of this holds:

- [ ] P4.1b is merged into `main` and this branch is updated from it; the affected tests of Phases A to D pass again.
- [x] The migration still sorts last, and the generated metadata is still fresh.
- [x] The merged contract is compared with WRT-01 to WRT-05 one by one. A deviation goes back to the specification before implementation; a missing capability is agreed with its owner and not added locally as a second write path.
- [x] Names and package placement for Phases E to G are settled against the merged types.

If P4.1b's port interface is merged before its adapter, Phase E may start with Unit tests after the human agrees. Its database evidence still waits.

The maintainer replaced the first condition on 2026-12-02: P4.1b is complete but not yet merged, and this branch builds on its branch instead. See the [gate record](#gate---p41b-available-1).

## Phase E - Create

**Covers:** EXM-A01 to A03, A05, O01 to O03, O09, O10; EXM-T05, T06, T22 (creation), and the creation parts of T13 and T14.

- [x] Add the operation-scoped creation service. Order: caller identity, `requireMember`, input validation, then one `Transactions.executeWrite` segment with `lockExisting`, readiness, open state, caller actor, participants, `advanceRevision`, and P4.1b's append.
- [x] Extract the steps shared with Phase F (admission and lock, state, caller actor) into one collaborator, so the order of checks exists once.
- [x] Generate the key once in the segment, through the mechanism agreed at the gate. Since Phase I this is the shared `UuidV7Generator` ([D6](specification.md#design-decisions)).
- [x] Unit tests with recording stores: order of checks, exactly one advancement, no write before all checks pass, no effect on every rejection.
- [x] Integration tests for rejections and other-group actors; E2E tests for committed creations, all three rows at one revision; creation with at least 13108 participants. The rejection, root-state and 13108-participant cases are E2E tests ([E1](#decisions)).
- [x] Extend `FinanceTestFixture` with expense, allocation and journal seeds and whole-state comparison.
- [x] Add `identity` to `allowedDependencies`.

**Suggested commit:** `P4.2-E: Create expenses`

**Gate E:** Human reviews the transaction protocol and the order of checks.

## Phase F - Correct and remove

**Covers:** EXM-O04 to O09, and A05, O01, O02, O10 for both operations; EXM-T07 to T12 and the remaining parts of T13 and T14.

- [x] Add the correction service: latest version, not found, payer, expected revision, participants, shares by the Phase B rule, append with `update`.
- [x] Add the removal service: same checks without participant eligibility, complete copy marked as deleted, append with `delete`.
- [x] Unit tests for precedence, including a removed expense with a stale revision and a non-payer with a stale revision.
- [x] Integration tests for payer and revision rules and copied shares; E2E tests for correction sequences, former participants across several versions, and removal. All seed expenses directly and do not use the creation service.

**Suggested commit:** `P4.2-F: Correct and remove expenses`

**Gate F:** Human reviews the former-participant cases, the copy of shares, and terminal removal.

## Phase G - Routes

**Covers:** EXM-A01 to A04, the HTTP contract; EXM-T20, T21, T23.

- [x] Add the controller with the three routes. It decodes, dispatches one operation through `OperationIngressDispatcher` and maps the result; the routes require the verified IAM bearer through `@ApiAccess`.
- [x] HTTP E2E with real credentials and a Group-issued attestation: each missing or mismatched credential, the challenge with acquisition and replay, and the proof that a challenged request had no effect. Reuse the fixtures of `GroupAuthorizationHttpTests` and `GroupAttestationE2E`.
- [x] HTTP tests for success bodies, `Location`, cache headers, each domain code, and the adversarial inputs at route level.
- [x] Assert that responses before admission are identical for existing, missing and provisioning groups.
- [x] Run the module structure tests.

**Suggested commit:** `P4.2-G: Expose expense mutations over HTTP`

**Gate G:** Human reviews authorization, non-disclosure and the wire contract.

## Phase H - Concurrency and failure evidence

**Covers:** Concurrency and consistency; EXM-T15 to T19.

- [x] Concurrency E2E with observed lock waits (`PostgresLockWaits`) instead of sleeps: same-expense corrections, correction against removal, two expenses of one group, two groups, and creation against membership removal in both orders through the real projection service.
- [x] E2E through the real projection service ([F2](#decisions)): the payer of an expense is removed, a correction is rejected as inactive, the payer is added again, and the same correction succeeds.
- [x] Failure E2E: test-only triggers, created by the migration role in the disposable database, fail the insert into each of the three tables; a further case fails directly after `advanceRevision`. Each case checks the complete committed state and that the next success uses the same revision. No production test hook is added.
- [x] Commit failure E2E at the service boundary with `CommitFailures`, which affects only the thread that arms it: no success result and exactly one attempt. A deferred constraint trigger in the disposable database fails a real commit behind the HTTP route: generic `500` without internal detail.
- [x] Run the new classes with several workers to expose fixture races.

**Suggested commit:** `P4.2-H: Verify expense mutation concurrency and atomicity`

**Gate H:** Human reviews whether each test would fail if the guarantee were broken.

## Phase I - Aggregate acceptance

- [x] Agent reviews the complete branch against the specification and the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), resolves findings and records them here.
- [x] Maintainer runs the full Unit, Integration and E2E suites, or accepts the CI results on the branch head, and records which.
- [x] Maintainer runs `cd deploy && ./scripts/test-compose.sh` on the integrated revision and records revision and result. The smoke does not exercise expense mutations (Q5).
- [x] Maintainer performs the six manual scenarios of the [acceptance gate](specification.md#acceptance-gate). The agent prepares the requests and SQL queries as a runbook in this directory beforehand.
- [x] Maintainer accepts the implementation behavior.

## Phase J - Documentation

- [x] [Persistence architecture](../../../architecture/persistence.md): payment domains, the expense mutation protocol, and removal of the statement that no application code writes the tables, in agreement with what P4.1b documented.
- [x] [Phase 4 foundation](../../integration/phase-4-foundation.md): status line (Q6), implemented migration and provider status of the mutation routes.
- [x] [Domain model](../../../data-model-design.md) and [security design](../../../stack/security.md): implementation status, including Finance as the first production consumer of attestations, with P4.5 still open.
- [x] Search for further statements that describe expense mutations or the monetary migration as future work, including the [Phase 3 foundation](../../integration/phase-3-foundation.md).
- [x] Validate links, headings and whitespace; record the self-review.

**Suggested commit:** `P4.2-J: Document expense mutations`

**Gate J:** Human reviews the documentation against the implemented behavior.

## Phase K - Independent review and merge

- [ ] Independent agent review of the complete merge request; findings resolved or justified, affected checks repeated.
- [ ] Update from `main`; check migration order, generated metadata and CI again.
- [ ] Hand over to the P4.4c, P4.5 and P5.1a owners as listed under [Coordination](specification.md#coordination). P4.3 follows from the merged P4.2 with the same maintainer (Q7).
- [ ] Maintainer authorizes the merge. Only then mark P4.2 and its three subitems complete in a final backlog commit.

## Coverage

| Requirement | Phase |
| --- | --- |
| EXM-M01 to M05 | A |
| EXM-I01, I02, I05, I08 | B |
| EXM-I03, I04 | B, D |
| EXM-I06, I07 | D |
| EXM-A01 to A04 | D, E, G |
| EXM-A05 | E, F |
| EXM-O01 to O03, O09, O10 | E, F (O03 eligibility also C) |
| EXM-O04, O07, O08 | F |
| EXM-O05 | C, F |
| EXM-O06 | B, F |
| WRT-01 to WRT-05 | Gate |

| Test | Phase |
| --- | --- |
| EXM-T01, T02 | A |
| EXM-T03, T04 | B |
| EXM-T05, T06 | E (T06 lookup also C) |
| EXM-T07 to T12 | F (T08 rule also B, T09 rule also C) |
| EXM-T13 | E, F |
| EXM-T14 | D, E, F |
| EXM-T15 to T19 | H |
| EXM-T20, T23 | G |
| EXM-T21 | D, G |
| EXM-T22 | C, E |

## Risks

| Risk | Handling |
| --- | --- |
| P4.1b takes long or differs from WRT-01 to WRT-05 | Early agreement; mandatory comparison at the gate; nothing before it depends on P4.1b types. |
| P4.1b's tests use amounts above the new bound | Inform its owner now; whichever branch merges second adapts its fixtures. |
| Another migration merges first | Check the version at the gate and in Phase K; generate from a disposable database. |
| P4.3 starts only after P4.2, so a delay at the P4.1b gate also delays P4.3 | Accepted by the maintainer (Q7); P4.4c and P5.2, which need P4.3, are told if the gate is delayed. |
| Long-lived branch while waiting | Update from `main` regularly; Phases A to D are small and separately reviewed. |
| The strict JSON settings do not cover `BigInteger` as expected | Tested first in Phase D; a change to shared settings needs approval. |

## Decisions

| ID | Question | Decision (2026-11-30) |
| --- | --- | --- |
| PQ1 | Is Phase A merged early as its own merge request? | No. P4.2 stays on one branch. P4.3 does not need it earlier, because it follows P4.2 (Q7). |
| PQ2 | Do Phases B to D start before P4.1b is available? | Yes, after Phase A. The gate after Phase D is binding; nothing beyond it starts early except under the exception stated there. |
| B1 | Is the number of reported field errors limited? | Yes, to the first 100 (2026-12-01, Gate B); see [EXM-I08](specification.md#input). |
| GD1 | How are integers of more than 1000 digits reported? | As malformed (2026-12-01): the shared parser limit stays, and [EXM-I03](specification.md#input) is amended. |
| GD2 | How is an amount of whitespace in quotes (`" "`) reported? | As malformed (2026-12-01): the shared JSON configuration no longer reads blank strings as `null` for integers. |
| GD3 | Are repeated properties of one JSON object accepted? | No (2026-12-01): the shared JSON configuration rejects them for all endpoints, and EXM-I03 is amended. |
| E1 | May the Phase E state-dependent rejection tests be E2E instead of Integration tests? | Yes for EXM-T06, T13 and T22 only (2026-12-02, Gate E). Other tests keep their specified level. |
| E2 | May service-level tests admit callers through test evidence? | Yes (2026-12-02, Gate E). Phase G tests the real attestation protocol over HTTP. |
| F1 | Does the shared Integration harness seed state before a service's segment and bind test callers? | Yes (2026-12-02, Gate F): `IntegrationTestScope.seed` and the test identity and evidence configurations stay in the shared context. |
| F2 | Is EXM-T11's rejoin also tested as a committed sequence through the projection service? | Yes (2026-12-02, Gate F), as an additional E2E case in Phase H. |
| G1 | Are a body on `DELETE` and unknown query parameters rejected? | No (2026-12-02, Gate G): they are ignored, as on the Group routes. |
| G2 | Must every response of the routes send exactly `Cache-Control: no-store`? | No (2026-12-02, Gate G): any non-cacheable header suffices; problem responses keep the security chain's defaults. |
| H1 | May the fault "after advancing the revision" be a trigger inside the update statement? | Yes (2026-12-02, Gate H): later fault points cover the rollback of a completed advance. |
| I1 | Are expense keys generated by the application with the shared `UuidV7Generator` instead of PostgreSQL's `uuidv7()`? | Yes (2026-12-02, Gate I), following P4.1b's follow-up C1; [D6](specification.md#design-decisions) is amended. |
| I2 | How are the P4.1b follow-ups committed? | As one merge commit with the adaptation (2026-12-02, Gate I), so every commit builds. |
| K1 | In which order do P4.1b and P4.2 merge into `main`? | P4.1b first, then P4.2 (2026-12-02, Gate K, as recommended), so each merge request shows only its own changes. |
| K2 | Who performs the independent review? | A separate agent with a fresh context (2026-12-02, Gate K, as recommended). |
| K3 | Is `CanonicalUuid` consolidated into `shared::identifiers` in P4.2? | Open. Proposed: no; a follow-up consolidates all four copies, because it changes Group Management and the shared security code. |

## Phase records

Each phase adds its baseline, results, exact commands and outcomes, self-review findings with their resolution, and outstanding checks here.

### Phase A - Constituent bounds migration

**Status:** Implemented and approved at Gate A by the maintainer (2026-12-01). **Baseline:** `2db4fc3`; after `git fetch`, the branch contains all of `origin/main`.

**Result**

- `V202612010910__finance_payment_domains.sql` creates the domains, sets their privileges and changes the two columns. It contains no data statement.
- The regenerated Finance metadata differs only in the two new domains and the domain of the two columns; the Java type remains `Long`.
- `FinanceExpenseSchemaE2E` asserts the domains, their checks, ownership and privileges, the retained `bigint` storage, and the boundaries 0, 1, 2147483647 and 2147483648. The upgrade tests are three further methods in the same class, because they reuse its seeds: preservation up to the maximum, a total above the bound, and a share above the bound. The test pinned to `P41A_VERSION` is unchanged in substance; only its Flyway configuration moved to a shared helper.

| Check, run in `src/backend/sharewise` | Outcome |
| --- | --- |
| `./mvnw -Pjooq-codegen … org.flywaydb:flyway-maven-plugin:migrate org.jooq:jooq-codegen-maven:generate@finance` against a disposable database, then again after deleting the tracked Finance metadata | Success; the second run is byte-identical. Both databases are dropped. |
| `./mvnw -B -ntp -Pe2e-tests -Dit.test=FinanceExpenseSchemaE2E,FinanceSchemaE2E verify` | 19 tests, no failures |
| `./mvnw -B -ntp -Pe2e-tests -Dit.test=GroupMigrationE2E,BaselineMigrationE2E verify` (other tests that migrate to the latest version) | 7 tests, no failures |

**Self-review**

- PostgreSQL reports the checks as `(VALUE)::bigint <= 2147483647`, because the base type is itself a domain. The check is equivalent, and assertions and generated metadata use this spelling.
- The first test run failed on the assertion about the storage type: `information_schema` resolves only one domain level. The assertion uses `pg_basetype` instead; the migration did not change.
- The storage assertion names its two tables, so that P5.1a can use the domains for settlements without changing it.
- The upgrade for an excessive share fails in the last statement and therefore also proves the rollback of the earlier ones. Both failure tests show that the upgrade succeeds after a manual correction (U1).
- The column change rewrites both tables under an exclusive lock. No application code writes them yet, so this has no practical effect.
- A failed upgrade logs a Flyway `ERROR`; the two failure tests produce this output deliberately.

**Outstanding:** the full Unit, Integration and E2E suites (Phase I, maintainer), a pipeline result for the baseline and for this phase, the generation of the other contexts (CI freshness job), and the two notifications in [Baseline and prerequisites](#baseline-and-prerequisites). The migration version is checked again at the gate and in Phase K.

### Phase B - Expense input and share rules

**Status:** Implemented and approved at Gate B by the maintainer (2026-12-01). **Baseline:** `bbf0171`; after `git fetch`, the branch contains all of `origin/main`.

**Result**

- `ExpenseName` and `ExpenseDescription` validate the raw text and store the stripped one. Their violation type is Finance-owned; only `UnicodeTextValidator` is shared with Groups.
- `ExpenseTermsFactory` converts the transport-neutral `ExpenseInput` into `ExpenseTerms` (name, description and split) or reports all field errors. Participant IDs arrive as text and amounts as `BigInteger`, as Phase D needs them. The canonical UUID parser is already part of this phase, because the index-specific errors need it; Phase D reuses it for the path.
- `FieldErrors` collects the errors of one request and limits how many are reported (B1).
- `ExpenseSplit` is a complete split with its invariants. `retaining(preceding)` is the share rule: it returns the preceding split if the request is equivalent, otherwise the calculated one.
- All types are package-private, and nothing is registered or called by production code. Finance declares `shared::validation`, and `ApplicationModuleStructureTests` expects it.
- The shared corpus is read by one test helper, `SplitVectors`, used by `SharedSplitVectorsTests` and the new factory tests.

| Field | Codes |
| --- | --- |
| `name` | `required`, `too_long`, `control_character`, `unsupported_character` |
| `description` | `too_long`, `control_character`, `unsupported_character` |
| `totalAmountMinor` | `required`, `out_of_range` |
| `splitStrategy` | `required`, `invalid` |
| `participantIds` | `required`, `not_allowed` |
| `participantIds[i]` | `required`, `invalid`, `duplicate` |
| `allocations` | `required`, `not_allowed`, `sum_mismatch` |
| `allocations[i]` | `required` (a `null` element) |
| `allocations[i].participantId` | `required`, `invalid`, `duplicate` |
| `allocations[i].amountMinor` | `required`, `out_of_range` |

| Check, run in `src/backend/sharewise` | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Punit-tests -Dtest='ExpenseTextTests,ExpenseSplitTests,ExpenseTermsFactoryTests,SharedSplitVectorsTests,SplitCalculatorTests,ApplicationModuleStructureTests' test` | 159 tests, no failures |
| Three temporary mutations: never copy stored shares, ignore a list of the other strategy, validate the trimmed name | Each makes tests fail; reverted |

**Self-review**

- The first run failed in `ApplicationModuleStructureTests`, which pins Finance's dependencies. The pin now contains the approved addition.
- A test compares the factory with `SplitCalculator` for all combinations of six totals and up to two shares with boundary amounts, for both strategies: both accept exactly the same splits. If they ever disagreed, the factory would throw instead of reporting a wrong field.
- The sum of fixed shares is checked only if the total and all shares are individually valid, because it has no meaning otherwise. It is checked even if the name or description is invalid.
- With an unknown strategy, malformed elements of the given lists are still reported, but not which list is missing or superfluous.
- Ten vectors of the corpus have no counterpart in a request (noninteger amounts; participants that differ from the fixed shares). They are excluded by name, and a renamed vector fails the test.
- A test run in the working directory failed because the editor's Java extension shares `target` with Maven and had overwritten test classes. The same tests pass in a copy of the staged files made with `git checkout-index`, which later gates use.
- Canonical UUID parsing exists privately in several other modules. Consolidating it would touch their credential parsing and is left out.

**Decided at Gate B**

- **B1 (2026-12-01):** The response reports at most the first 100 errors. Without a limit, 349525 elements `{}` (1 MiB) yielded 65 MB of error data in 160 ms. `FieldErrors` keeps no more than 100 while validating, and EXM-I08 is extended accordingly. Phase F reports an invalid `expectedRevision` within the same limit and before the list elements.

**For the P4.1b gate:** P4.1b may define its own split strategy type, in which case only one remains. `ExpenseName` and `ExpenseDescription` also validate in their constructors. If stored versions are read through them, a later change of the Unicode policy could make an old version unreadable and block its removal; reading stored texts must not depend on that policy.

**Outstanding:** the full Unit, Integration and E2E suites (Phase I, maintainer) and the pipeline result for this phase.

### Phase C - Actor lookup and participant eligibility

**Status:** Implemented and approved at Gate C by the maintainer (2026-12-01). **Baseline:** `c5e9a65`; after `git fetch`, the branch contains all of `origin/main`.

**Result**

- `FinancialActorStore.findStates(groupId, userIds)` returns the state of each requested user that the group knows; a missing entry means unknown. The port's root-lock precondition applies unchanged. The adapter binds the IDs as one array and always issues exactly one query, also for an empty set.
- `ParticipantEligibility.of(requested, preceding, states)` is the pure rule. It skips participants of the preceding version, requires all others to be active, and reports `NOT_READY` before `INACTIVE` in any order. Creation passes an empty preceding set. Nothing in production calls it or `findStates` yet.
- `RecordingFinanceStores` and the delegating store in `FinanceProjectionServiceE2E` implement the new method.

| EXM-O05 case | Expected |
| --- | --- |
| Former participant of the preceding version stays or leaves | `ELIGIBLE` |
| Former participant dropped in the preceding version is added again | `INACTIVE` |
| Inactive actor is introduced | `INACTIVE` |
| Unknown user, or an actor of another group only, is introduced | `NOT_READY` |
| Unknown and inactive actors are introduced together | `NOT_READY` |

| Check, run in a copy of the staged files | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Punit-tests -Dtest=ParticipantEligibilityTests,RecordingFinanceStoresTests,FinanceProjectionServiceTests,ApplicationModuleStructureTests test` | 28 tests, no failures |
| `./mvnw -B -ntp -Pintegration-tests -Dit.test=JooqFinancialActorStoreIT verify`, also with `-DtestParallelism=4` | 10 tests, no failures |
| `./mvnw -B -ntp -Pe2e-tests -Dit.test=FinanceProjectionServiceE2E verify` | 13 tests, no failures |
| Four temporary mutations in copies: `IN` list, no group predicate, preceding version ignored, return at the first inactive participant | Each makes a test fail |

**Self-review**

- With an `IN` list, 70000 actors are still read without a driver failure. The parameter limit therefore does not show up as an error here; the guarantee is tested by comparing the statements for 65536, one and zero IDs, which must be identical.
- The statement capture is attached to the real adapter by appending a listener to the segment's jOOQ configuration, which keeps its segment checks. The shared Integration context needs no change.
- The rule also accepts a preceding participant without a state. The foreign key from `finance.allocations` to `finance.actors` excludes this case in stored versions.
- EXM-T09 (several versions) and the 13108-participant cases of EXM-T22 need the operations and follow in Phases E and F.

**For Phase J:** the [persistence architecture](../../../architecture/persistence.md) still describes the actor port as reading one actor.

**Outstanding:** the full Unit, Integration and E2E suites (Phase I, maintainer) and the pipeline result for this phase.

### Phase D - HTTP representation

**Status:** Implemented and approved at Gate D by the maintainer (2026-12-01), including the [decisions GD1 to GD3](#decisions). **Baseline:** `3fa09be`. After `git fetch`, `origin/main` is ahead with frontend and documentation changes only (`df9019b`). They leave the P4 write contract binding and merge without conflicts; the branch has not been updated yet.

**Result**

- `ExpenseRequest` and `CorrectExpenseRequest` are the wire types, with `BigInteger` amounts and optional lists. `ExpenseMutationResult` is the acknowledgment with the existing revision encoding. All three, the conversion and the mapping are package-private in `finance.internal.api`, and no route is registered.
- `ExpenseCommands` converts requests into `CreateExpenseCommand`, `CorrectExpenseCommand` and `RemoveExpenseCommand`. It rejects only noncanonical path identifiers, all of them together. Invalid content travels unchanged. The expected revision travels as a `Result` that holds either a positive revision or its field error, so Phase F can report it after the membership check and within the limit of B1.
- `ExpenseFailure` lists the typed failures in the order of the failure table, and `ExpenseProblems` maps them. The membership challenge uses the requirement ID `group-membership` and `path_affine`. `InsufficientPermissions` cannot result from a membership requirement and is treated as a defect (`500`).
- `CommittedExpense` is the application result. `ExpenseInput` and `CanonicalUuid` are public within Finance, because the adapter is in another package.
- Finance declares `groups`, `shared::claims` and `shared::web`; `ApplicationModuleStructureTests` expects them.

| Outcome | Status and code |
| --- | --- |
| Missing evidence | `401 attestation_required` with challenge |
| Unauthenticated | `401 authentication_required` |
| Invalid path identifier, field value or expected revision | `400 validation_failed` with field errors |
| Root missing or provisioning | `409 finance_group_not_ready` |
| Closed or archived | `409 finance_group_not_open` |
| Actor unknown / inactive | `409 finance_actor_not_ready` / `409 finance_actor_inactive` |
| Expense unknown or removed | `404 finance_expense_not_found` |
| Not the payer | `403 finance_payer_required` |
| Stale or future expected revision | `409 finance_expense_version_conflict` |

New field errors are `groupId` and `expenseKey` (`invalid`) and `expectedRevision` (`required`, `invalid`).

GD2 and GD3 change `StrictJsonConfiguration` for all endpoints and are a separate commit before this phase's commit. `IamAccountHttpTests` and `GroupHttpE2E` cover the effect on existing endpoints.

| Check, run in a copy of the staged files | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Punit-tests -Dtest='ExpenseCommandsTests,ExpenseProblemsTests,ExpenseRequestJsonTests,FinancialRevisionCodecTests,ExpenseTermsFactoryTests,ExpenseTextTests,ExpenseSplitTests,ApplicationModuleStructureTests,TestSelectionConventionsTests,Iam*HttpTests,GroupAuthorizationHttpTests,AuthorizationSmokeFixtureTests,ApiExceptionHandlerComponentTests,FullApplicationIamIngressTests,PhaseDIamIngressTests,GroupEventPublicationTests' test` | 212 tests, no failures |
| `./mvnw -B -ntp -Pe2e-tests -Dit.test='GroupHttpE2E,EventPublicationRegistryE2E,EventPublicationRecoveryE2E,GroupFinanceDeliveryE2E,GroupEventListenerE2E,IamHttpAuthenticationE2E' verify` (other users of the JSON mapper) | 39 tests, no failures |
| Six temporary mutations in copies: UUIDs not compared with their canonical spelling, revision zero accepted, first of a repeated revision used, other cache affinity, blank integers accepted, repeated properties accepted | Each makes a test fail |

**Self-review**

- The strict settings hold for `BigInteger`: fractions, exponents, quoted numbers, the empty string, booleans, arrays and objects are rejected, and integers of up to 1000 digits arrive exactly. The probe found GD1 to GD3, which were decided before any shared setting was changed.
- Persisted event payloads use the same mapper. The event E2E tests pass, and a serialized record has no repeated properties.
- For a nested array in `participantIds`, the parser stops early and the request fails only as having a trailing token. It is always rejected, and tests cover two such bodies.
- A first UUID mutation failed only through an exception on the empty string and proved nothing about spelling; the one listed above replaced it.
- A `null` body does not reach the conversion, because Spring rejects it for a required `@RequestBody`. Phase G verifies this, the `400 malformed_request` mapping and the cache headers over HTTP, together with the decoding of a missing query parameter.
- The expense tests use the application's JSON mapper, but not the MVC message converter. `IamAccountHttpTests` shows that the converter applies GD3.

**Outstanding:** the full Unit, Integration and E2E suites (Phase I, maintainer), the pipeline result for this phase, and the update from `main`, at the latest at the P4.1b gate.

### Gate - P4.1b available

**Status:** Checked by the agent and confirmed by the maintainer at Gate E (2026-12-02). **Deviation:** P4.1b is not merged into `main`. On the maintainer's instruction, `origin/task/p4.1b-shared-writes` at `0a2ea36` is merged into this branch (`b5c7b64`). It already contains `origin/main` at `df9019b`, so the merge also updates this branch from `main`. The merge had no conflicts.

| WRT | P4.1b contract | Result |
| --- | --- | --- |
| WRT-01 | `FinancialHistoryStore.latestExpenseVersion`: greatest revision with shares and deletion flag, group-local, plain reads in the caller's segment (HIS-P02) | Met |
| WRT-02 | `append` writes version, shares and one journal entry at the advanced revision; it rejects a snapshot that `advanceRevision` did not produce (HIS-P03, P04) | Met |
| WRT-03 | `ExpenseVersion` and `ExpenseChange` reject empty, duplicate and wrongly summed shares and a journal kind that contradicts the deletion flag, with `IllegalArgumentException` (HIS-V02, V07) | Met |
| WRT-04 | The store never starts, commits, nests or retries a segment and never advances a revision (HIS-P07) | Met |
| WRT-05 | `FinancialChange` is sealed by journal subject (HIS-V07) | Met |

Beyond WRT-01 to WRT-05, `newExpenseKey` provides D6 (replaced by the shared `UuidV7Generator` after P4.1b's follow-up; see the [Phase I record](#phase-i---aggregate-acceptance-1)), bounded allocation inserts cover the parameter-limit rule for shares, and stored texts are not revalidated, which resolves the Phase B note. The store also enforces the key lifecycle as a safety net; P4.2 still reports the expected outcomes itself.

| Check, run on the merged tree in a separate worktree | Outcome |
| --- | --- |
| Unit: `ExpenseVersionTests` and the Phase B to D tests, `ApplicationModuleStructureTests`, `TestSelectionConventionsTests` | 202 tests, no failures |
| `./mvnw -B -ntp -Pintegration-tests -Dit.test=JooqFinancialHistoryStoreIT,JooqFinancialActorStoreIT verify` | 19 tests, no failures |
| `./mvnw -B -ntp -Pe2e-tests -Dit.test=JooqFinancialHistoryStoreE2E,FinanceExpenseSchemaE2E,FinanceSchemaE2E verify` | 24 tests, no failures |

- `V202612010910__finance_payment_domains.sql` still sorts last. Neither P4.1b nor `main` changes the schema, so the generated metadata stays fresh. P4.1b's tests use at most 2147483647 and pass under the new domains.
- Names and placement: P4.2's `SplitStrategy` is replaced by `finance.internal.history.SplitStrategy`. The operations stay in `finance.internal.expense` and build on `FinancialHistoryStore` directly.
- P4.1b's own specification and plan still have the status "Draft for review" and open checkboxes, including the P4.2 owner's confirmation of WRT-01 to WRT-05. This record is that confirmation.

**Follow-up:** when P4.1b reaches `main`, this branch is updated again. If P4.1b is rebased, squashed or changed before its merge, the comparison above is repeated (Phase K at the latest).

### Phase E - Create

**Status:** Implemented and approved at Gate E by the maintainer (2026-12-02), including the [decisions E1 and E2](#decisions). **Baseline:** `b5c7b64`.

**Result**

- `ExpenseMutationProtocol` holds the order of checks shared by all three operations: membership evidence, input validation, then one `executeWrite` segment with `lockExisting`, readiness, open state and caller actor, followed by the operation's rule. Only an accepting rule leads to `advanceRevision` and `append`, with the caller as journal author. The protocol throws if the version's payer is not the caller, which guards EXM-O09 for every operation. It also checks participant eligibility for the rules.
- `ExpenseCreationService` is the creation rule: all participants must be active actors, then `newExpenseKey` (since Phase I the shared `UuidV7Generator`) and a `create` change of the validated terms.
- `requireMember` runs before `requireUserId`, so an anonymous caller receives the typed `Unauthenticated` outcome instead of an exception. Evidence implies an authenticated caller; inconsistent contexts throw.
- Finance declares `identity`; `ApplicationModuleStructureTests` expects it.
- Test support: `RecordingFinanceStores` moves to `finance.internal.testing` and implements `advanceRevision` and the history store with the adapters' preconditions. `GroupEvidenceTestConfiguration` and `GroupEvidenceTestFixture` admit test evidence in service-level E2E tests, like the identity fixture. `FinanceTestFixture` seeds expenses and bulk actors, reads versions and journal entries, and compares the history tables as part of the whole state.

| Check, run in a copy of the staged files | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Punit-tests -Dtest='ExpenseCreationServiceTests,RecordingFinanceStoresTests,FinanceProjectionServiceTests,ExpenseSplitTests,ExpenseTermsFactoryTests,ApplicationModuleStructureTests,TestSelectionConventionsTests' test` | 100 tests, no failures |
| `./mvnw -B -ntp -Pe2e-tests -Dit.test='ExpenseCreationE2E,FinanceProjectionServiceE2E,GroupEventListenerE2E,JooqFinancialHistoryStoreE2E,FinanceExpenseSchemaE2E' verify` | 43 tests, no failures |
| Five temporary mutations: open state ignored, participants treated as preceding, revision advanced before the rule, caller state ignored, another journal author | Each makes a test fail |

**Self-review**

- The rejection, root-state and 13108-participant cases (EXM-T06, T13, T22) are E2E tests, not Integration tests as planned. The Integration harness permits exactly one logical segment and cannot seed state before a service opens its own; E2E tests seed committed state and compare the whole committed state after each rejection, which is the stronger evidence.
- The first E2E run failed in the bulk actor seed, which bound timestamps as text; the seed casts them now.
- A unit test first expected the equal-split remainder for the first participant of the request. `SplitCalculator` gives it to the lowest ID; the expectation was wrong, not the code.
- `ExpenseVersion` orders shares with `UUID.compareTo`, `SplitCalculator` by the canonical spelling. Only the list order differs, never an amount.
- `ExpenseSplit` and `ExpenseVersion` check the same share invariants. `ExpenseSplit` exists before a revision is allocated and decides the copy rule, so both remain.

**Decided at Gate E**

- **E1 (2026-12-02):** EXM-T06, T13 and T22 are E2E tests. The exception covers these cases only; the other planned Integration tests stay at their level.
- **E2 (2026-12-02):** Service-level tests admit callers through `GroupEvidenceTestFixture`.

**Outstanding:** the full Unit, Integration and E2E suites (Phase I, maintainer), the pipeline result, and the creation parts of EXM-T13 and T14 at route level (Phase G).

### Phase F - Correct and remove

**Status:** Implemented and approved at Gate F by the maintainer (2026-12-02), including the [decisions F1 and F2](#decisions). **Baseline:** `0a71899`.

**Result**

- `ExpenseMutationProtocol.editableVersion` holds rows 7 to 9 of the failure table once for both operations: the latest version must exist and be live, the caller must have paid it, and the expected revision must equal its revision. A removed expense is not found whatever the expected revision, and the payer is checked before the revision.
- `ExpenseCorrectionService`: participants of the latest version may stay in any state, every other participant must be active, and `ExpenseSplit.retaining` keeps the stored shares of an equivalent split. Key and payer come from the latest version; the change is an `update`.
- `ExpenseRemovalService` appends `tombstoneAt` of the latest version as a `delete` change, without a participant check.
- `ExpenseTermsFactory.correctionFrom` reports an invalid expected revision first, as the first property of the request, within the limit of B1.
- Integration harness: `IntegrationTestScope.seed` writes setup state through the rollback transaction before the service opens its segment and fails afterwards. The shared Integration context imports the test identity and evidence configurations, so service tests bind callers like the E2E tests; unbound operations stay anonymous. `FinanceTestFixture` seeds roots, actors and expenses on such a connection as well.
- `ExpenseTestValues` holds the input, version and result helpers of the expense tests; the creation tests use it too.

| Check, run in a copy of the staged files | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Punit-tests -Dtest='Expense*Tests,ParticipantEligibilityTests,RecordingFinanceStoresTests,FinanceProjectionServiceTests,ApplicationModuleStructureTests,TestSelectionConventionsTests' test` | 185 tests, no failures |
| `./mvnw -B -ntp -Pintegration-tests verify` (all Integration tests, because the shared context changed) | 115 tests, no failures (corrected in Phase I from 123, which no recorded output supports) |
| `./mvnw -B -ntp -Pe2e-tests -Dit.test='ExpenseCorrectionAndRemovalE2E,ExpenseCreationE2E,FinanceProjectionServiceE2E,GroupEventListenerE2E,FinanceProjectionConcurrencyE2E' verify` | 34 tests, no failures |
| Five temporary mutations: removed version treated as live, revision compared before payer, former participants ignored, stored shares never copied, revision compared with the group head | Each makes a test fail |

| Test | Level and class |
| --- | --- |
| EXM-T07, T09, T10; T13 for both operations (E1) | E2E, `ExpenseCorrectionAndRemovalE2E` |
| EXM-T08, T11, T12 | Integration, `ExpenseCorrectionAndRemovalIT` |
| EXM-T14 for both operations; rules behind T08 to T12 | Unit, `ExpenseCorrectionAndRemovalServiceTests` |

**Self-review**

- An Integration test permits one segment, so each correction in EXM-T08, T11 and T12 is its own test operation with its own seeded group. "After the payer rejoins" is a seeded active payer with a later membership revision. The committed sequence through the real projection service follows in Phase H (F2).
- In an Integration test, a rejected segment is not physically rolled back before the inspection. The rejection tests therefore show directly that nothing is written before the last check.
- `IntegrationTestScope.seed` writes with the application role through the harness's connection, outside any logical segment. The harness test `RollbackTransactionsIT` covers visibility in the segment, rejection once it started and the rollback.
- Share lists read back from PostgreSQL are compared as sets where random IDs decide the canonical order.

**Decided at Gate F**

- **F1 (2026-12-02):** The Integration seeding facility and the test identity and evidence stay in the shared Integration context.
- **F2 (2026-12-02):** Phase H adds a committed removal and rejoin of the payer through the real projection service.

**Outstanding:** the full Unit, Integration and E2E suites (Phase I, maintainer), the pipeline result, and the route-level parts of EXM-T13 and T14 (Phase G).

### Phase G - Routes

**Status:** Implemented and approved at Gate G by the maintainer (2026-12-02), including the [decisions G1 and G2](#decisions). **Baseline:** `b600b27`.

**Result**

- `ExpenseController` registers the three routes under `/api/finance/v1/groups/{groupId}/expenses` with `@ApiAccess`. Each handler rejects noncanonical path identifiers through `ExpenseCommands`, dispatches exactly one operation through `OperationIngressDispatcher` and maps the result with `ExpenseMutationResult` and `ExpenseProblems`. Membership, validation and every state decision stay in the operations, so the order of the failure table holds at route level.
- Creation answers `201` with `Location: /api/finance/v1/groups/{groupId}/expenses/{key}`; correction and removal answer `200` without `Location`. Successes set `Cache-Control: no-store`; problem responses are non-cacheable through the attestation protocol writer or the API security chain's default headers.
- Removal reads the raw values of `expectedRevision`. A list-typed parameter would split one value at commas, so `R,` would be accepted as `R`; a temporary mutation to that binding made a test fail.
- `GroupAttestationTestKeys` in the shared test support holds the Group signing key and the settings that enable the production issuer and consumer. The Group authorization tests use it instead of their own copy, and the Finance HTTP E2E acquires real attestations with it.

| Check, run in a copy of the staged files | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Punit-tests -Dtest='Expense*Tests,GroupAuthorizationHttpTests,AuthorizationSmokeFixtureTests,ApplicationModuleStructureTests,ModuleVerificationFixtureTests,TestSelectionConventionsTests' test` | 198 tests, no failures |
| `./mvnw -B -ntp -Pe2e-tests -Dit.test='ExpenseHttpE2E,GroupAttestationE2E' verify` | 5 tests, no failures |
| Two temporary mutations: `expectedRevision` bound as a list; group readiness checked in its own segment before membership | Each makes a test fail; the second only the non-disclosure test |

| Test | Level and class |
| --- | --- |
| EXM-T20; EXM-A01 to A03 with real credentials; T21 with the frontend payloads and Tomcat's query parsing | E2E, `ExpenseHttpE2E` |
| EXM-T21 at route level; EXM-A04; the route-level parts of T13 and T14 | Unit (component), `ExpenseControllerTests` |
| EXM-T23 | Unit, `ApplicationModuleStructureTests` and `ModuleVerificationFixtureTests` |

**Self-review**

- `ExpenseControllerTests` runs the production servlet stack, security chain and bearer ingress, with recording stores in place of the PostgreSQL adapters and test evidence ([E2](#decisions)). Its stores are private to its own application context, and its methods run sequentially.
- `ExpenseHttpE2E` commits Group membership and Finance state directly, so no asynchronous projection can race with the requests. The attestation clock is replaced by a non-default-candidate `AdjustableClock`, so only issuance and verification of attestations see the advanced time.
- Non-disclosure is compared on status, `Content-Type`, `Cache-Control`, `WWW-Authenticate` and the body with the path's group ID neutralized, for an open, a provisioning, a rootless and a missing group, each for a member and an outsider without evidence.
- No production code outside `finance.internal.api` changed; the module structure tests pass without a new dependency.

**Decided at Gate G**

- **G1 (2026-12-02):** A body on `DELETE` and unknown query parameters are ignored, not rejected, as on the Group routes.
- **G2 (2026-12-02):** Successes send `Cache-Control: no-store`; problem responses keep the challenge's `no-store` or the security chain's default headers.

**Outstanding:** the full Unit, Integration and E2E suites (Phase I, maintainer) and the pipeline result.

### Phase H - Concurrency and failure evidence

**Status:** Implemented and approved at Gate H by the maintainer (2026-12-02), including the [decision H1](#decisions). **Baseline:** `0dfe7a2`.

**Result**

- `ExpenseConcurrencyE2E` (EXM-T15 to T17): a fixture transaction holds the root lock, and the operations are queued behind it one at a time, each only after `PostgresLockWaits` reports it waiting. The cases cover:
  - Two corrections with the same expected revision: one success, one conflict.
  - A correction and a removal in both orders: one success, then a conflict or not found.
  - Two expenses and a creation of one group: consecutive revisions.
  - Another group, which commits while the first root is locked.
  - A creation and a participant's removal through the real projection service, in both orders. The later one decides on the committed state of the earlier one, and the removal never advances the head.
- `ExpenseCorrectionAndRemovalE2E` gained the committed removal and rejoin of the payer through the projection service ([F2](#decisions)). The correction is rejected as inactive without effect, then succeeds once the rejoin is committed.
- `ExpenseFailureE2E` (EXM-T18, T19 at the service boundary): for creation, correction and removal, a fault after the root was advanced, after the version, after a share and after the journal entry. Each failure propagates, the complete committed Finance state is unchanged, and the next success uses the same revision. `CommitFailures` fails the physical commit: no success result, exactly one attempt.
- `ExpenseHttpE2E` (EXM-T19 over HTTP): a deferred constraint trigger fails the real commit behind the route. The client gets the generic `500 internal_error` body, nothing is committed, the server makes exactly one attempt, and the next request succeeds at the same revision.
- `FinanceFaultTriggers` installs the fault points as the migration role after migration: `AFTER` row triggers on the four tables and a deferred constraint trigger, armed through a test table. A sequence counts journal inserts across rollbacks, because sequences are not transactional. No production code changed in this phase.
- `ProjectionDispatch` is public, so expense tests change membership through the real projection service.

| Check, run in a copy of the staged files | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=4 -Dit.test='ExpenseConcurrencyE2E,ExpenseFailureE2E,ExpenseCorrectionAndRemovalE2E,ExpenseHttpE2E,ExpenseCreationE2E,FinanceProjectionConcurrencyE2E,FinanceProjectionServiceE2E,GroupAttestationE2E' verify` | 44 tests, no failures, before the failure cases were extended to correction and removal |
| The four new or changed classes, with four workers, repeated twice; `ExpenseFailureE2E` again after the extension | No failures; 13 failure cases |
| `./mvnw -B -ntp -Punit-tests -Dtest='TestSelectionConventionsTests,ApplicationModuleStructureTests,ModuleVerificationFixtureTests' test` | 28 tests, no failures |
| Two temporary mutations: no row lock in `lockExisting`; history append failures swallowed | 4 of 5 concurrency tests fail (the other-group case blocks on the revision update and passes); 9 of 13 failure cases fail (every fault inside the append) |

**Self-review**

- The fault "after advancing the revision" is an `AFTER UPDATE` trigger on `finance.groups`, not a Java wrapper. The failing statement undoes its own update, so this case shows that a failure of the advance leaves nothing. The rollback of an advance that had completed is shown by every later fault point, starting with the version.
- Queue order behind a held row lock is PostgreSQL's grant order, which the projection concurrency tests already rely on. Each operation is queued only after the previous one is observed waiting.
- Every scenario owns a disposable database. The fault table and sequence exist only there; the attempt counter is compared relative to seeding, because seeding inserts journal entries too.
- In EXM-T15 the second operation waits on the fixture's held lock, and after its release on the first operation's lock. Both waits are observed through `pg_blocking_pids`.

**Decided at Gate H**

- **H1 (2026-12-02):** The fault after advancing the revision stays a trigger inside the update statement; no store wrapper is added.

**Outstanding:** the full Unit, Integration and E2E suites (Phase I, maintainer) and the pipeline result.

### Phase I - Aggregate acceptance

**Status:** Implemented and accepted by the maintainer (2026-12-02), including the [decisions I1 and I2](#decisions). **Baseline:** `3b38778`; the merge commit is `700c4ea`.

**Review findings and resolutions**

The complete branch was reviewed against the specification and the review checklist. Four findings changed the branch:

- **P4.1b changed the write contract after the gate.** `origin/task/p4.1b-shared-writes` advanced from `0a2ea36` to `c225b92`. Its follow-up C1 removed `FinancialHistoryStore.newExpenseKey()`: logical identities are UUIDv7 generated by the application with the singleton `UuidV7Generator` of the new `shared::identifiers` module (P4.1b HIS-P01). Its follow-up C2 reads the latest version in one multiset statement. Creation still called `newExpenseKey`, so the branch could not be integrated with P4.1b's final state. Resolution: `c225b92` is merged into this branch together with the adaptation, so the result builds. `ExpenseCreationService` generates the key with the injected generator, Finance declares `shared::identifiers`, and `ApplicationModuleStructureTests` pins it. The recording stores no longer issue keys; the creation unit test checks version 7 and the timestamp of a fixed clock. [D6](specification.md#design-decisions) is amended accordingly, which needs the maintainer's approval ([I1](#decisions)).
- **Eligibility read actors that cannot change the outcome.** A correction read the state of every participant, although participants of the preceding version may stay whatever their state (EXM-O05). On a large expense this read every actor of the group for nothing. Resolution: `ParticipantEligibility.mustBeActive` selects the participants the preceding version did not have, and the protocol reads only their states. It reads no actor when nobody is added. Outcomes are unchanged: `ParticipantEligibilityTests` covers the selection, and the existing EXM-T09 cases still pass.
- **Four E2E classes each defined their own dispatch helpers.** They are consolidated in the test helper `ExpenseDispatch`, which binds caller and membership evidence the same way for every operation.
- **Plan inaccuracies.** The Phase F record reported 123 Integration tests; a rerun of the same command at `3b38778` reports 115, and no recorded output supports 123. The Phase E task and records that named `uuidv7()` and `newExpenseKey` now refer to the shared generator.

The other checklist areas raised no further findings. The order of checks exists once in `ExpenseMutationProtocol`, no rejection writes, and every write runs after the root lock in one segment. Finance reads other contexts only through published APIs and events, and every failure maps to a fixed problem text. Phases E to H record the evidence. `V202612010910` is still the latest migration on `main` and every remote branch, and the branch contains `main` at `df9019b`.

The maintainer runbook for the six manual scenarios is [acceptance-runbook.md](acceptance-runbook.md). It runs every request through the HTTPS edge of the local Compose stack and states the expected responses and committed rows for each step. On the maintainer's request it is automated as [acceptance.py](acceptance.py), which checks every response and the complete committed Finance state after each scenario. The agent ran the script against the local stack built from `700c4ea`: 81 checks passed, also on a second run in the same database. With a deliberately wrong expectation, the affected checks fail with expected and actual values. The Markdown helpers themselves were not executed; the script is the tested path.

| Check, run in a copy of the staged files | Outcome |
| --- | --- |
| Merged tree, Unit: `./mvnw -B -ntp -Punit-tests test` | 197 tests, no failures |
| Merged tree, Integration: `./mvnw -B -ntp -Pintegration-tests verify` | 114 tests, no failures; the merge removed one P4.1b Integration test that its unit tests replace |
| Merged tree, E2E: the Finance, Identity and history store classes touched by the merge, four workers | 129 tests, no failures |
| After the eligibility change, `./mvnw -B -ntp -Punit-tests -Dtest='Expense*Tests,ParticipantEligibilityTests,RecordingFinanceStoresTests,ApplicationModuleStructureTests,ModuleVerificationFixtureTests,TestSelectionConventionsTests' test` | 199 tests, no failures |
| After the eligibility change, `./mvnw -B -ntp -Pintegration-tests -Dit.test='Expense*IT' verify` | 14 tests, no failures |
| After the eligibility change, `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=4 -Dit.test='Expense*E2E' verify` | 32 tests, no failures |

**Decided at Gate I**

- **I1 (2026-12-02):** Expense keys are generated by the application with the shared `UuidV7Generator`; the amended D6 is approved.
- **I2 (2026-12-02):** The P4.1b follow-ups and their adaptation are committed as one merge commit, so every commit builds.

**Maintainer acceptance (2026-12-02)**

- The full Unit, Integration and E2E suites and `cd deploy && ./scripts/test-compose.sh` were run on `700c4ea` and reported green; the test counts were not recorded.
- The six manual scenarios were run with [acceptance.py](acceptance.py) and passed.
- The implementation behavior is accepted.

**Outstanding:** the pipeline result; the two notifications in [Baseline and prerequisites](#baseline-and-prerequisites). If P4.1b changes again before it merges into `main`, this branch merges it again.

### Phase J - Documentation

**Status:** Implemented and approved at Gate J by the maintainer (2026-12-02). **Baseline:** `95787d9`.

**Result**

- [Persistence architecture](../../../architecture/persistence.md):
    - The expense history section describes the bounded payment domains: their base domains, the bound on single constituents only, and the runtime grant.
    - A new section, [Expense mutation operations](../../../architecture/persistence.md#expense-mutation-operations), explains the shared protocol and the rules of creation, correction and removal. It also covers serialization with membership projection, failure and commit semantics, and the HTTP adapter.
    - The verification boundary lists the expense mutation tests.
    - The statement that no application code writes the tables was already replaced in P4.1b by `FinancialHistoryStore` as the only writer; this phase keeps that wording.
- [Phase 4 foundation](../../integration/phase-4-foundation.md):
    - The status line names P4.0 as approved (Q6) and P4.2 as implemented.
    - The schema note names the implemented migration.
    - The REST section states that the mutation routes are implemented and attestation-protected, while the read routes remain requirements.
- [Security design](../../../stack/security.md): the status line and the attestation section name Finance's expense mutations as the first production consumer, including the separate actor check that stops a removed member, with P4.5 still open. The route table lists the expense mutation routes as implemented instead of a planned Finance example.
- [Domain model](../../../data-model-design.md): the status line names the implemented expense operations and the approved P4.0 handoff.
- The search for statements that describe expense mutations or the monetary migration as future work found two more:
    - [Application architecture](../../../architecture.md) listed Finance's old dependencies. It now describes the expense mutation services and the complete set of declared dependencies.
    - The [Phase 5 foundation](../../integration/phase-5-foundation.md#shared-monetary-storage-contract) asked P4.2a to coordinate a future bound migration. It now names the implemented migration that P5 reuses.
- The [Phase 3 foundation](../../integration/phase-3-foundation.md) needs no change: it describes P3.3's scope and the shared write obligation, both still accurate. The backlog is updated in Phase K, after the merge.

**Self-review**

- Every new statement was checked against the code: the protocol and its order of checks, the single-statement lookup of added participants, share copying, final removal, and the challenge's requirement and caching policy.
- Statements about tests name only behavior that the records of Phases E to H show.
- `git diff --check` passes. A local script resolved every relative link and heading anchor in the six changed documents.

### Phase K - Independent review and merge

**Status:** Agent part implemented and staged for review; the pipeline, the handovers and the merge authorization are outstanding. **Baseline:** `f8914d5`.

**Integration**

- `a497503` merges `origin/task/p4.1b-shared-writes` at `3a2fe24`. The commit message names its follow-up C3 (`f56c57f`); the merged head also contains P4.1b's merge of `main` at `c1c5f94` (the P5.4 settlement frontend) and its backlog commit marking P4.1 complete. P4.1b is not yet merged into `main`.
- Conflicts in Finance's `package-info.java`, `ApplicationModuleStructureTests`, `architecture.md`, `persistence.md`, the Phase 4 foundation's status line and the backlog were resolved. P4.2's declared Finance dependencies are kept. P4.1b's refined test wording and P5.4's status sentence are kept in the documentation. In the backlog, P4.1b's completion is kept together with P4.2's description.
- **P4.1b defect.** P4.1b's new `JooqFinancialHistoryStoreE2E.occupiedLifecycleRevisionRejectsExpenseAppendAndRollsBackPartialWrites` fails on `3a2fe24` itself: it compares a jOOQ `Result` with a plain sublist, and `Result.equals` accepts only another `Result`. The merge carries a one-line fix that compares plain lists; [handovers.md](handovers.md#p41b-owner) gives it to the P4.1b owner, so the same change merges cleanly.
- `V202612010910` is still the latest migration on `main` and every remote branch. No merged change touches a migration; the jOOQ freshness check is left to the pipeline.

**Independent review**

A separate agent with a fresh context reviewed P4.2's own changes (`git diff 3a2fe24 HEAD`) against the specification, the decisions and the review checklist. It ran the Unit gate and the P4.2 Integration and E2E classes, and found nothing blocking and nothing that should be fixed. Its three nits:

| Nit | Resolution |
| --- | --- |
| `persistence.md` said a rejected mutation's segment *abstains*; `executeWrite` returns `rollback`, as the specification and the protocol's Javadoc say. | Fixed: the segment *rolls back*. |
| The `Location` path repeated the route as a string literal instead of deriving it from the controller's `EXPENSES` constant. | Fixed with `UriComponentsBuilder`; `ExpenseControllerTests` and `ExpenseHttpE2E` compare `Location` with the called route. |
| `CanonicalUuid` is a fourth copy of the canonical UUID round-trip rule, next to Group Management's attestation scope and evidence parsing and the shared JWT claims. | Deferred as a follow-up ([K3](#decisions)): consolidating it into `shared::identifiers` changes Group Management and the shared security code, outside P4.2's scope. Behavior is correct and identical in all four places. |

The reviewer confirmed the admission order and non-disclosure, the failure order, the single-segment protocol with one revision advance, participant eligibility, share copying, the payer and journal-author invariants, the input and JSON rules, the HTTP mapping, the migration, the module dependencies and the documentation.

**Handovers**

[handovers.md](handovers.md) holds one note per counterpart in the [coordination table](specification.md#coordination): P4.1b (WRT agreement, the defect above, merge order), P4.3, P4.4c (routes, codes, field paths, attestation requirement), P4.5 (division of work and freshness) and P5.1a (payment domains and migration order). Sending the notes to the P4.1b and P5.1a owners also completes the two open items in [Baseline and prerequisites](#baseline-and-prerequisites).

| Check, run in a copy of the staged files | Outcome |
| --- | --- |
| Merged tree, `./mvnw -B -ntp -Punit-tests -DtestParallelism=4 test` | 802 tests, no failures |
| Merged tree, `-Pintegration-tests -Dit.test='JooqFinancialHistory*IT,Expense*IT,Finance*IT' verify` | 22 tests, no failures |
| Merged tree, `-Pe2e-tests -Dit.test='JooqFinancialHistory*E2E,Expense*E2E,FinanceExpenseSchemaE2E' verify` | 53 tests, one failure before the fix (the P4.1b defect), none after |
| P4.1b alone at `3a2fe24`, `-Pe2e-tests -Dit.test=JooqFinancialHistoryStoreE2E verify` | Same failure, confirming it is P4.1b's |
| After the review fixes, `ExpenseControllerTests`, `ApplicationModuleStructureTests` and `ExpenseHttpE2E` | 25 tests, no failures |

**Outstanding:** the pipeline result for the branch head, including the jOOQ freshness job; sending the handover notes and recording the P4.1b owner's answer; the merge of P4.1b into `main` ([K1](#decisions)); the maintainer's merge authorization; the final backlog commit.
