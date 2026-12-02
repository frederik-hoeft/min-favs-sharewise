# P5.4 Phase B mock-backed acceptance

This is a task-local review guide, not evidence that the actual backend is conformant. See the [specification](specification.md), [plan](plan.md) and [P5 provider contract](../../integration/phase-5-foundation.md#rest-and-frontend-handoffs).

## Isolated preview

Apply the separately delivered **preview-only** patch to a disposable worktree based on the exact Phase B feature commit under review (the checkpoint manifest identifies the tree). Never apply it to the feature branch, deploy it, or merge it. It replaces the identity runtime and uses an in-memory provider; its requests never fall back to the real network. No production credentials are needed. The feature patch itself contains only normal automated test fixtures.

From the reviewed feature checkout (with a clean index):

```bash
git worktree add --detach ../sharewise-p54-preview HEAD
cd ../sharewise-p54-preview
git apply --check /absolute/path/sharewise-p5.4-B-preview-only.patch
git apply /absolute/path/sharewise-p5.4-B-preview-only.patch
cd src/frontend
npm ci
npm run test -- --run tests/finance/finance-preview.test.ts
npm run dev -- --hostname 127.0.0.1
```

Use a separate browser profile and local origin, not your actual authenticated application. Open the Groups list at `http://127.0.0.1:3000/app/groups`. A page reload recreates the fixture; it is not persistent storage. Stop the dev server and remove the disposable worktree after review (`git worktree remove --force ../sharewise-p54-preview` from the feature checkout, after ensuring no wanted edits remain in it).

## Seeded groups

| Group | Review purpose |
| --- | --- |
| Lisbon weekender | Open, long descriptions and identities, duplicate names/short IDs, former actor David, corrected and removed Expenses/Settlements, three effective transfers including a nonparty transfer |
| Empty group | Revision zero, first lifecycle transition and zero balances |
| Closed trip | Expenses frozen; Charlie's remaining net position is −€30; Alice may record receipt of €30 from Charlie and archive |
| Archived trip | Terminal read-only state, readable history and zero positions |
| Member view | Active Alice without Group admin authority |
| Actor replication pending | Organizational membership exists but Alice is not replicated as a financial actor |

## Manual checklist

- [ ] At desktop, intermediate and narrow/mobile widths in light/dark/system themes, exercise group information aside/Drawer, description expansion, table/list wrapping, tabs, overflow menus, keyboard focus, dialog escape and duplicate/long identities. Verify former-member and accessible admin presentation, compact eight-character IDs in ordinary two-row identities, full UUID tooltips and matching visible/accessibly distinct identifiers in consequential selection/action/confirmation and allocation review, and Edit details beside the information toggle. At narrow widths the status control moves above the horizontally scrollable tab row without wrapping the labels. Check shared bordered neutral secondary buttons and their hover/disabled distinction, informational borders, tertiary/icon hover, the members icon for Group Information, and one historical banner without duplicate notices.
- [ ] Check the Lisbon Settlement ledger and search by sender, recipient and last modifier. Open Bob → Alice (€70): original reporter Bob, effective modifier Alice, immutable parties, earlier €75 version in entity history. Nonparty Bob → Charlie (€25) has no correction/removal menu, despite Alice being an admin. David → Alice remains effective and David is marked former.
- [ ] Record a sent or received transfer using the autocomplete, including David, a zero-position actor or an overpayment. Check grouped US amounts (including 21,474,836.47) and rejection of missing partner and malformed/zero/negative/out-of-range amounts, distinct parties, explicit submit, dirty-draft guard and success detail. Correct amount only, remove after confirmation, and verify authoritative balances and the retained tombstone history.
- [ ] Exercise the existing Expense create/correct/remove and split flows in an open group; inspect the compact fixed-share fields, revision-aligned timestamp, overflow edit/remove actions and embedded history. Confirm no change to organizational permissions.
- [ ] Inspect each History subject and operation: readable narrative, independently aligned amount, compact author/timestamp footer, and long-name wrapping. Hover, keyboard-focus and touch-tap inline names to inspect the full identity (including UUID); Escape and outside press dismiss it, and two colliding display names reveal their own distinct identities. No new profile request or navigation should occur. Repeat these checks in ledger rows, Settlement provenance and participant pills: the names open the same full-identity preview, IDs remain visually hidden in passive compact identities and noncolliding selected pills; colliding pills and uncertain-create review show extended IDs visibly. Touching a name does not navigate or remove a pill, and the rest of the record row still opens its detail.
- [ ] From History use the menu next to each revision to open an effective entity detail or removed-entity history. Verify that even an older creation card links to retained history after removal, but links to details at an earlier bound before removal. From History select an intermediate revision, the explicit current head and the muted Initial financial state divider label. Switch tabs, use breadcrumbs, reload/direct-link and browser Back/Forward. Verify exact earlier amounts/balances, read-only even at explicit head, date/state banner, secondary navigation buttons and Show in history focus (including the initial-state label). A removed entity remains accessible in its standalone history but not effective detail at/after removal; a bound before creation is not-found. Malformed/future bounds do not fall back to current. Historical create/edit URLs never admit a form. Back to current clears the bound; group switch clears selection.
- [ ] Enter Open, Closed and Archived groups from the directory and check that Expenses, Balances and History respectively open by default; explicitly selecting another section must remain possible. Close Lisbon (expense writes disabled, Settlement writes allowed), reopen (existing Settlements retained), and reject archival while unsettled. On Closed trip record €30 received from Charlie, verify exact zero balances, archive and inspect the historical open/closed state. Archive Empty group at revision zero. Archived trip permits reads but no financial writes. Member view has no lifecycle admin actions; Actor replication pending has no financial write controls.
- [ ] Exercise conflict, unknown-outcome and authority-unavailable scenarios below; inspect the network/console as needed. Ensure no automatic mutation replay, stale success notices or guessed local accounting.

## Controlled failure scenarios

After the first Finance request in the preview, the browser console exposes `window.sharewiseFinancePreview`. The commands below affect only the temporary in-memory provider. Use the actual `id` and `settlementKey` query parameters from the current URL; these are logical UUIDs. Start on Lisbon for the first two scenarios.

```js
const preview = window.sharewiseFinancePreview;
const params = new URLSearchParams(location.search);
const groupId = params.get('id');
```

- **Stale correction:** open Bob → Alice correction, edit the amount, then run `await preview.correctSettlement(groupId, params.get('settlementKey'), 7100)` before submitting the draft. The competing correction really commits; verify conflict, reload/review and explicit rebase or discard.
- **Stale lifecycle:** open the Close confirmation, wait for the fresh state to load, then run `await preview.advanceHead(groupId)` before confirming. This commits a €0.01 transfer, so the prior group head is stale. Review the refreshed confirmation before resubmitting.
- **Unknown outcome:** prepare a Settlement report, run `await preview.loseNextMutationResponse()` and submit. The next valid mutation commits but its response is lost. Inspect the refreshed ledger before explicitly deciding whether to continue; no automatic second report.
- **Authority failure:** in a current admin view run `await preview.setAuthorityUnavailable(true)`, then attempt a lifecycle transition. Distinguish the authority failure from denial; run `await preview.setAuthorityUnavailable(false)` and refresh/review before retrying.

The preview simulates one identity (Alice), not multi-account authentication or real PostgreSQL transactions. It is not a provider conformance oracle. Report the exact feature commit and preview patch digest, browser/version, viewport/theme, manual findings and disposition. Live admission, real projection consistency, concurrency and transaction checks, deployed smoke/E2E and actual multi-account acceptance belong to P5.4d/B6. If merging before live providers are ready, record an explicit human-approved smoke exception and keep P5.4d open.

## Acceptance record

On 2026-12-02 the task owner accepted Phase B, including narrative history and the compact identity experiment, after iterative mock-backed UI review. See the [B5.7 checkpoint in the plan](plan.md#b57--final-provenance-polish-and-post-acceptance-reconciliation-2026-12-02) for source identity, evidence limits and remaining merge gates. Recheck the final neutral-ink identity references and text-only detail provenance against the same isolated preview. This is not live provider acceptance or an authorization to merge.

### Review-fix recheck (B5.8–B5.10)

- [ ] Verify lifecycle preparation/confirmation and entity removal exclude each other until cancellation, completion or reconciliation. Verify colliding consequential identities remain distinguishable on narrow screens while ordinary ledger/history identities remain compact.
- [ ] On bounded journal denial with Group admission retained, verify protected content disappears and Back to current remains available; no unbounded read before explicit navigation. Exercise lost Settlement correction/removal, explicit rebase/discard, terminal recovery denial and abandoned recovery.
- [ ] On an actual session-context change at a bounded financial deep link, verify Reload page restores the same full URL and establishes the current session without retaining old protected state. The single-identity preview cannot establish this behavior; use the authenticated application.

The task owner reported successful final CI and deployment smoke tests on 2026-12-02 before the independent review fixes. The reviewed PR #49 head was `a9398587b09cdc7c5140de4061b918ea7b45c5a7`; the exact CI/smoke checkout and command transcript were not separately supplied. These results do not establish verification of the follow-up patches or live P5 provider conformance.
