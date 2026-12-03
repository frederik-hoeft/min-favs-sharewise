# P5.1a - Settlement and journal schema: specification

**Status:** Approved by the task owner on 2026-12-03; schema, tests and generated metadata implemented; task owner reports successful local `mvnw clean verify`. Final CI/freshness, operational acceptance and independent review remain open. **Scope:** [P5.1a](../backlog.md#phase-5---settlements-and-financial-lifecycle-vertical-slice). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md); see the [implementation plan](plan.md).

## Architectural solution and prerequisites

Finance owns Settlement history alongside Expense history. This task extends the physical schema and the committed Finance jOOQ metadata, not the application operations. The [authoritative ERD](../../../assets/er-data-model.pdf) defines the visual schema; the [Phase 5 foundation](../../integration/phase-5-foundation.md#p5-schema-reference-financesettlements) defines its additional structural constraints, provenance and application invariants. The [Phase 3 foundation](../../integration/phase-3-foundation.md), [Phase 4 foundation](../../integration/phase-4-foundation.md) and [persistence architecture](../../../architecture/persistence.md) define the existing root, actor, transaction and history boundaries. P5.0 is the approved design gate; material departures return to that gate.

The supplied rebased task snapshot `2bff7c7df0c2f68fc6b91bdd03acfb70493f00b0` includes P4.2. P4.2 subsequently merged at `207684ae` and the task branch incorporates that merge. Its latest migration is `finance/V202612010910__finance_payment_domains.sql`. The two payment domains, converted Expense and Allocation columns, generated metadata and existing monetary upgrade tests are present. Reuse this work exactly; no duplicate domain, renumbering or amendment to the P4.2 migration. The task uses the actual merged P4.2 baseline; recheck current `main` and migration ordering before merge. P4.3 remains with the P4.2/P4.3 owner; it is not a schema prerequisite.

The existing schema already supplies `finance.groups`, `finance.actors`, `finance.expenses`, `finance.allocations`, `finance.change_records`, `group_state`, `bignatural0`, `bignatural1`, `payment_minor0`, `payment_minor1`, `split_strategy`, `change_kind` and `change_subject`. Only the last enum needs extension. The existing typed `FinancialHistoryStore` continues to write Expense versions; P5.1b extends it for Settlements and P5.3a extends it for lifecycle operations. P5.1a introduces no competing writer, business validation, transaction, revision allocator or published module dependency.

## Schema requirements

All new Settlement columns are NOT NULL. Primary and foreign keys keep PostgreSQL's default constraint names; additional unique and CHECK constraints have explicit names following P4.1a. The SQL below specifies the required resulting schema, not changes to previously applied migrations.

| ID | Requirement |
| --- | --- |
| SET-S01 | Reuse `finance.payment_minor1` for `settlements.amount_minor`: inherited positive lower bound and maximum 2147483647 on `int8`. Retain `payment_minor0` for Allocation shares, `payment_minor1` for Expense totals and their existing usage privileges. Do not narrow financial revisions, balance contributions or exact aggregate Money. |
| SET-S02 | `finance.settlements` has the seven columns below, with immutable version PK `(group_id, key, revision)`, named unique key `(group_id, revision)`, same-group actor FKs, direct root FK and distinct-parties CHECK. No generated key, independent timestamp or new business fields. |
| SET-S03 | Extend `finance.change_subject` to `expense`, `settlement`, `group` (in that order as in the ERD). Preserve existing labels, ownership and ACLs; `change_kind` stays unchanged. |
| SET-S04 | Add nullable `settlement_key uuid` to the journal with no default and exact-version FK `(group_id, settlement_key, revision)`, `MATCH SIMPLE`, no cascade. Preserve all existing journal columns, types, defaults, PK and FKs. |
| SET-S05 | Replace the two named journal CHECK constraints with the positive alternatives below. Invalid combinations evaluate to FALSE, not SQL UNKNOWN; unrecognized future subjects fail closed. No provisioning lifecycle entries; `group` only allows `update`. |
| SET-S06 | Extend P4.1a's append-only contract (EXP-S07). Runtime `sharewise_app` has only SELECT/INSERT on Settlements. Revoke UPDATE/DELETE granted by the existing platform default privileges; verify TRUNCATE, REFERENCES and TRIGGER are also absent, and no PUBLIC privileges or grant options exist. The table is owned by `sharewise_migrator`. Preserve the existing history-table, enum/domain and P3 root/actor privilege contracts. |
| SET-S07 | Use two forward-only, transactional Finance migrations after the existing payment-domain migration and after all migrations in the integrated baseline. Commit the enum addition before any use of its new value in the expanded CHECK expressions. Do not change Flyway ordering or group the migrations into a single transaction. No data backfill, historical DDL rewrite or destructive operation. Preserve every old row and value; the new column is NULL for old entries. The intermediate enum-only state still rejects Settlement entries through the old checks. |
| SET-S08 | Regenerate the Finance-owned jOOQ metadata using the actual Maven generator against migrated PostgreSQL 18. Verify freshness from clean generated output and compile production and test sources; no hand edits, fake metadata or freshness exceptions. No generated changes to other bounded contexts unless separately justified by an upstream reconciliation. |

### Settlement table

```sql
CREATE TABLE finance.settlements (
    group_id uuid NOT NULL,
    key uuid NOT NULL,
    revision finance.bignatural1 NOT NULL,
    sender_id uuid NOT NULL,
    recipient_id uuid NOT NULL,
    amount_minor finance.payment_minor1 NOT NULL,
    deleted boolean NOT NULL DEFAULT false,
    PRIMARY KEY (group_id, key, revision),
    CONSTRAINT finance_settlements_group_revision_unique UNIQUE (group_id, revision),
    FOREIGN KEY (group_id) REFERENCES finance.groups (id),
    FOREIGN KEY (group_id, sender_id) REFERENCES finance.actors (group_id, user_id),
    FOREIGN KEY (group_id, recipient_id) REFERENCES finance.actors (group_id, user_id),
    CONSTRAINT finance_settlements_distinct_parties_check CHECK (sender_id <> recipient_id)
);

REVOKE UPDATE, DELETE ON TABLE finance.settlements FROM sharewise_app;
```

A logical key is group-scoped and stable across versions. P5.1b generates it once with the shared `UuidV7Generator`, as P4.2 does for Expenses. UUID timestamps are not business timestamps or ordering guarantees. Revision is the positive group-local financial coordinate, not a per-Settlement counter. An inactive retained actor is still a valid FK target. There are no foreign keys into other contexts, no cascade actions (`NO ACTION` for update and delete), no extra indexes beyond the PK and unique constraint, and no triggers.

### Journal extension

The first migration contains only the enum change:

```sql
ALTER TYPE finance.change_subject ADD VALUE 'settlement' BEFORE 'group';
```

The second migration creates the Settlement table, applies its runtime privilege restriction and extends the existing journal:

```sql
ALTER TABLE finance.change_records
    ADD COLUMN settlement_key uuid,
    ADD FOREIGN KEY (group_id, settlement_key, revision)
        REFERENCES finance.settlements (group_id, key, revision) MATCH SIMPLE,
    DROP CONSTRAINT finance_change_records_subject_payload_check,
    DROP CONSTRAINT finance_change_records_subject_kind_check,
    ADD CONSTRAINT finance_change_records_subject_payload_check CHECK (
        (subject = 'expense' AND expense_key IS NOT NULL
            AND settlement_key IS NULL AND new_state IS NULL)
        OR (subject = 'settlement' AND expense_key IS NULL
            AND settlement_key IS NOT NULL AND new_state IS NULL)
        OR (subject = 'group' AND expense_key IS NULL
            AND settlement_key IS NULL AND new_state IS NOT NULL
            AND new_state IN ('open', 'closed', 'archived'))
    ),
    ADD CONSTRAINT finance_change_records_subject_kind_check CHECK (
        subject IN ('expense', 'settlement')
        OR (subject = 'group' AND kind = 'update')
    );
```

| Subject | `expense_key` | `settlement_key` | `new_state` | Allowed kinds |
| --- | --- | --- | --- | --- |
| `expense` | Required | NULL | NULL | `create`, `update`, `delete` |
| `settlement` | NULL | Required | NULL | `create`, `update`, `delete` |
| `group` | NULL | NULL | `open`, `closed`, `archived` | `update` |

The new nullable column is physically appended by `ALTER TABLE`; its diagram position has no semantic significance. `MATCH SIMPLE` exempts a missing subject-specific key from its composite FK, while the CHECK requires the correct key for the selected subject. Both keys being set is invalid even if both references exist. The common journal PK `(group_id, revision)` remains the aggregate-wide uniqueness safety net, including cross-subject collisions. Neither per-table unique key alone provides that guarantee.

### Ownership boundary

The schema enforces local shape, amounts, same-group references and uniqueness. It does not authenticate callers, enforce active status, prove revision-allocation provenance, compare versions, or require a corresponding journal entry for every version. P5.1b must preserve distinct immutable parties across versions, allow amount-only corrections, copy prior amount/parties into tombstones, prevent resurrection, enforce bilateral authority and group eligibility, and append one exact journal record with the correct kind/author in the caller's root-locked segment. The root lock and exactly-once allocation remain caller preconditions. Confirmed rollback before commit leaves no newly committed mutation; failed commit may be uncertain. No retries, compensation, circular FKs, deferred business checks or second journal are introduced. P5.1c/P5.2 own effective-state selection and aggregation; P5.3 owns lifecycle transitions and archival.

**Out of scope:** Java Settlement domain values, mutation/read ports or adapters, REST DTOs or endpoints, lifecycle operations, frontend changes, monetary type redesign, cross-context FKs, payment execution/confirmation, matching, extra indexes, timestamps or business triggers. Generated jOOQ schema classes are not application domain values.

## Verification and acceptance

Organize the history schema regressions into focused E2E classes: `FinanceHistorySchemaE2E` (catalog and privileges), `FinanceExpenseSchemaE2E` (Expense/Allocation), `FinanceSettlementSchemaE2E` (Settlement), `FinanceJournalSchemaE2E` (journal payload and kind), and `FinanceHistoryMigrationE2E` (pinned upgrades). Share fixed SQL fixtures and assertions through `FinanceHistorySchemaTestBase`; each concrete test still owns its disposable `PostgresTestDatabase` and connections. Keep all P4.1a/P4.2 regressions, including their historical pinned migration targets. Do not weaken existing expectations simply because the new schema is additive.

| ID | Scenario | Required evidence |
| --- | --- | --- |
| SET-T01 | Current catalog and types | Exact seven columns, types, nullability and default; added journal column; enum ordering and effective usage/ownership; keys, all four new FKs (three on Settlement, one on journal), MATCH SIMPLE/NO ACTION, named checks, validated constraints, two additional indexes and no extra user triggers; existing Expense/Allocation/root/actor contracts preserved. `pg_basetype` confirms `bigint` underneath the payment domain. |
| SET-T02 | Valid history as runtime role | Complete create/correct/delete versions and matching journal entries; earlier rows unchanged, immutable parties in valid fixtures, full tombstone, default `deleted=false`, both sender and recipient as journal authors, inactive retained counterparty accepted in either direction. Same logical key in independent groups is legal. |
| SET-T03 | Identity and references | Unknown group, unknown sender/recipient, party only in another group, missing Settlement version, correct key at wrong revision or in wrong group, same-group author enforcement; use otherwise valid rows and expect SQLSTATE `23503`. No cascade; migration-role removal of referenced versions/actors/roots fails. |
| SET-T04 | Keys and journal coordinate | Duplicate version identity and different key at same group revision fail `23505`; duplicate journal coordinate across Expense/Settlement/Group subjects fails even when both referenced versions exist. Include same revision in different groups as valid. Preserve P4.1b's real-writer occupied-revision rollback regression. Raw schema fixtures may deliberately violate application-owned invariants to isolate individual constraints. |
| SET-T05 | Monetary and row domains | Amount 1 and 2147483647 accepted, zero/negative/2147483648 rejected (`23514`); revision zero/negative rejected and large positive int8 revision allowed; same party rejected with named CHECK; NULL for each required column rejected (`23502`) with other fields valid. Preserve P4.2's Expense and Allocation boundary tests. |
| SET-T06 | Exhaustive discriminator matrix | Enumerate 3 subjects × 3 kinds × 2 Expense-key presences × 2 Settlement-key presences × 5 state values (NULL, provisioning, open, closed, archived) = 180. Seed exact matching versions for each non-null key, including both if needed, and use unique revisions. Exactly 9 allowed combinations (all previous 6 plus 3 Settlement kinds). All other 171 fail `23514` naming a violated CHECK; single-violation cases must name that CHECK. Keep explicit invalid NULL-payload cases and null discriminator coverage. |
| SET-T07 | Privileges | Runtime can insert/read all history and cannot UPDATE, DELETE, TRUNCATE or ALTER Settlement; catalog verifies all forbidden privileges and absence of PUBLIC/grant options. Existing history restrictions, root/actor permissions and enum/domain grants remain intact. Migration role owns Settlement and journal. |
| SET-T08 | Incremental upgrade | Migrate disposable database to the immediate pre-P5.1a version, seed committed consistent Expense versions, shares, Group journal entries, roots and actors (including a closed/reopened group), snapshot all original fields deterministically. Apply enum migration alone, verify old data/constraints remain and `settlement` is still rejected by the old checks. Apply second migration, verify exactly the intended versions executed, old fields unchanged, all old `settlement_key` values NULL, no invented rows or revision changes, Flyway validation succeeds, and valid Settlement history can be added. Preserve earlier P4.1a and payment-domain success/failure upgrade regressions and their pinned targets. |
| SET-T09 | Generation and existing consumers | Actual migrated PostgreSQL code generation, byte-identical fresh regeneration and mandatory `verify-backend-jooq-codegen` CI job. Compile all consumers and run complete Unit/Integration/E2E profiles; verify Expense writes, history MULTISET, privileges, exact revision and rollback regressions under the extended schema. |
| SET-T10 | Operational acceptance | Human runs clean and incremental database migration workflow and deployed smoke on integrated revision; confirm backend starts, existing authenticated Expense operations remain compatible and schema/privileges are present through operational database verification. No Settlement endpoint or browser feature is claimed. Record exact commit, commands, results, unresolved gaps and independent review. |

For SET-T08, compare explicit pre-existing journal fields rather than `c::text` of the full row across the added-column boundary. The existing historical upgrade helper is valid for its pinned schema; preserve its coverage. Use deterministic order with group and revision (and key/participant where applicable). Avoid a broad latest-schema `amount_minor` lookup accidentally capturing the new Settlement column in the old two-column domain assertion. For SET-T06, do not accept FK errors as evidence of correct CHECK evaluation. Verify exact SQLSTATE and constraint where necessary. Tests that intentionally provoke errors use independent autocommit statements or explicitly finalized transactions, as in the existing fixture.

## Decisions and coordination

| ID | Decision proposed for approval |
| --- | --- |
| D1 | Develop on the supplied P4.2-inclusive task snapshot; do not extract or duplicate its payment-domain migration. Reconcile with actual merged P4.2 and `main` before merge. |
| D2 | Two transactional migrations, enum first, with a real commit boundary; no nontransactional DDL workaround or grouping override to avoid the boundary. |
| D3 | Preserve append-only privilege policy and exact existing journal constraint names; use `finance_settlements_group_revision_unique` and `finance_settlements_distinct_parties_check` for the additional Settlement constraints. |
| D4 | Extend existing schema tests rather than introduce a parallel fixture system; use a 180-case matrix and explicit old-column upgrade comparisons. |
| D5 | No speculative indexes or Java business abstractions in this task. P5.1b, P5.1c, P5.2 and P5.3 consume the generated schema through their own agreed ports. |
| D6 | Codegen and real database verification require an actual PostgreSQL 18 environment and the generator plugins; if absent locally, stop at the external generation handoff and integrate the maintainer-generated patch before final verification. |

P4.2's [handover](../p4.2-expense-mutations/handovers.md#p51a-owner) already identifies the payment-domain prerequisite and migration order. Notify its owner that the supplied baseline consumes this work and coordinate any remaining review changes before final integration. Supply migration versions, actual generated paths, constraint names and schema test evidence to P5.1b/P5.1c/P5.2 and P4.3; coordinate the single journal provider with P5.3. This task does not change the read/write REST contracts or close the integrated MVP gates.
