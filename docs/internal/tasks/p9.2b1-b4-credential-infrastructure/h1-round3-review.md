# P9.2b1/b4 - H1 round-3 review threads (`0fc2eb27`)

**Status:** archive of the remaining H1-H follow-up threads after `0fc2eb27`. Product follow-up is H1-H1 through H1-H4. T01 and T10 wait for Phase E. Round-1 archive: [h1-acceptance-review.md](h1-acceptance-review.md). Round-2 archive: [h1-rereview.md](h1-rereview.md). **Specification:** [Agreed architecture](specification.md). **Plan:** [Implementation plan](plan.md#h1-h-follow-up-batches-pr-67).

This file keeps the original GitHub wording of the unresolved [PR #67](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67) threads after the maintainer re-review of `0fc2eb27`, including later replies. It is not architecture documentation. Steady-state contracts stay in the specification and in `docs/`. Implementation follow-up is grouped in [H1-H follow-up batches](plan.md#h1-h-follow-up-batches-pr-67). Continuations of T01–T48 keep those IDs; new threads are T49–T50.

Fetched from GitHub GraphQL `reviewThreads` and REST `/pulls/67/comments` on 2026-12-23 against HEAD `0fc2eb272bc6e2036597f158469711b77c125c85`. Counts: 56 threads, 7 unresolved, 49 resolved; 100 review comments in total. Every REST comment belongs to a GraphQL thread. GitHub UI “unresolved comments” means unresolved threads. T12 and T42 are the same remaining FQCN pass, so there are six distinct remaining items. Diff hunks are omitted; comment bodies are copied verbatim.

## H1-H follow-up grouping

Each unresolved thread maps to one H1-H batch or Phase E. Replies travel with their thread. H1-H0 is this archive. Product follow-up is H1-H1 through H1-H4. T01 and T10 wait for Phase E after H1 acceptance.

| ID | Path | Summary | Batch |
| --- | --- | --- | --- |
| [T01](#t01) | `init-jwt-keys.sh` | Qualify host README rollback; no more Compose cutover code | Phase E |
| [T06](#t06) | `smoke.py` | Record composed C9/delegation handoff on P9.2b2/b3 | H1-H4 |
| [T10](#t10) | `discussion-backlog.md` | Proxy/header buffers in the SSOT table | Phase E |
| [T12](#t12) | `ApiRouteAuthorizationManager.java` | Final global FQCN search and manual cleanup | H1-H2 |
| [T42](#t42) | `GroupAuthorizationHttpTests.java` | Same FQCN pass; named leftover examples | H1-H2 |
| [T49](#t49) | `DefaultDestinationHttpClient.java` | P2 strict shared JSON deserialization | H1-H1 |
| [T50](#t50) | `ReloadingServiceJwtCompositionTests.java` | P3 coherent clock in the renewal fixture | H1-H3 |

T06 is not another DestinationHttpClient composition in this task. The latest maintainer decision is to record the remaining composed operation-source → outbound client → recipient admission case on P9.2b2/b3 and leave b1/b4 unblocked.

## Review summaries

These are the PR review bodies that introduced the round-3 inline threads. They are not inline comments.

### Review 6486287965

- author: `frederik-hoeft`
- state: `COMMENTED`
- submitted: 2026-12-23T20:16:23Z
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#pullrequestreview-6486287965

```markdown
Follow-up review of `0fc2eb27`, reconciled with the maintainer discussion. The previous findings are substantially addressed. One new P2 remains (strict shared JSON deserialization); the service-renewal fixture clock is a non-blocking P3. The remaining composed delegation acceptance case is explicitly deferred to the real b2/b3 adapters, not a b1 implementation blocker. No expansion into the deferred resilience/transport tasks.
```

## T01

- batch: Phase E
- path: `deploy/iam-key-init/init-jwt-keys.sh`
- line: 187 (originalLine: 184)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HqhLg`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227488

### T01.1 — frederik-hoeft — 2026-12-22T16:16:18Z

- databaseId: `5020227488`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqXoA`
- commit: `0fc2eb272bc6e2036597f158469711b77c125c85`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
**P1 · PKIX migration makes the previous release unstartable during rollback (D5/C12).**

This deletes the old public key that the previous release still requires at `/run/iam/public/active.pem` (likewise Groups). If the new release fails its startup/smoke check after migration, `deploy/scripts/deploy.sh` (switch_to, lines 262–284) cannot automatically restart the previous release with the migrated volumes. The auxiliary key-init image tags are also overwritten before release switch and aren't restored on rollback. Separately, the host config installer rejects the changed environment before reaching the newly added migration guidance.

Treat the PKIX cutover as an explicit operational migration boundary: support restoring the prior release’s complete signing material and auxiliary images, or fence off incompatible automatic rollback and provide a tested recovery procedure. No legacy fallback in the new Java verifier is needed.
```

### T01.2 — frederik-hoeft — 2026-12-22T21:58:21Z

- databaseId: `5024490585`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3ukWQ`
- commit: `0fc2eb272bc6e2036597f158469711b77c125c85`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
**Maintainer decision: downgrade to P3 (documentation/temporary-code cleanup), no cross-format Compose rollback requirement.** The currently deployed Compose instance will stay on its existing release until it is replaced by K3s. Its data is test/playground data; at most an optional PostgreSQL dump/restore may be used for migration. Existing signing keys, certificates, and JWT continuity are explicitly out of scope; users may reauthenticate. No intermediate in-place raw-key-to-PKIX Compose cutover or rollback across that boundary is needed. Reconcile D5/C12, the host runbook and acceptance scope with this approved exception. Keep fresh PKIX Compose provisioning/ordinary same-format behavior working while Compose remains in the repository; remove the unreliable cross-format rollback guard and obsolete migration-specific machinery if no longer needed, rather than introduce new compatibility infrastructure. The separate k3d renewal and CA replacement requirements remain unchanged.
```

### T01.3 — frederik-hoeft — 2026-12-23T15:09:46Z

- databaseId: `5034436557`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNnzQ`
- commit: `0fc2eb272bc6e2036597f158469711b77c125c85`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
Re-review of `bab039c0`: the spec/backlog/discussion record now correctly excludes cross-format Compose cutover/rollback, and the unreliable compatibility guard was removed. No further migration/rollback implementation is requested. Remaining documentation-only item for Phase E: qualify the ordinary rollback instructions in `deploy/host/README.md` (currently still unqualified) with the agreed exception; the existing Compose deployment is to be replaced by K3s, optional playground DB dump/restore only, credentials need not survive. Do not build additional transitional infrastructure.
```

## T06

- batch: H1-H4
- path: `deploy/k3d/smoke.py`
- line: None (originalLine: 364)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7HqhMd`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227590

### T06.1 — frederik-hoeft — 2026-12-22T16:16:19Z

- databaseId: `5020227590`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqYBg`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `True`

```markdown
**P2 · Deployment smoke tests don't establish effective application renewal, replacement or wire budgets (C10/C11/C12; also C9 integration).**

This checks a changed Kubernetes Secret and certificate serial with unchanged pod UID. It would pass if the running Java signer never reloaded its signing material. The C12 smoke verifies an old IAM JWT receives 401 and backend health returns, but doesn't establish rejection of old Group/Service credentials, actual authenticated operation recovery with new material, or Transport CA withdrawal through HTTPS. C10 shows large arbitrary headers pass and five attestations fail, not that four valid attestations and worst supported bearer/delegation combinations pass. The outbound C9 tests also use a stub source and literal `iam.direct.token`, not the real scoped provider and verifying recipient.

Capture JWTs before renewal, wait for the real application to issue new JWTs and compare their x5c certificates with the renewed material. Verify still-valid old/new credentials under the same CA, then withdrawal and successful user/Group/Service operations with replacement trust. Exercise representative actual delegated HTTPS and valid maximum-count credential combinations. Full transport rollout remains b5, but effective representative renewal/replacement and integrated admission are task acceptance criteria.
```

### T06.2 — frederik-hoeft — 2026-12-22T21:48:11Z

- databaseId: `5024379507`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3nycw`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `True`

```markdown
Re-review: the new serial comparison on a real issued IAM JWT is a meaningful improvement. Remaining agreed acceptance gaps: C9 exercise genuine operation-admitted direct IAM delegation and bounded failures; C10 four distinct valid supplementary credentials within the supported aggregate budget together with relevant primary/service/delegated proofs; C11 prove application issuance changes for Groups and representative Service signers, not merely Secret updates; C12 verify rejection of old Group/Service credentials and Transport CA withdrawal/recovery through an actual hostname-verified HTTPS fixture. Check that the old IAM JWT has not expired when asserting post-cutover rejection (otherwise 401 is a false positive). The later E2E run gives positive recovery evidence; explicitly prove an existing account/session from before replacement can recover as well. A bounded poll of actual new issuance is preferable to a fixed sleep. Keep the scope representative; full b5 transport rollout remains deferred.
```

### T06.3 — frederik-hoeft — 2026-12-23T15:09:42Z

- databaseId: `5034435664`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNkUA`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `True`

```markdown
Re-review of `bab039c0` (agreed): real IAM/Groups JWT x5c comparisons, same-session recovery, Group withdrawal, real hostname-verified Transport fixture and reissuance polling are meaningful progress. Remaining P2 acceptance gaps: C9 `DestinationHttpClientTests` still uses literal `iam.direct.token` and a stub credential source; its TLS fixture reads headers/parses audience but does not authenticate the request. Exercise real admitted IAM material from an operation, the real outbound client/service signer, and recipient admission (positive exact original token and delegation provenance; expired user/rejected service proof negative; no unintended forwarding). C11/C12 still need representative effective Service JWT signing renewal and old-trust withdrawal; merely reissuing currently unmounted service Secrets proves only provisioning. A cohesive test-only standalone composition is sufficient; do not add production endpoints or demand full b5 transport rollout. Use relevant real delegated/supplementary combinations for the remaining C10 boundary evidence. Separate new thread covers the renewal pod/container restart and credential-expiry false positives.
```

### T06.4 — frederik-hoeft — 2026-12-23T20:17:11Z

- databaseId: `5038111548`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLEt7PA`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `True`

```markdown
Re-review of `0fc2eb27` / maintainer decision: C10's four distinct real scopes and delegated combination, and representative effective Service JWT renewal/withdrawal for C11/C12, are now sufficiently covered. C9 is substantially improved (real signed IAM credential, real outbound signer/HTTPS, cryptographic recipient, separate actual operation source/admission tests). The full composed operation-scoped source → actual outbound client → actual recipient ingress/admission remains absent, but we agree **not to block b1/b4 on another artificial composition**. Explicitly carry this acceptance requirement into P9.2b2/b3 (Groups→IAM and Finance→Groups): exercise real remote adapters, exact original operation-admitted IAM forwarding, recipient capability and mediator provenance, and prevention of unintended multi-hop delegation, including negative paths. Ensure tests actually select remote adapters; an ordinary local/module-port smoke path is insufficient. Leave this thread open only for recording that handoff in the backlog/acceptance plan, not for implementing the composed integration now. No full b5 transport rollout requested.
```

## T10

- batch: Phase E
- path: `docs/internal/tasks/p9.2b1-b4-credential-infrastructure/discussion-backlog.md`
- line: None (originalLine: 37)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7HxBHm`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023104769

### T10.1 — frederik-hoeft — 2026-12-22T19:56:10Z

- databaseId: `5023104769`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2Z_AQ`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
exactly, we should check if there is an easier way to manage this rather than having keep various files in sync
```

### T10.2 — frederik-hoeft — 2026-12-22T21:49:23Z

- databaseId: `5024392481`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3olIQ`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
Agreed solution after discussion: one canonical, centralized location **per layer** (backend protocol constants, frontend protocol constants, infrastructure configuration as appropriate), not a new generated cross-language manifest or provisioning mechanism. Maintain a single authoritative documentation section recording purpose, values, units, relationships, and pointers to those locations; link back to that section in a useful source/config comment at each location. Keep distinct per-token, count, aggregate and proxy/server limits (including separator overhead), and cover compatibility using boundary/real-ingress tests. Do not silently duplicate magic numbers within a layer.
```

### T10.3 — frederik-hoeft — 2026-12-23T15:09:56Z

- databaseId: `5034438631`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNv5w`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
Re-review: backend shared header configuration and protocol constants, frontend constants, and the central `docs/stack/security.md#http-header-budgets` section are substantially addressed. As the plan itself notes, proxy/header buffer configuration is still missing from that central table (and stale documentation references remain for Phase E). Keep this narrowly open for Phase E: include actual ingress/proxy configuration locations, relevant limits/units and backlinks, documenting relationships rather than creating a generated cross-layer manifest.
```

## T12

- batch: H1-H2
- path: `src/backend/sharewise/hosts/modulith/src/main/java/de/hsh/favs/sharewise/ApiRouteAuthorizationManager.java`
- line: None (originalLine: 49)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7HxLQ7`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023178947

### T12.1 — frederik-hoeft — 2026-12-22T20:02:51Z

- databaseId: `5023178947`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2egww`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
drive-by cleanup: import packages instead of using FQCNs (check globally for similar occurrences).
```

### T12.2 — frederik-hoeft — 2026-12-23T15:10:34Z

- databaseId: `5034446582`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBOO9g`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
The originally flagged occurrences and most of the global cleanup are addressed. The remaining obvious occurrences in the touched production security code are `java.util.NoSuchElementException` in `DefaultIdentityContext` and `java.text.ParseException` (twice) in `PkixJwtSignatureService`. Small drive-by import cleanup only; no broad mechanical rewrite. Resolving the duplicate FQCN threads separately.
```

### T12.3 — frederik-hoeft — 2026-12-23T20:17:34Z

- databaseId: `5038115975`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLEuMhw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
Re-review: the two previously identified production occurrences (`NoSuchElementException`, `ParseException`) and the original locations are fixed, and the explicit import rule in `AGENTS.md`/engineering-quality is good. Keep the existing global cleanup request rather than open another thread: perform one final repository-wide search for unnecessary FQCNs in Java executable code (including tests and test support), review matches manually, and fix relevant occurrences, especially in changed code. No blanket replacement; retain legitimate conflicts (e.g. Nimbus vs JDK Base64), type-name strings/reflection and package references.
```

## T42

- batch: H1-H2
- path: `src/backend/sharewise/hosts/modulith/src/test/java/de/hsh/favs/sharewise/groups/internal/authorization/GroupAuthorizationHttpTests.java`
- line: None (originalLine: 220)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7ILF7s`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034575898

### T42.1 — frederik-hoeft — 2026-12-23T15:20:13Z

- databaseId: `5034575898`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBWIGg`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `True`

```markdown
reduce FQCN bloat (use imports), maybe search globally for `(?<!import )de\.hsh.*` (conceptually), to identify possibly offending code locations, then fix manually (no risky regex replace/sed -i).

Add "no unnecessary FQCNs" as a new code quality rule to docs/skills alongside the existing "no `var`" rule.
```

### T42.2 — frederik-hoeft — 2026-12-23T20:17:22Z

- databaseId: `5038113537`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLEuDAQ`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `True`

```markdown
The originally identified FQCNs are cleaned up, but a final search is still useful. Examples at `0fc2eb27`: `IamClientCompositionTests` (`java.util.Set.of`, `java.util.Map.of`), `JwtCredentialCodecTests` (`java.util.ArrayList`, `java.util.Arrays`, `java.time.ZoneId`), and `PkixTestCertificates`/`CredentialCertificates` (`java.security.SecureRandom`). `java.util.Base64` is a legitimate type-name collision with Nimbus. Please perform the global search/manual review requested here and in the production thread; no mechanical bulk rewrite.
```

## T49

- batch: H1-H1
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/internal/DefaultDestinationHttpClient.java`
- line: 55 (originalLine: 55)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ITDMv`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5038103528

### T49.1 — frederik-hoeft — 2026-12-23T20:16:23Z

- databaseId: `5038103528`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLEtb6A`
- commit: `0fc2eb272bc6e2036597f158469711b77c125c85`
- originalCommit: `0fc2eb272bc6e2036597f158469711b77c125c85`
- outdated: `False`

```markdown
**P2 · Success response deserialization accepts malformed authority DTOs (D4/C9).**

The new bounded success/error reader is good, but this standalone Jackson mapper enables only duplicate detection. I independently exercised the exact mapper/dependency version: for `record AuthorityResponse(boolean permitted, String user, int revision) {}`, `{"permitted":"true","user":42,"revision":1.5}` deserializes as `permitted=true, user="42", revision=1`; unknown properties also pass. Malformed authority responses can thus become valid-looking typed results before an adapter sees them. This is inconsistent with our strict REST ingress policy (`hosts/modulith/.../application.properties`).

**Agreed solution:** centralize the strict backend JSON deserialization policy in reusable infrastructure, shared by normal REST ingress and outbound response DTO processing. Prefer consuming the same application-configured mapper where practical; standalone construction should reuse its common configuration rather than duplicate flags or depend on the modulith host. Enforce actual scalar type strictness (including numeric-to-string coercion), no lossy numeric conversion, unknown DTO properties, duplicate properties or null primitive values. Keep transport body limits/status classification and adapter-specific semantic/identity/scope correlation separate. Preserve the observed HTTP status for malformed responses and retain bounded, structurally checked problem-code extraction. Test actual HTTP success responses with incorrect scalar types, unknown/duplicate properties and null primitives, and a valid control. This is b1's malformed-response contract, not the b2/b3 resilience work.
```

## T50

- batch: H1-H3
- path: `src/backend/sharewise/shared/src/test/java/de/hsh/favs/sharewise/shared/infra/http/ReloadingServiceJwtCompositionTests.java`
- line: 140 (originalLine: 140)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ITDM0`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5038103540

### T50.1 — frederik-hoeft — 2026-12-23T20:16:23Z

- databaseId: `5038103540`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLEtb9A`
- commit: `0fc2eb272bc6e2036597f158469711b77c125c85`
- originalCommit: `0fc2eb272bc6e2036597f158469711b77c125c85`
- outdated: `False`

```markdown
**P3 (non-blocking) · Use a coherent clock in the renewal fixture.**

Only `ReloadingJwtSigner` gets the mutable clock; the issuer and recipient verifier remain at fixed `NOW`. This proves effective leaf reload, but does not model elapsed time across actual issuance and verification. If straightforward, use a shared mutable clock throughout this fixture, prime the original signer, issue the original token shortly before the reload interval expires, then advance sufficiently to trigger renewal while the old token is still genuinely unexpired. Assert both are accepted under the same CA. This is a test-fidelity nit, not a reason to restructure the composition or block H1.
```

