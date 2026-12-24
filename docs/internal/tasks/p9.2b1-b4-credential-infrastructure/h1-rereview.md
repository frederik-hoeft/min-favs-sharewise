# P9.2b1/b4 - H1 re-review threads (`bab039c0`)

**Status:** archive of the remaining H1-G follow-up threads after `bab039c0`. Product batches G1–G6 are closed on the branch. Remaining unresolved threads after `0fc2eb27` live in [h1-round3-review.md](h1-round3-review.md). Round-1 archive: [h1-acceptance-review.md](h1-acceptance-review.md). **Specification:** [Agreed architecture](specification.md). **Plan:** [Implementation plan](plan.md#h1-g-follow-up-batches-pr-67).

This file keeps the original GitHub wording of the 18 unresolved [PR #67](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67) threads after the maintainer re-review of `bab039c0`, including later replies. It is not architecture documentation. Steady-state contracts stay in the specification and in `docs/`. Implementation follow-up is grouped in [H1-G follow-up batches](plan.md#h1-g-follow-up-batches-pr-67). Continuations of T01–T38 keep those IDs; new threads are T39–T48.

Fetched from GitHub GraphQL `reviewThreads` and REST `/pulls/67/comments` on 2026-12-23 against HEAD `bab039c0a502b30f2770d8c59339f903b26f2f06`. Counts: 54 threads, 18 unresolved, 36 resolved; 86 review comments in total. Every REST comment belongs to a GraphQL thread. GitHub diff hunks are omitted; comment bodies are copied verbatim.

## H1-G follow-up grouping

Each unresolved thread maps to one H1-G batch, Phase E, or GitHub close. Replies travel with their thread. H1-G0 is this archive. Product follow-up is H1-G1 through H1-G6. T01 and T10 wait for Phase E after H1 acceptance.

| ID | Path | Summary | Batch |
| --- | --- | --- | --- |
| [T01](#t01) | `init-jwt-keys.sh` | Qualify host README rollback; no more Compose cutover code | Phase E |
| [T04](#t04) | `CredentialCorrelation.java` | Unattributed same-`jti` compact collision; HTTP 401 no index | H1-G1 |
| [T06](#t06) | `smoke.py` | Remaining C9/C10/C11/C12 Service JWT and real admitted IAM | H1-G4-B |
| [T10](#t10) | `discussion-backlog.md` | Proxy/header buffers in the SSOT table | Phase E |
| [T12](#t12) | `ApiRouteAuthorizationManager.java` | Leftover FQCNs `NoSuchElementException` / `ParseException` | H1-G6-A |
| [T22](#t22) | `DefaultDestinationHttpClient.java` | Bound success reads; abort oversized error streams | H1-G2 |
| [T26](#t26) | `JwtSignerName.java` | Move IAM/Groups category and purpose constants | H1-G3 |
| [T38](#t38) | `pki.py` | Leaf vs replacement CA; F5 `wait_reissued_leaves` covers this | H1-G0 close |
| [T39](#t39) | `smoke.py` | Pod UID and container restart count; expiry around negatives | H1-G4-A |
| [T40](#t40) | `http_smoke/cli.py` | Private temp dir for exported smoke credentials | H1-G5 |
| [T41](#t41) | `smoke.py` | Split PKI lifecycle out of the k3d smoke orchestrator | H1-G5 |
| [T42](#t42) | `GroupAuthorizationHttpTests.java` | FQCN → imports; AGENTS.md no-FQCN rule | H1-G6-A |
| [T43](#t43) | `DefaultDestinationHttpClient.java` | Comment the 8192-byte problem-body limit | H1-G6-B |
| [T44](#t44) | `DefaultDestinationHttpClient.java` | More inline comments on high-risk classes | H1-G6-B |
| [T45](#t45) | `DefaultDestinationHttpClient.java` | Rename `PROBLEMS` JsonMapper | H1-G6-A |
| [T46](#t46) | `JwtCredentialClaims.java` | More comments | H1-G6-B |
| [T47](#t47) | `PkixJwtSignatureService.java` | Header allowlist vs denylist | H1-G3 |
| [T48](#t48) | `AuthorizationContextTests.java` | FQCN → imports | H1-G6-A |

T38 is implemented: `replace_namespace_cas` captures previous serials, reinstalls CAs, and `wait_reissued_leaves` proves each Secret against the replacement CA, matching key, and URI/DNS SAN before consumers restart. No further product work; resolve the GitHub thread.

## Review summaries

These are the PR review bodies that introduced the round-2 inline threads. They are not inline comments.

### Review 6481756379

- author: `frederik-hoeft`
- state: `COMMENTED`
- submitted: 2026-12-23T15:09:02Z
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#pullrequestreview-6481756379

```markdown
Follow-up review of `bab039c0`: agreed new findings. Existing threads will be updated/closed separately to avoid duplicating the remaining C9/C11/C12, credential-collision and bounded-response issues. No P1 finding; full b2/b3 resilience is explicitly deferred by agreement.
```

### Review 6481967666

- author: `frederik-hoeft`
- state: `COMMENTED`
- submitted: 2026-12-23T15:42:12Z
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#pullrequestreview-6481967666

```markdown
follow-up manual review: a few residual quality and maintainability fixes required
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
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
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
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
**Maintainer decision: downgrade to P3 (documentation/temporary-code cleanup), no cross-format Compose rollback requirement.** The currently deployed Compose instance will stay on its existing release until it is replaced by K3s. Its data is test/playground data; at most an optional PostgreSQL dump/restore may be used for migration. Existing signing keys, certificates, and JWT continuity are explicitly out of scope; users may reauthenticate. No intermediate in-place raw-key-to-PKIX Compose cutover or rollback across that boundary is needed. Reconcile D5/C12, the host runbook and acceptance scope with this approved exception. Keep fresh PKIX Compose provisioning/ordinary same-format behavior working while Compose remains in the repository; remove the unreliable cross-format rollback guard and obsolete migration-specific machinery if no longer needed, rather than introduce new compatibility infrastructure. The separate k3d renewal and CA replacement requirements remain unchanged.
```

### T01.3 — frederik-hoeft — 2026-12-23T15:09:46Z

- databaseId: `5034436557`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNnzQ`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
Re-review of `bab039c0`: the spec/backlog/discussion record now correctly excludes cross-format Compose cutover/rollback, and the unreliable compatibility guard was removed. No further migration/rollback implementation is requested. Remaining documentation-only item for Phase E: qualify the ordinary rollback instructions in `deploy/host/README.md` (currently still unqualified) with the agreed exception; the existing Compose deployment is to be replaced by K3s, optional playground DB dump/restore only, credentials need not survive. Do not build additional transitional infrastructure.
```

## T04

- batch: H1-G1
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/claims/internal/CredentialCorrelation.java`
- line: None (originalLine: 112)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7HqhMF`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227549

### T04.1 — frederik-hoeft — 2026-12-22T16:16:18Z

- databaseId: `5020227549`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqX3Q`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
**P2 · Ambiguous retained material doesn't fail admission atomically (D3/C6).**

This records a collision between distinct compact credentials sharing a compound reference but still publishes the admission snapshot and permits entry-service execution. The reference lookup throws only if actually used; when origins differ, origin lookup can still return individual compact values. The test in `AuthorizationContextTests.materialLookupIsIssuerQualifiedAndFailsClosedOnAmbiguity` explicitly allows the operation to run with ambiguous material.

Establish a single authoritative material dictionary during correlation and reject ambiguous references before snapshot publication. Origin lookup should additionally validate origin equality against that uniquely admitted credential. Preserve harmless identical duplicates only where established correlation permits them. Test both conflicting origins and unauthorized entry effects.
```

### T04.2 — frederik-hoeft — 2026-12-22T21:47:57Z

- databaseId: `5024377040`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3no0A`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
Re-review: atomic collision rejection is correct, but the new generic `JwtCredentialException` at CredentialCorrelation:82 is thrown during operation admission, outside the ingress exception path. `CredentialAdmission` only translates `SupplementaryCredentialRejected` into a certified pre-entry rejection, and the generic HTTP exception handler otherwise returns 500. Agreed fix: when supplementary evidence produces a conflicting reference, reject through the existing supplementary pre-entry recovery API (indexed only if attribution is unambiguous; otherwise whole-header invalidation). Preserve fail-closed admission and existing browser recovery; add real HTTP + no-entry-effect regression tests. Combine this with the agreed single-dictionary material refactoring in the maintainer's nearby SoC thread.
```

### T04.3 — frederik-hoeft — 2026-12-23T15:09:50Z

- databaseId: `5034437274`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNqmg`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
Re-review of `bab039c0` (agreed): atomic single-map admission and `SupplementaryCredentialRejected` are improvements. One contract defect remains at `CredentialCorrelation.java:79–89`: two individually valid Group JWTs with the same issuer/profile/jti and distinct compact values are collectively ambiguous; attributing the rejection to the second inserted candidate is arbitrary and changes upon reversing header order. D3 explicitly requires an index only for unambiguous attribution. Throw the unattributed supplementary rejection for this collision (whole-header invalidation). The current unit test only checks the exception type somewhere in the cause chain. Add real HTTP coverage with two genuine valid conflicting Group JWTs, both input orders, 401 `invalid_attestation` with no index, and no entry-service effect.
```

## T06

- batch: H1-G4-B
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
- outdated: `False`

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
- outdated: `False`

```markdown
Re-review: the new serial comparison on a real issued IAM JWT is a meaningful improvement. Remaining agreed acceptance gaps: C9 exercise genuine operation-admitted direct IAM delegation and bounded failures; C10 four distinct valid supplementary credentials within the supported aggregate budget together with relevant primary/service/delegated proofs; C11 prove application issuance changes for Groups and representative Service signers, not merely Secret updates; C12 verify rejection of old Group/Service credentials and Transport CA withdrawal/recovery through an actual hostname-verified HTTPS fixture. Check that the old IAM JWT has not expired when asserting post-cutover rejection (otherwise 401 is a false positive). The later E2E run gives positive recovery evidence; explicitly prove an existing account/session from before replacement can recover as well. A bounded poll of actual new issuance is preferable to a fixed sleep. Keep the scope representative; full b5 transport rollout remains deferred.
```

### T06.3 — frederik-hoeft — 2026-12-23T15:09:42Z

- databaseId: `5034435664`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNkUA`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
Re-review of `bab039c0` (agreed): real IAM/Groups JWT x5c comparisons, same-session recovery, Group withdrawal, real hostname-verified Transport fixture and reissuance polling are meaningful progress. Remaining P2 acceptance gaps: C9 `DestinationHttpClientTests` still uses literal `iam.direct.token` and a stub credential source; its TLS fixture reads headers/parses audience but does not authenticate the request. Exercise real admitted IAM material from an operation, the real outbound client/service signer, and recipient admission (positive exact original token and delegation provenance; expired user/rejected service proof negative; no unintended forwarding). C11/C12 still need representative effective Service JWT signing renewal and old-trust withdrawal; merely reissuing currently unmounted service Secrets proves only provisioning. A cohesive test-only standalone composition is sufficient; do not add production endpoints or demand full b5 transport rollout. Use relevant real delegated/supplementary combinations for the remaining C10 boundary evidence. Separate new thread covers the renewal pod/container restart and credential-expiry false positives.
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
- outdated: `False`

```markdown
exactly, we should check if there is an easier way to manage this rather than having keep various files in sync
```

### T10.2 — frederik-hoeft — 2026-12-22T21:49:23Z

- databaseId: `5024392481`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3olIQ`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed solution after discussion: one canonical, centralized location **per layer** (backend protocol constants, frontend protocol constants, infrastructure configuration as appropriate), not a new generated cross-language manifest or provisioning mechanism. Maintain a single authoritative documentation section recording purpose, values, units, relationships, and pointers to those locations; link back to that section in a useful source/config comment at each location. Keep distinct per-token, count, aggregate and proxy/server limits (including separator overhead), and cover compatibility using boundary/real-ingress tests. Do not silently duplicate magic numbers within a layer.
```

### T10.3 — frederik-hoeft — 2026-12-23T15:09:56Z

- databaseId: `5034438631`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNv5w`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Re-review: backend shared header configuration and protocol constants, frontend constants, and the central `docs/stack/security.md#http-header-budgets` section are substantially addressed. As the plan itself notes, proxy/header buffer configuration is still missing from that central table (and stale documentation references remain for Phase E). Keep this narrowly open for Phase E: include actual ingress/proxy configuration locations, relevant limits/units and backlinks, documenting relationships rather than creating a generated cross-layer manifest.
```

## T12

- batch: H1-G6-A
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
- outdated: `False`

```markdown
drive-by cleanup: import packages instead of using FQCNs (check globally for similar occurrences).
```

### T12.2 — frederik-hoeft — 2026-12-23T15:10:34Z

- databaseId: `5034446582`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBOO9g`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
The originally flagged occurrences and most of the global cleanup are addressed. The remaining obvious occurrences in the touched production security code are `java.util.NoSuchElementException` in `DefaultIdentityContext` and `java.text.ParseException` (twice) in `PkixJwtSignatureService`. Small drive-by import cleanup only; no broad mechanical rewrite. Resolving the duplicate FQCN threads separately.
```

## T22

- batch: H1-G2
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/internal/DefaultDestinationHttpClient.java`
- line: None (originalLine: 211)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7HyFZv`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023581405

### T22.1 — frederik-hoeft — 2026-12-22T20:37:38Z

- databaseId: `5023581405`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK23E3Q`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
why are we doing (presumably) JSON by hand?
```

### T22.2 — frederik-hoeft — 2026-12-22T21:49:43Z

- databaseId: `5024396047`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3ozDw`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
**P2 correctness / bounded-resource concern.** Confirmed: `problemCode()` locates the first textual `"code"` and the next quotes, rather than parsing JSON, so nested/escaped fields, wrong types, duplicates, malformed input or unrelated formats can produce incorrect failure classification. Also `response.getBody().readAllBytes()` is unbounded. Agreed fix: use the project's standard JSON implementation (`JsonMapper`/strict JSON config, `ApiProblems.CODE_PROPERTY`) or equivalent standard typed decoding, require an unambiguous correctly typed root problem code, preserve relevant wire status/metadata and treat malformed response as unavailable; bound response consumption. Add negative/limit tests and search other touched/related code for similar hand-written JSON or structural text-processing patterns; consolidate where justified.
```

### T22.3 — frederik-hoeft — 2026-12-23T15:10:06Z

- databaseId: `5034440680`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBN36A`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Re-review of `bab039c0` (agreed): standard Jackson parsing and structural checks fix the handwritten parser. The resource bound is still ineffective in two ways. At `DefaultDestinationHttpClient.java:144–159`, successful `.body(type)` deserialization is not aggregate-bounded. Error `readNBytes(8193)` at :192–195 limits bytes parsed, but I inspected the actual Spring Web 7.1.0 `JdkClientHttpResponse.close()` bytecode: it calls `StreamUtils.drain(body)` before closing. Therefore cleanup still consumes the remainder of an oversized error response. Enforce finite byte bounds on actual success/error response reads (including chunked/no Content-Length); abort oversized response streams instead of draining them, and test that the transport really stops reading. Include oversized otherwise-valid success JSON and chunked error cases. This belongs to b1 D4/C9's bounded response consumption, distinct from the full monotonic execution budget explicitly deferred to b2/b3.
```

## T26

- batch: H1-G3
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/JwtSignerName.java`
- line: 23 (originalLine: 23, startLine: 19, originalStartLine: 19)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyWjR`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023699954

### T26.1 — frederik-hoeft — 2026-12-22T20:47:48Z

- databaseId: `5023699954`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2-T8g`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Coupling: this is the shared infra library which now needs to keep track of all its consumers, essentially. consider making this configurable or generic.

if completely unavoidable, consider at least separating policy (this) from the general implementation / parsing logic (below)
```

### T26.2 — frederik-hoeft — 2026-12-22T21:49:49Z

- databaseId: `5024397264`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3o30A`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed: retain the canonical category/purpose/deployment URI SAN wire format. Move IAM/Groups-specific purpose restrictions and convenience factories out of generic `JwtSignerName`/`JwtSignerPolicy` into the owning authority client/profile definitions. The shared parser validates canonical syntax, generic policy matches category/purpose exactly, and the shared service protocol binds its certified logical principal/deployment. Composition supplies the authority-owned policy; do not make verification accept arbitrary caller-provided names or weaken trust.
```

### T26.3 — frederik-hoeft — 2026-12-23T15:10:09Z

- databaseId: `5034441317`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBN6ZQ`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Re-review: the parser and policy matching are now generic, and IAM/Groups-specific convenience factories/restrictions are gone. Small residual coupling: `JwtSignerName` still defines `CATEGORY_IAM`, `CATEGORY_GROUPS`, `PURPOSE_ACCESS`, `PURPOSE_MEMBERSHIP`, which the production authority verification configurations directly consume. These are authority-owned names. Move those constants/policies to the respective IAM/Groups owner (test fixtures may use their own representative policies as appropriate); leave only shared wire format and Service protocol identity in shared. No larger redesign.
```

## T38

- batch: H1-G0 (close on GitHub)
- path: `deploy/k3d/pki.py`
- line: None (originalLine: 142)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7Hz2kk`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5024368345

### T38.1 — frederik-hoeft — 2026-12-22T21:47:07Z

- databaseId: `5024368345`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3nG2Q`
- commit: `955e2524ffbfa80118c94d5674878c1ad978556e`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
**P2 · Root replacement must verify the newly issued leaf material, not just Certificate readiness (D5/C12).**

Confirmed this is the Kubernetes path: `deploy/scripts/test-k3d.sh` invokes `deploy/k3d/smoke.py`, which calls `replace_namespace_cas()` in the disposable k3d namespace immediately before restarting the backend (smoke.py:514–525). It is not retired Compose tooling. Deleting the leaf Secrets and waiting for existing Certificates to report Ready does not establish that the condition reflects reconciliation against the replacement CA.

Use a bounded verification/polling step before restarting consumers: each required Secret must exist, contain a matching key/certificate, validate against the newly installed appropriate root, and have the expected certified purpose/identity (DNS for Transport, URI SAN for JWT signing). A simple privileged acceptance utility is sufficient; do not introduce a custom controller. Include a regression for stale Ready / old leaf or missing Secret.
```

## T39

- batch: H1-G4-A
- path: `deploy/k3d/smoke.py`
- line: 367 (originalLine: 367)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7IKwU-`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034427611

### T39.1 — frederik-hoeft — 2026-12-23T15:09:03Z

- databaseId: `5034427611`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNE2w`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
**P2 · Renewal/withdrawal acceptance still permits false positives (C11/C12).**

Comparing only the pod UID permits a backend container restart inside the same pod to masquerade as hot reload. The Groups JWT serial assertion also runs later, outside this guard. Capture the selected backend pod UID **and** backend container identity/restart count before renewal and compare them after actual renewed IAM and Groups JWT issuance (and fail on a replaced/restarted container).

Separately, at lines 792–817 the old Group attestation's expiry is checked before the IAM rejection, session refresh and listing; it could expire before the subsequent Finance 401. Check that the old IAM/Group credentials remain unexpired immediately before and after each corresponding negative request, so expiry cannot explain rejection. Keep the existing positive post-replacement recovery checks. Add focused regression tests for these guards.
```

## T40

- batch: H1-G5
- path: `deploy/scripts/http_smoke/cli.py`
- line: 157 (originalLine: 157)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7IKwVK`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034427629

### T40.1 — frederik-hoeft — 2026-12-23T15:09:03Z

- databaseId: `5034427629`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNE7Q`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
**P3 · Retained smoke-test credentials outlive failure paths.**

The internal API smoke workspace cleanup is improved, but the externally exported token/account/attestation/cookie files are written to fixed paths in the k3d state directory. `pki_replacement_checks()` owns their cleanup, so failure during `run_api_smoke()` or either renewed JWT assertion (or the initial replacement setup before its try block) leaves them behind. The account file additionally stores a password that the replacement scenario never uses.

Use a single private temporary directory owned by the outer k3d smoke scenario, pass the handoff paths explicitly, retain only the necessary data, and clean it up in an outer finally/context manager even when the disposable cluster is kept for diagnosis. Keep existing cookie/token handling secret-safe. This is intentionally a small acceptance-tooling cleanup, not new secret-management infrastructure.
```

## T41

- batch: H1-G5
- path: `deploy/k3d/smoke.py`
- line: 205 (originalLine: 205)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7IKwVQ`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034427639

### T41.1 — frederik-hoeft — 2026-12-23T15:09:03Z

- databaseId: `5034427639`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBNE9w`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
**P3 · Modularize the growing k3d smoke orchestrator.**

The API smoke extraction is good, but this file now exceeds 1,100 lines and combines cluster orchestration, credential PKI lifecycle scenarios, JWT inspection, IAM session/HTTP handling, and persistence. The new `_probe_iam_access_token`, `_api_json`, `_refresh_iam_access_token` helpers overlap with the recently extracted `http_smoke` transport/credential utilities.

Extract the PKI lifecycle scenario into cohesive module(s), keep `smoke.py` as the orchestration entry point, and reuse the existing HTTP helpers where practical instead of maintaining parallel implementations. Preserve the existing CLI and focused daemon-free tests. Avoid a wholesale framework/refactor.
```

## T42

- batch: H1-G6-A
- path: `src/backend/sharewise/hosts/modulith/src/test/java/de/hsh/favs/sharewise/groups/internal/authorization/GroupAuthorizationHttpTests.java`
- line: 220 (originalLine: 220, startLine: 217, originalStartLine: 217)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ILF7s`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034575898

### T42.1 — frederik-hoeft — 2026-12-23T15:20:13Z

- databaseId: `5034575898`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBWIGg`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
reduce FQCN bloat (use imports), maybe search globally for `(?<!import )de\.hsh.*` (conceptually), to identify possibly offending code locations, then fix manually (no risky regex replace/sed -i).

Add "no unnecessary FQCNs" as a new code quality rule to docs/skills alongside the existing "no `var`" rule.
```

## T43

- batch: H1-G6-B
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/internal/DefaultDestinationHttpClient.java`
- line: 44 (originalLine: 44)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ILZIc`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034708292

### T43.1 — frederik-hoeft — 2026-12-23T15:30:30Z

- databaseId: `5034708292`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBeNRA`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
add comment to state reasoning behind magic numbers (why exactly this limit?)
```

## T44

- batch: H1-G6-B
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/internal/DefaultDestinationHttpClient.java`
- line: 199 (originalLine: 199)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ILdVh`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034737883

### T44.1 — frederik-hoeft — 2026-12-23T15:32:52Z

- databaseId: `5034737883`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBgA2w`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
P2 / maintainability: (this **and other complex or high-risk classes**): I'd still like to see more inline code comments to allow future maintainers to quickly follow along and get their bearings. Refer to https://github.com/frederik-hoeft/core/blob/main/source/Fho.Core/Fho.Core.Threading/Pessimistic/AlphaBetaLockSlim.cs for good inline comments of complex code
```

## T45

- batch: H1-G6-A
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/internal/DefaultDestinationHttpClient.java`
- line: 45 (originalLine: 45)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ILjq1`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034781024

### T45.1 — frederik-hoeft — 2026-12-23T15:36:22Z

- databaseId: `5034781024`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBipYA`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
`PROBLEMS` -- I can see the reasoning behind this name, but it's confusing/surprising to see a JSON mapper behind it -> rename for clarity
```

## T46

- batch: H1-G6-B
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/JwtCredentialClaims.java`
- line: 159 (originalLine: 159, startLine: 132, originalStartLine: 132)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ILmJH`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034798180

### T46.1 — frederik-hoeft — 2026-12-23T15:37:43Z

- databaseId: `5034798180`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBjsZA`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
another example for code where more comments would be great
```

## T47

- batch: H1-G3
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/PkixJwtSignatureService.java`
- line: 35 (originalLine: 35)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ILo8c`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034817706

### T47.1 — frederik-hoeft — 2026-12-23T15:39:18Z

- databaseId: `5034817706`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBk4qg`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
P3 security/maintainability: consider blacklisting vs. whitelisting of actually supported headers
```

## T48

- batch: H1-G6-A
- path: `src/backend/sharewise/shared/src/test/java/de/hsh/favs/sharewise/shared/infra/di/internal/AuthorizationContextTests.java`
- line: 314 (originalLine: 314)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7ILsKx`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5034839765

### T48.1 — frederik-hoeft — 2026-12-23T15:41:04Z

- databaseId: `5034839765`
- comment_id: `PRRC_kwDOVF_5xc8AAAABLBmO1Q`
- commit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- originalCommit: `bab039c0a502b30f2770d8c59339f903b26f2f06`
- outdated: `False`

```markdown
prefer imports over FQCNs
```
