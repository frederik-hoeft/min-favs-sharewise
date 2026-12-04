# P5.1a handoff

The Settlement schema and generated Finance metadata are available on the task branch, based on merged P4.2 (`main` at `207684ae`). This handoff is prepared for the downstream owners; integrate from the merged schema revision, not a separately recreated migration or handwritten generated sources. The task owner reports a passing local `mvnw clean verify`; final CI (including generation freshness), operational acceptance, independent review and merge authorization are still required. See the [implementation plan](plan.md) for evidence and outstanding gates.

## Shared schema contract

The existing `V202612010910__finance_payment_domains.sql` supplies the positive/nonnegative bounded constituent domains. P5.1a adds the following two transactional migrations, in order:

| Version | Effect |
| --- | --- |
| `202612031430` | Add `settlement` before `group` to `finance.change_subject`. The old checks still reject the new subject. |
| `202612031431` | Create `finance.settlements`, restrict runtime privileges, add the exact-version journal reference and extend both named journal checks. |

Do not change these migration versions after application. Recheck global ordering when introducing subsequent migrations. The Settlement table uses `(group_id, key, revision)` as its primary key and `finance_settlements_group_revision_unique` for `(group_id, revision)`. All seven columns are required: `group_id`, `key`, `revision`, `sender_id`, `recipient_id`, `amount_minor`, `deleted`. The two party FKs reference `finance.actors(group_id, user_id)`; `finance_settlements_distinct_parties_check` excludes equal parties. `amount_minor` is `payment_minor1` (1 through 2147483647, backed by int8), `revision` is `bignatural1` and `deleted` defaults to false. The app role can read and insert history, but cannot update, delete, truncate or grant access to it. No independent Settlement timestamp, currency or allocation is added. No foreign key cascades.

The shared journal retains `(group_id, revision)` as its primary key. `settlement_key` is nullable and references `(group_id, key, revision)` of the exact Settlement version with MATCH SIMPLE. `finance_change_records_subject_payload_check` and `finance_change_records_subject_kind_check` admit Expense/Settlement create, update and delete with only their own entity key, or Group update with only `new_state` (`open`, `closed`, `archived`). Earlier journal rows retain all original fields; the new key is NULL. The schema does not enforce reverse journal existence, correct allocation of the group revision, immutable parties across versions, logical-key lifecycle or caller eligibility; these belong to the existing shared write protocol. See the [P5 foundation](../../integration/phase-5-foundation.md#p5-schema-reference-financesettlements).

## P4.2 / P4.3 owners

P4.2's payment domains and Expense write implementation remain unchanged. The local baseline includes its merged review fixes. Expense journal rows continue to carry only `expense_key`; no adapter change is needed for existing mutations. P4.3a should coordinate its history projections with P5.1c to avoid a parallel journal provider; use the [P5 read contract](../../integration/phase-5-foundation.md#rest-and-frontend-handoffs) and preserve exact selected-version provenance. The schema does not change current Expense behavior or balance arithmetic; once Settlement writes exist, Expense-only balances no longer describe complete positions.

## P5.1b: mutation owner

Extend the existing `FinancialChange` hierarchy and `FinancialHistoryStore` rather than create a separate writer. Under the caller-owned group lock and segment, allocate one revision, write the complete immutable Settlement version and append the journal at that coordinate. Generate logical UUIDv7 keys in the application once using `UuidV7Generator`. A correction changes only the amount; deletion copies the preceding parties and amount. Either active admitted party may author the change; the other may be retained and inactive. The FK only establishes actor existence, not authorization or activity. Preserve expected-entity-version and confirmed rollback/uncertain commit semantics. The journal PK rejects occupied coordinates across all subjects even though each entity table has its own unique revision key.

## P5.1c: query owner

The actual generated `SETTLEMENTS` table and `SettlementsRecord` expose the seven fields; the revision and amount map to `Long`, not arbitrary-precision aggregates. `CHANGE_RECORDS.SETTLEMENT_KEY` is nullable. Use `CHANGE_RECORDS.settlements()` for the exact-version reference (all three FK columns), alongside the existing `expenses()` path. The default nullable path renders a left outer join in the reviewed metadata probe; preserve other journal subjects when projecting both entity payloads. `SETTLEMENTS.changeRecords()` is the inverse exact-version path. `SETTLEMENTS.settlementsGroupIdSenderIdFkey()` and `SETTLEMENTS.settlementsGroupIdRecipientIdFkey()` navigate the respective same-group actors; `SETTLEMENTS.groups()` navigates the root. Keep these generated types private to Finance persistence adapters. Select the latest version at or before the resolved bound before filtering tombstones; specialized histories retain deletion versions. Join provenance on the exact immutable version, not the current logical key alone. See the [P5 read contract](../../integration/phase-5-foundation.md#rest-and-frontend-handoffs).

## P5.2 / P5.3 owners

P5.2 extends the existing exact balance projection with signed Settlement contributions (sent positive, received negative), using effective versions at the same resolved snapshot. Do not apply payment-domain bounds to aggregate positions. P5.3 uses the same root lock/revision/journal protocol and shared balance capability; a lifecycle entry is a Group update with both entity keys NULL. No schema change for that payload is required. Lifecycle authorization, terminal archival and exact all-actor zero checks remain provider responsibilities.

## Verification and integration

The focused PostgreSQL schema suite is now split by responsibility; run it with:

```bash
cd src/backend/sharewise
./mvnw -B -ntp -Pe2e-tests -Dit.test='Finance*SchemaE2E,FinanceHistoryMigrationE2E' clean verify
```

The 180-case journal matrix expects nine valid combinations, with real FK targets even for invalid dual-key payloads. The version-pinned upgrade tests cover the original history schema, monetary domains and both Settlement migrations. Existing writer and mutation regression tests remain in the full Maven verification. The local offline A3 build passed 803 Unit tests and metadata checks, and the task owner reports green full local Maven verification. Final CI, including `verify-backend-jooq-codegen`, and operational acceptance are separate gates; no Settlement endpoint, complete balance or lifecycle workflow is delivered by this schema task. The [implementation plan](plan.md) records the remaining gates and actual owner notifications.
