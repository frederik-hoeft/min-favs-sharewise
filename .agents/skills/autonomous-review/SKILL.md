---
name: autonomous-review
description: Self-review and quality gates for autonomous implementation. Use incremental verification at ordinary phase checkpoints, and full-suite Maven runs with gitignored local testParallelism at human gates, task completion and unchanged-baseline verification.
---

# Autonomous review and quality gates

Follow this skill at every autonomous implementation checkpoint, before a human review gate, and before declaring a task done. Ordinary checkpoints use self-review and [incremental verification](#incremental-verification). Full-suite runs belong at mandatory human gates, task completion and unchanged-baseline verification, and when the change's risk warrants an extra full run. Implementation still follows [engineering quality](../engineering-quality/SKILL.md); documentation follows [documentation](../documentation/SKILL.md). Independent merge-request review continues to use the [engineering review checklist](../engineering-quality/references/review-checklist.md).

## Self-review

Review the complete phase diff and the affected feature-branch call paths against the approved specification. Correct findings, re-verify, and repeat until no known substantive defect remains. Record each finding with severity, a short title, one sentence of disposition, and regression evidence. Write “No review findings” only after a genuine pass. Unresolved issues fail the checkpoint.

Examine:

- **System fit:** Is this already implemented? Would consolidation beat a parallel parser, validator, query, transaction primitive or service?
- **Design rationale:** Does the existing convention earn its keep? Is there a cleaner alternative that still matches the spec?
- **Ownership:** Clear service and module boundaries, purpose-built DI, declared `allowedDependencies`, no hidden singletons, leaky adapters, misplaced state or pass-through layers.
- **Behavior:** Established contract, valid and invalid input, compatibility, deterministic output, duplicates, ordering and precedence.
- **State:** Identity, versioning, lifecycle, invariants on every exit path, historical and provenance guarantees.
- **Concurrency:** Lock and consistency scope, stale updates, retry and idempotency, races, transaction finalization, no partial or orphaned state.
- **Integration:** Published contracts, event ordering and deduplication, authorization, cross-module consistency, negative paths and recovery.
- **Performance:** Operation-oriented persistence, database-side predicates and aggregations, bounded round trips, required post-lock snapshots and failure semantics.
- **Quality:** Cohesive names and packages, superseded paths removed, precise errors, tests and steady-state documentation.
- **Validation:** Actual compiler, test and analysis outcomes; fixture isolation under the configured worker count; honest environment gaps.

Apply small, cohesive improvements directly. Take larger low-risk consolidations when contracts stay stable. Stop for maintainer approval before a disruptive redesign, public-contract change or persistence-policy change. A known substantive defect or unsatisfied prerequisite blocks dependent work.

## Incremental verification

After implementation and after review fixes, run the **smallest test set that can prove the change**. Select tests by the boundary the change can break, including callers and consumers when a contract, schema or authorization path changed.

| Boundary | Tests |
| --- | --- |
| Domain, application policy, validation, pure logic | Matching `*Test` / `*Tests` |
| Persistence, SQL, constraints, rollback-visible state | Matching `*IT` |
| Physical commit, isolation, concurrency, multi-segment work, HTTP against the database | Matching `*E2E` |
| Module API or `allowedDependencies` | `ApplicationModuleStructureTests`; fixture tests if the rule itself changed |
| Frontend behavior | Matching files under `src/frontend/tests/` |
| Shared cross-language contract | Every in-repo consumer of that contract |

Passing Unit never establishes PostgreSQL correctness. Persistence, locking, constraints and commit behavior require Integration and/or E2E against PostgreSQL.

From `src/backend/sharewise`, select tests by owning artifact. A reactor-root `-Dtest=` selector is passed to every module and fails in modules that do not contain the class. Use the [backend test guide](../../../docs/development/tests.md) for `-pl` selection and the guarded single-class Unit command. Database suites stay at the host:

```bash
./mvnw -B -ntp -pl shared -Punit-tests -Dtest=ServiceScopeTests clean test
./mvnw -B -ntp -Pintegration-tests -Dit.test=FooIT,BarIT verify
./mvnw -B -ntp -Pe2e-tests -Dit.test=FooE2E,BarE2E verify
```

From `src/frontend`:

```bash
npx vitest run --config tests/vitest.config.mts tests/<file>
```

When `.agents/local.toml` is present, pass `-DtestParallelism=<n>` on Maven runs that execute more than one class or method-parallel Integration/E2E. Isolated class-level work uses these focused selectors, not a full suite. These incremental commands may reuse existing build outputs. Compile tests that cannot execute locally and record the missing capability. An unavailable check is not a pass.

## Full-suite gate

Run the **entire applicable suite** before presenting work at a mandatory human gate (aggregate implementation acceptance, final review and merge), before declaring a task done, and when verifying the unchanged autonomous baseline. Ordinary phase checkpoints use [incremental verification](#incremental-verification). Run an additional full suite when the change's risk warrants it.

Read [`.agents/local.toml`](../../local.toml). Use `testParallelism` as a positive integer on every Maven suite in this gate. If the file is missing or the value is invalid, ask the human for a worker count and wait. Maven's default of `1` and GitLab CI's `16` are not local policy. After the human supplies a value, write it to `.agents/local.toml` using [the example](../../local.toml.example) so later gates reuse it.

From `src/backend/sharewise`:

```bash
./mvnw -B -ntp -Punit-tests -DtestParallelism=<n> clean verify
./mvnw -B -ntp -Pintegration-tests -DtestParallelism=<n> clean verify
./mvnw -B -ntp -Pe2e-tests -DtestParallelism=<n> clean verify
```

From `src/frontend` run `npm run lint`, `npm run typecheck`, `npm run test:typecheck` and `npm run test`. Add `npm run build`, `npm run build:static` and `npm run test:static-export` when UI, routing or export behavior changed.

Skip a suite only when its environment is absent, and record that gap. Leave dependency versions, generated sources and product behavior unchanged merely to satisfy an incomplete environment. Report the exact commands, worker count and outcomes. Keep agent-verified status distinct from human acceptance.
