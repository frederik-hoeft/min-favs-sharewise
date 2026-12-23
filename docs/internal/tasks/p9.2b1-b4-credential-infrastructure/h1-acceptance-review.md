# P9.2b1/b4 - H1 acceptance review threads

**Status:** round-1 review log (38 threads at H1-F0). H1-F0 through H1-F6 and H1-G0 through H1-G6 are closed on the branch. Remaining GitHub threads after the `0fc2eb27` re-review live in [h1-round3-review.md](h1-round3-review.md). **Specification:** [Agreed architecture](specification.md). **Plan:** [Implementation plan](plan.md).

This file keeps the original GitHub wording of the unresolved [PR #67](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67) review threads, including later maintainer decisions posted as replies. It is not architecture documentation. Steady-state contracts stay in the specification and in `docs/`. Implementation follow-up is grouped in [H1 follow-up batches](plan.md#h1-follow-up-batches-pr-67).

Fetched from GitHub GraphQL `reviewThreads` and REST `/pulls/67/comments` on 2026-12-22 against HEAD `429186b273e85ddca8275f1ef242c10459152f20`. Counts: 44 threads, 38 unresolved, 6 resolved; 67 review comments in total (38 first comments, 23 replies on unresolved threads, 6 resolved). Every REST comment belongs to a GraphQL thread. GitHub diff hunks are omitted; comment bodies are copied verbatim.

## H1 follow-up grouping

Each unresolved thread maps to one H1-F batch. Replies travel with their thread. H1-F0 is this archive. Product follow-up H1-F1 through H1-F6 is closed on the branch. Remaining unresolved threads after the `bab039c0` re-review are grouped in [h1-rereview.md](h1-rereview.md).

| ID | Path | Summary | Batch |
| --- | --- | --- | --- |
| [T01](#t01) | `init-jwt-keys.sh` | P1 rollback / maintainer: downgrade to P3, no cross-format Compose rollback | H1-F1 (docs) + H1-F5 (code) |
| [T02](#t02) | `PkixPathValidator.java` | P2 JWT skew on trust-anchor; re-review: `[notBefore, notAfter)` no PKIX skew | H1-F2 |
| [T03](#t03) | `DefaultDestinationHttpClient.java` | P2 401/403 as denial; re-review: do not infer business denial from 403 | H1-F4 |
| [T04](#t04) | `CredentialCorrelation.java` | P2 ambiguous material; re-review: pre-entry recovery, not 500 | H1-F3 |
| [T05](#t05) | `ReloadingJwtSigner.java` | P2 single-flight; re-review: retry even with no snapshot, no per-sign PKIX | H1-F2 |
| [T06](#t06) | `smoke.py` | P2 smoke C9–C12 remainder | H1-F5 |
| [T07](#t07) | `PkixJwtSignatureService.java` | P3 compact JWS; re-review: canonical Base64URL / unused bits | H1-F2 |
| [T08](#t08) | `api-http-smoke.py` | Modularize 700+ LoC smoke | H1-F5 |
| [T09](#t09) | `discussion-backlog.md` | Add resilience to b2/b3 backlog scope | H1-F1 |
| [T10](#t10) | `discussion-backlog.md` | Header-size SSOT per layer, not a generated manifest | H1-F6 |
| [T11](#t11) | `backlog.md` | Shared HTTP resilience ownership b1 vs b2/b3 | H1-F1 |
| [T12](#t12) | `ApiRouteAuthorizationManager.java` | FQCN → imports (global) | H1-F6 |
| [T13](#t13) | `application.properties` | Shared backend header-size config | H1-F6 |
| [T14](#t14) | `IamBearerIngressFilter.java` | JavaDoc/comments on security-relevant code | H1-F6 |
| [T15](#t15) | `OperationDirectUserCredentialSource.java` | FQCN → imports | H1-F6 |
| [T16](#t16) | `OperationDirectUserCredentialSource.java` | Unique credential lookup API | H1-F3 |
| [T17](#t17) | `AdmissionSnapshot.java` | Full JavaDoc on high-risk members | H1-F6 |
| [T18](#t18) | `CredentialCorrelation.java` | Inline comments on security-critical methods | H1-F6 |
| [T19](#t19) | `CredentialCorrelation.java` | SoC: single material dictionary | H1-F3 |
| [T20](#t20) | `CredentialReference.java` | When is empty `credentialId` valid? | H1-F3 |
| [T21](#t21) | `DefaultDestinationHttpClient.java` | Composable resilience vs auth (b2/b3) | H1-F1 |
| [T22](#t22) | `DefaultDestinationHttpClient.java` | Hand-rolled JSON problem parse (P2) | H1-F4 |
| [T23](#t23) | `ServiceInboundVerificationConfiguration.java` | FQCN + inline comments | H1-F6 |
| [T24](#t24) | `JwtCredentialClaims.java` | Decompose accept; no open CoR | H1-F3 |
| [T25](#t25) | `JwtPrincipalBinding.java` | Explanation / comment | H1-F6 |
| [T26](#t26) | `JwtSignerName.java` | Move IAM/Groups factories out of shared | H1-F2 |
| [T27](#t27) | `PkixCertificates.java` | Higher useful comment density | H1-F6 |
| [T28](#t28) | `PkixJwtSignatureService.java` | Hoist registered-name set | H1-F2 |
| [T29](#t29) | `PkixJwtSignatureService.java` | Comments: what and why | H1-F6 |
| [T30](#t30) | `PkixPathValidator.java` | Comments for magic constants | H1-F6 |
| [T31](#t31) | `PkixTrust.java` | Document/test chain and DER limits | H1-F2 (tests) + H1-F6 (comments) |
| [T32](#t32) | `ReloadingJwtSigner.java` | More comments | H1-F6 |
| [T33](#t33) | `SigningMaterial.java` | Named correspondence-challenge constant | H1-F2 |
| [T34](#t34) | `SigningMaterial.java` | FQCN → imports | H1-F6 |
| [T35](#t35) | `SupplementaryCredentialRouter.java` | SSOT or comment for token limits | H1-F6 |
| [T36](#t36) | `SupplementaryCredentialIngressFilter.java` | Add comments | H1-F6 |
| [T37](#t37) | `AttestationTransport.java` | SSOT + comments | H1-F6 |
| [T38](#t38) | `pki.py` | P2 verify new leaf against replacement CA | H1-F5 |

Maintainability threads (manual architecture review): T08, T10, T12–T15, T17, T18, T23, T25, T27, T29, T30, T32, T34–T37, with T14 as the umbrella comment-density instruction.

## Already resolved on `429186b2`

These six threads were closed by the earlier PR #67 follow-up. They are listed so the original 13-finding review can be reconstructed; they are not H1-F work.

| Finding | URL |
| --- | --- |
| P1 Compose `ca.srl` on the read-only CA volume | [comment](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227471) |
| P2 `DestinationCall` cannot express POST | [comment](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227511) |
| P2 Delegation chosen per destination | [comment](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227525) |
| P2 No bulkhead / complete deadline (deferred to b2/b3) | [comment](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227530) |
| P2 Typed credential identity through admission | [comment](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227576) |
| P3 Smoke bearer in file/argv | [comment](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227609) |

Related unresolved threads remain where the re-review found leftover work.

## Review summaries

These are the PR review bodies that introduced or framed the inline threads. They are not inline comments.

### Review 6463810388

- author: `frederik-hoeft`
- state: `COMMENTED`
- submitted: 2026-12-22T16:16:18Z
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#pullrequestreview-6463810388

```markdown
Independent adversarial review against the approved P9.2b1/b4 specification, plan and downstream Phase 9 integration contracts. Attached 13 inline findings (2 P1, 9 P2, 2 P3), with concrete failure scenarios and proposed corrections. I independently reproduced the OpenSSL serial-file failure, expired trust-anchor acceptance and permissive Nimbus compact-signature parsing. The 14 daemon-free key-init tests passed; I did not run the full updated Maven reactor or live Compose/k3d suites. Documentation reconciliation deferred to Phase E is not treated as a separate defect.
```

### Review 6465704097

- author: `frederik-hoeft`
- state: `COMMENTED`
- submitted: 2026-12-22T18:05:40Z
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#pullrequestreview-6465704097

```markdown
Independent adversarial review against the approved P9.2b1/b4 specification and plan (phases A–D). I traced the core PKIX path (`PkixJwtSignatureService`, `ReloadingJwtSigner`, `PkixPathValidator`), admission (`IamBearerIngressFilter`, `CredentialCorrelation`), outbound client (`DefaultDestinationHttpClient`), and deployment cutover (cert-manager Certificates, `init-jwt-keys.sh`, backend mounts).

**Deduplication:** The 13 existing review threads already capture the substantive defects I would have raised (Compose CA volume write on leaf reissue, rollback incompatibility, trust-anchor skew, HTTP call model / delegation / deadline / denial classification, material ambiguity, signer single-flight, typed identity vs issuer-prefix reconstruction, smoke coverage gaps, compact JWS syntax). I did not identify additional P1 or P2 issues beyond those.

**Residual notes (not new defects):**
- Root-trust withdrawal remains a coordinated-restart concern per the spec; the existing skew and smoke threads cover the related verification gaps.
- The HTTP retry surface and header-budget confirmation are already addressed in the existing DefaultDestinationHttpClient and smoke threads.
- No clear trust-boundary bypass or second bearer stack was observed in the reviewed paths. Existing operation-scope, fail-closed admission, and no-private-key-in-verifier properties hold.

Overall the implementation follows the agreed contract closely. The existing inline findings are the ones that should be resolved before H1. Documentation reconciliation stays in phase E.
```

### Review 6467340492

- author: `frederik-hoeft`
- state: `COMMENTED`
- submitted: 2026-12-22T21:03:26Z
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#pullrequestreview-6467340492

```markdown
Manual architecture / maintainability review
```

### Review 6469092937

- author: `frederik-hoeft`
- state: `COMMENTED`
- submitted: 2026-12-22T21:47:07Z
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#pullrequestreview-6469092937

```markdown
Follow-up to the re-review of `429186b`. The agreed additional PKI finding is below; remaining findings and agreed design refinements are recorded in their existing threads to avoid duplicates.
```

## Unresolved threads

Thread identifiers T01–T38 follow GitHub GraphQL unresolved-thread order, which matches the 38 unresolved comments in the PR UI. Each comment body is the GitHub text at fetch time.

## T01

- batch: H1-F1 (docs) + H1-F5 (code)
- path: `deploy/iam-key-init/init-jwt-keys.sh`
- line: 187 (originalLine: 184, startLine: 187)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HqhLg`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227488

### T01.1 — frederik-hoeft — 2026-12-22T16:16:18Z

- databaseId: `5020227488`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqXoA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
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
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
**Maintainer decision: downgrade to P3 (documentation/temporary-code cleanup), no cross-format Compose rollback requirement.** The currently deployed Compose instance will stay on its existing release until it is replaced by K3s. Its data is test/playground data; at most an optional PostgreSQL dump/restore may be used for migration. Existing signing keys, certificates, and JWT continuity are explicitly out of scope; users may reauthenticate. No intermediate in-place raw-key-to-PKIX Compose cutover or rollback across that boundary is needed. Reconcile D5/C12, the host runbook and acceptance scope with this approved exception. Keep fresh PKIX Compose provisioning/ordinary same-format behavior working while Compose remains in the repository; remove the unreliable cross-format rollback guard and obsolete migration-specific machinery if no longer needed, rather than introduce new compatibility infrastructure. The separate k3d renewal and CA replacement requirements remain unchanged.
```

## T02

- batch: H1-F2
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/PkixPathValidator.java`
- line: 101 (originalLine: 101, startLine: 101)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HqhLo`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227499

### T02.1 — frederik-hoeft — 2026-12-22T16:16:18Z

- databaseId: `5020227499`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqXqw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
**P2 · JWT skew incorrectly extends trust-anchor certificate validity (D2/C3).**

The selected CA trust anchor is explicitly checked using JWT clock skew here; Java PKIX does not date-check the trust anchor itself. I compiled this actual path validator using independently generated certificates: with 30 seconds skew it accepted the path exactly at CA expiry and at +1 and +29 seconds, rejecting at +30. The cache skips storing expired results but verification still consumes the fresh result.

D2 requires strict certificate/path/anchor validity independently of JWT skew. Check both validity boundaries without skew, including cached paths (and clock movement). The existing expired-anchor test uses an anchor expired a full minute ago, so it misses the boundary; test before, at and after expiry with warm and cold caches.
```

### T02.2 — frederik-hoeft — 2026-12-22T21:47:41Z

- databaseId: `5024374425`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3nemQ`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
Re-review of `429186b`: the selected-anchor expiry fix is correct, but strict path validity remains incomplete. I compiled the updated validator/cache against independently generated certificates: a leaf was accepted exactly at `notAfter`, and a warmed path was returned after moving the clock before `notBefore`. Agreed correction: remove JWT skew from the PKIX trust/validation contract altogether; capture the intersection of validity periods of the leaf, intermediates and selected anchor, and enforce `[notBefore, notAfter)` for fresh verification, cache hits and signing snapshots. JWT timestamp skew belongs exclusively in claim validation. Add exact-boundary and backward-clock/warmed-cache tests, including the selected anchor.
```

## T03

- batch: H1-F4
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/internal/DefaultDestinationHttpClient.java`
- line: None (originalLine: 175, startLine: None)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7HqhL_`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227537

### T03.1 — frederik-hoeft — 2026-12-22T16:16:18Z

- databaseId: `5020227537`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqX0Q`
- commit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `True`

```markdown
**P2 · HTTP 401/403 is not necessarily authoritative business denial (D4/C9).**

Consider Finance admitting an IAM credential that expires before Groups receives the delegated membership check. Groups returns `401 invalid_credential`; this code maps it to Denied, although Groups never performed the authoritative membership decision. The same issue arises with rejected service credentials, incorrect audience and capability configuration. The shared client discards the problem response information needed by the typed adapter.

Preserve sufficient structured HTTP outcome information for the typed authority adapter to classify the response. Failure to authenticate the inter-service request or obtain fresh evidence is Unavailable, distinct from an authoritative user/membership denial. Add a real expired-delegated-credential and rejected-service-credential case.
```

### T03.2 — frederik-hoeft — 2026-12-22T21:47:49Z

- databaseId: `5024375676`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3njfA`
- commit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `True`

```markdown
Re-review: 401 is now correctly unavailable, but the existing ingress explicitly emits `403 access_denied` for authenticated callers lacking route capability (`IamBearerSecurityConfiguration`); no domain verification necessarily occurred. Agreed design: the shared HTTP facility handles service authentication, transport, bounded execution and structured HTTP/transport outcomes. IAM/Groups typed adapters own the authoritative interpretation and response/identity/scope correlation. An ingress/capability rejection, malformed response or inability to obtain required fresh evidence is unavailable, not authoritative denial. Do not have the generic shared client infer business denial from status alone; preserve validated problem metadata and wire status for typed classification. Coordinate with the b2/b3 resilience work and the existing manual JSON-parser thread.
```

## T04

- batch: H1-F3
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/claims/internal/CredentialCorrelation.java`
- line: 116 (originalLine: 112, startLine: 116)
- outdated: `False`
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

## T05

- batch: H1-F2
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/ReloadingJwtSigner.java`
- line: None (originalLine: 73, startLine: None)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7HqhMN`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227562

### T05.1 — frederik-hoeft — 2026-12-22T16:16:18Z

- databaseId: `5020227562`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqX6g`
- commit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `True`

```markdown
**P2 · Signer reload is not single-flight or bounded on failure (D2/C8).**

Once refresh expires, concurrent signers independently load and validate the PEM files and may publish snapshots out of order. When reload fails, the retained snapshot's refreshAt is still expired, so every subsequent request retries the filesystem/crypto work and logs warnings. Also, `PkixJwtSignatureService.sign()` performs complete PKIX path validation per signature despite the snapshot already having validated immutable signing material.

Use single-flight refresh coordination, bounded retry intervals after failures, and validation information tied to the exact immutable signing snapshot. Keep checking validity and requested token lifetime on each signature. Add concurrent mixed-generation/failed-reload tests that establish bounded work and recovery.
```

### T05.2 — frederik-hoeft — 2026-12-22T21:48:04Z

- databaseId: `5024378203`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3ntWw`
- commit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `True`

```markdown
Re-review: single-flight refresh and 30 s retry delay while the previous snapshot is usable are improvements. Once no usable snapshot exists, failed refresh does not advance the retry schedule; every subsequent caller serializes on the lock and repeats disk/crypto work. Also `PkixJwtSignatureService.sign()` still performs full PKIX validation per issuance. Agreed model: immutable, fully validated matching signing snapshot including effective path validity; single-flight refresh with bounded retry scheduling independent of snapshot usability; fail immediately if no usable snapshot exists between scheduled attempts. Per-signature checks must enforce current path validity and maximum token expiry without repeating path validation, while keeping the exact snapshot chain attached to the JWT. Test concurrent failed refresh both with and without usable material, recovery, mixed generations, and expiry boundaries.
```

## T06

- batch: H1-F5
- path: `deploy/k3d/smoke.py`
- line: 366 (originalLine: 364, startLine: 366)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HqhMd`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227590

### T06.1 — frederik-hoeft — 2026-12-22T16:16:19Z

- databaseId: `5020227590`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqYBg`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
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
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
Re-review: the new serial comparison on a real issued IAM JWT is a meaningful improvement. Remaining agreed acceptance gaps: C9 exercise genuine operation-admitted direct IAM delegation and bounded failures; C10 four distinct valid supplementary credentials within the supported aggregate budget together with relevant primary/service/delegated proofs; C11 prove application issuance changes for Groups and representative Service signers, not merely Secret updates; C12 verify rejection of old Group/Service credentials and Transport CA withdrawal/recovery through an actual hostname-verified HTTPS fixture. Check that the old IAM JWT has not expired when asserting post-cutover rejection (otherwise 401 is a false positive). The later E2E run gives positive recovery evidence; explicitly prove an existing account/session from before replacement can recover as well. A bounded poll of actual new issuance is preferable to a fixed sleep. Keep the scope representative; full b5 transport rollout remains deferred.
```

## T07

- batch: H1-F2
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/PkixJwtSignatureService.java`
- line: 114 (originalLine: 114, startLine: 114)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HqhMk`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5020227596

### T07.1 — frederik-hoeft — 2026-12-22T16:16:19Z

- databaseId: `5020227596`
- comment_id: `PRRC_kwDOVF_5xc8AAAABKzqYDA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
**P3 · Compact JWS syntax isn't consistently enforced (D2/C3).**

Supplementary HTTP transport checks the compact Base64URL alphabet, but primary/service paths rely on Nimbus parsing. I independently tested Nimbus 10.9.1: appending `!`, `$` or `=` to a valid ES256 signature segment still passed signature verification. This is not permission forgery, but violates rejection of malformed encodings and allows noncanonical representations of the same proof.

Centralize strict compact JWS syntax/canonical Base64URL validation at the common JWT verification boundary, including negative tests for primary, delegated and service bearers.
```

### T07.2 — frederik-hoeft — 2026-12-22T21:48:17Z

- databaseId: `5024380620`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3n2zA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `ff9b5200e2e5f9cfbc25a98b561505c4b7c1e506`
- outdated: `False`

```markdown
Re-review: the alphabet check fixes the original punctuation/padding examples, but is not canonical Base64URL validation. I generated an ES256 JWT and changed the final signature character `w` to `x` (identical decoded bytes; non-zero unused trailing bits): `CompactJws.isCanonical()` returned true and Nimbus verified it. Agreed correction: enforce canonical unpadded Base64URL encoding in all three segments at the common admission boundary (proper lengths/trailing bits, or decode/re-encode equality within existing input bounds). Test an altered unused-bit signature across primary, supplementary, and service/delegated paths. This is not signature forgery; it prevents multiple textual encodings of the same proof and inconsistent duplicate/material handling.
```

## T08

- batch: H1-F5
- path: `deploy/scripts/api-http-smoke.py`
- line: 760 (originalLine: 760, startLine: 759)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7Hwxt6`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5022994289

### T08.1 — frederik-hoeft — 2026-12-22T19:47:06Z

- databaseId: `5022994289`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2TPcQ`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
let's modularize this 700+ LoC file: infra/tooling module + entry point + context-specific scenarios (iam, groups, finance)
```

### T08.2 — frederik-hoeft — 2026-12-22T21:49:26Z

- databaseId: `5024393050`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3onWg`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
Agreed. Keep `api-http-smoke.py` as the executable entry point (existing callers remain unchanged); extract cohesive transport/tooling (host/container execution, HTTPS, cookies and secret-safe request handling), credential/signature helpers, and IAM/Groups/Finance/PKI scenarios into a small package. Scenarios should not duplicate subprocess/curl orchestration. Use the same opportunity to make retained bearer handoff use a private temporary directory and outer-scope cleanup, including failed acceptance runs.
```

## T09

- batch: H1-F1
- path: `docs/internal/tasks/p9.2b1-b4-credential-infrastructure/discussion-backlog.md`
- line: 55 (originalLine: 55, startLine: 51)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7Hw900`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023080903

### T09.1 — frederik-hoeft — 2026-12-22T19:54:15Z

- databaseId: `5023080903`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2Yhxw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Needs to be added to the b2/3 backlog scope
```

## T10

- batch: H1-F6
- path: `docs/internal/tasks/p9.2b1-b4-credential-infrastructure/discussion-backlog.md`
- line: 37 (originalLine: 37, startLine: 37)
- outdated: `False`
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

## T11

- batch: H1-F1
- path: `docs/internal/tasks/backlog.md`
- line: 358 (originalLine: 358, startLine: 357)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HxD5H`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023124973

### T11.1 — frederik-hoeft — 2026-12-22T19:57:57Z

- databaseId: `5023124973`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2bN7Q`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
shared scope update to handle / implement resilience aspects in the shared cluster-internal HttpClient implementation.
```

### T11.2 — frederik-hoeft — 2026-12-22T21:49:20Z

- databaseId: `5024391923`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3oi8w`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed b2/b3 shared scope: explicitly record completion of dependency-scoped bulkheads, monotonic full-call deadlines (including signing, transport and body consumption), transient-only retry selection, safe retry of explicitly replay-safe read-only POST verification operations, and independent circuit state. `DestinationCall` now carries a JSON body but still forbids marking POST replay-safe; classify by operation semantics, not solely verb. The approved D4/C9 currently require these properties in b1, so formally reconcile task ownership/acceptance rather than silently marking the incomplete guarantees implemented.
```

### T11.3 — frederik-hoeft — 2026-12-22T21:58:24Z

- databaseId: `5024491096`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3umWA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Confirmed scope boundary with maintainer: **b1/b4 must deliver** correct service authentication and explicit delegation, safe bounded standard response parsing, structured HTTP/transport outcomes (remove the generic 403-to-authoritative-Denied inference in this PR), verified HTTPS and destination isolation. **b2/b3 own** completion/composition of dependency-specific resilience (end-to-end monotonic budgets, bulkheads, transient-only retries and replay-safe verification POSTs) and authority-specific response interpretation/correlation with the actual adapters. Update the approved specification/acceptance ownership, without claiming the deferred guarantees are already implemented. Preserve existing transaction, credential and non-replay semantics throughout.
```

## T12

- batch: H1-F6
- path: `src/backend/sharewise/hosts/modulith/src/main/java/de/hsh/favs/sharewise/ApiRouteAuthorizationManager.java`
- line: 49 (originalLine: 49, startLine: 49)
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

## T13

- batch: H1-F6
- path: `src/backend/sharewise/hosts/modulith/src/main/resources/application.properties`
- line: 38 (originalLine: 38, startLine: 38)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HxO4q`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023205046

### T13.1 — frederik-hoeft — 2026-12-22T20:05:14Z

- databaseId: `5023205046`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2gGtg`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
together with the SSOT about header sizes, maybe we can at least configure backend header sizes centrally here?
```

### T13.2 — frederik-hoeft — 2026-12-22T21:49:17Z

- databaseId: `5024391327`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3ognw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed: keep a canonical shared backend header-size configuration for all composed hosts as they are introduced, with an explicit shared resource/import or supported common configuration mechanism. Avoid competing artifact-level `application.properties` resources being selected accidentally. This is a server/infrastructure limit, separate from credential-protocol limits. Reference the central documented budget contract (see the discussion-backlog SSOT thread).
```

## T14

- batch: H1-F6
- path: `src/backend/sharewise/iam-client/src/main/java/de/hsh/favs/sharewise/identity/internal/web/IamBearerIngressFilter.java`
- line: 86 (originalLine: 86, startLine: 86)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HxW1K`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023260906

### T14.1 — frederik-hoeft — 2026-12-22T20:10:11Z

- databaseId: `5023260906`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2jg6g`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
(for all security-relevant code touched in this PR): add javadoc to non-trivial internal/private members and add helpful inline code comments to complex / non-obvious operations; comment-density should depend on operational complexity and risk and should be added where helpful/useful
```

### T14.2 — frederik-hoeft — 2026-12-22T21:49:39Z

- databaseId: `5024395495`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3ow5w`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed review intent: document trust boundaries, accepted/forbidden states, fail-closed behavior, ordering and concurrency/lifecycle assumptions, not line-by-line syntax. For high-risk non-trivial helpers and internal APIs, meaningful JavaDoc plus inline rationale where control/data flow is subtle. Include ingress, correlation, cryptographic path/claim verification, signer refresh, and rejected-material handling; trivial members need not receive boilerplate.
```

## T15

- batch: H1-F6
- path: `src/backend/sharewise/iam-client/src/main/java/de/hsh/favs/sharewise/identity/internal/OperationDirectUserCredentialSource.java`
- line: 42 (originalLine: 42, startLine: 42)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HxiiJ`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023339636

### T15.1 — frederik-hoeft — 2026-12-22T20:16:50Z

- databaseId: `5023339636`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2oUdA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
import vs. FQCN bloat (see earlier comment, fix globally without risky `sed` / regex-replace)
```

## T16

- batch: H1-F3
- path: `src/backend/sharewise/iam-client/src/main/java/de/hsh/favs/sharewise/identity/internal/OperationDirectUserCredentialSource.java`
- line: 47 (originalLine: 47, startLine: 43)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7Hxo86`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023384024

### T16.1 — frederik-hoeft — 2026-12-22T20:20:41Z

- databaseId: `5023384024`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2rB2A`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
I feel like I've seen this pattern of "iterate credentials to find by origin" repeatedly (search for duplicates/similar patterns + consider extending the AuthorizationContext to provide such functionality / convenience APIs)
```

### T16.2 — frederik-hoeft — 2026-12-22T21:49:34Z

- databaseId: `5024394418`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3ossg`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Validated similar selection in `DefaultIdentityContext`, `GroupAttestationIssuer`, and `OperationDirectUserCredentialSource`; `DefaultAuthorizationContext` already has issuer/profile and compound-ID filtering. Agreed extension: a uniqueness-aware `findUniqueCredential(issuer, profile)` (and exact-origin selection if useful), returning absence or throwing on ambiguity. Reuse it for single-primary selection rather than arbitrary `findFirst()`; keep domain-specific direct/delegation policy in consumers. Multiple Group attestations must remain allowed, so retain list retrieval too.
```

## T17

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/claims/internal/AdmissionSnapshot.java`
- line: 10 (originalLine: 10, startLine: 10)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HxtwJ`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023417320

### T17.1 — frederik-hoeft — 2026-12-22T20:23:31Z

- databaseId: `5023417320`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2tD6A`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
security-related / high-risk members (including internal ones) deserve full java doc (including parameters, non-trivial private members, etc.)
```

## T18

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/claims/internal/CredentialCorrelation.java`
- line: 24 (originalLine: 24, startLine: 24)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HxzhY`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023457335

### T18.1 — frederik-hoeft — 2026-12-22T20:26:54Z

- databaseId: `5023457335`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2vgNw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
complex, security-critical methods like this (this instance and related / adjacent types) would benefit from inline comments
```

## T19

- batch: H1-F3
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/claims/internal/CredentialCorrelation.java`
- line: 70 (originalLine: 70, startLine: 69)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7Hx7A6`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023509397

### T19.1 — frederik-hoeft — 2026-12-22T20:31:37Z

- databaseId: `5023509397`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2yrlQ`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
SoC: aren't these internal lookup optimizations of DefaultAdmittedCredentialMaterial? Tentatively, this method does a bit much, subject to discussion
```

### T19.2 — frederik-hoeft — 2026-12-22T21:49:37Z

- databaseId: `5024394987`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3ou6w`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed simplification: one authoritative immutable `Map<CredentialReference, RetainedCredential>` where values contain the finalized exact `ClaimOrigin` and opaque compact material. `find(ClaimOrigin)` derives the reference and checks full origin equality, not merely matching ID; origins without a usable reference resolve no material. Material construction owns indexing and unique-reference validation, via a factory/builder on `DefaultAdmittedCredentialMaterial` or equivalent. `CredentialCorrelation` owns validation, correlation, provenance and atomic snapshot publication. The two ambiguity sets/checks and redundant origin index are unnecessary once collisions are rejected during construction. Preserve identical duplicate semantics and use the existing pre-entry supplementary rejection protocol for conflicting supplied attestations (see follow-up review thread).
```

## T20

- batch: H1-F3
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/claims/CredentialReference.java`
- line: 24 (originalLine: 24, startLine: 24)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyAm4`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023548114

### T20.1 — frederik-hoeft — 2026-12-22T20:34:48Z

- databaseId: `5023548114`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK21C0g`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
check: `credentialId` is nullable/optional, but under what domain circumstances is "empty" a valid value here?
```

### T20.2 — frederik-hoeft — 2026-12-22T21:49:30Z

- databaseId: `5024393668`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3opxA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed distinction: `CredentialReference.credentialId` is already required/nonblank. Generic `ClaimOrigin.credentialId` is optional (non-JWT evidence without retained bearer material); all actual admitted JWTs require `jti`, so there is no valid current JWT case with an empty ID. Keep generic evidence extensibility, but require a usable compound reference for retaining a JWT; origin lookup with no reference returns absence. Document the invariant explicitly. D1 confirms current JTI values are UUIDs, not profile-encoded.
```

## T21

- batch: H1-F1
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/internal/DefaultDestinationHttpClient.java`
- line: 180 (originalLine: 180, startLine: 175)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyEfS`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023574958

### T21.1 — frederik-hoeft — 2026-12-22T20:37:04Z

- databaseId: `5023574958`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK22rrg`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
for the b2/b3 backlog: we probably want to decouple resilience config from service auth boilerplate, maybe make this composable?
```

### T21.2 — frederik-hoeft — 2026-12-22T21:49:46Z

- databaseId: `5024396711`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3o1pw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed direction for b2/b3: compose dependency execution policy (deadline, bulkhead, breaker, retry), service authentication (destination-audience signer and explicitly requested delegation), and verified HTTPS transport. Shared client returns structured transport/HTTP outcomes; typed IAM/Groups authority adapters interpret and correlate authoritative responses. A route capability refusal must not be mistaken for membership/user denial. Keep component boundaries purposeful; no speculative generic interceptor framework. Use the shared backlog entry to track the resilience scope and formal deferral.
```

## T22

- batch: H1-F4
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/internal/DefaultDestinationHttpClient.java`
- line: 211 (originalLine: 211, startLine: 211)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyFZv`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023581405

### T22.1 — frederik-hoeft — 2026-12-22T20:37:38Z

- databaseId: `5023581405`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK23E3Q`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
why are we doing (presumably) JSON by hand?
```

### T22.2 — frederik-hoeft — 2026-12-22T21:49:43Z

- databaseId: `5024396047`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3ozDw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
**P2 correctness / bounded-resource concern.** Confirmed: `problemCode()` locates the first textual `"code"` and the next quotes, rather than parsing JSON, so nested/escaped fields, wrong types, duplicates, malformed input or unrelated formats can produce incorrect failure classification. Also `response.getBody().readAllBytes()` is unbounded. Agreed fix: use the project's standard JSON implementation (`JsonMapper`/strict JSON config, `ApiProblems.CODE_PROPERTY`) or equivalent standard typed decoding, require an unambiguous correctly typed root problem code, preserve relevant wire status/metadata and treat malformed response as unavailable; bound response consumption. Add negative/limit tests and search other touched/related code for similar hand-written JSON or structural text-processing patterns; consolidate where justified.
```

## T23

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/internal/ServiceInboundVerificationConfiguration.java`
- line: 47 (originalLine: 47, startLine: 36)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyLdx`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023623236

### T23.1 — frederik-hoeft — 2026-12-22T20:41:14Z

- databaseId: `5023623236`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK25oRA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
FQCN bloat + could use some inline comments
```

## T24

- batch: H1-F3
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/JwtCredentialClaims.java`
- line: 141 (originalLine: 141, startLine: 82)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyR-Y`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023668576

### T24.1 — frederik-hoeft — 2026-12-22T20:45:09Z

- databaseId: `5023668576`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK28ZYA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Looks like this could benefit from a small internal handler/CoR pipeline
```

### T24.2 — frederik-hoeft — 2026-12-22T21:49:53Z

- databaseId: `5024398020`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3o6xA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agree on decomposing the method. Prefer explicit mandatory common validation (issuer/audience, temporal bounds, evidence translation) and narrowly scoped profile-specific subject/binding parsing functions, or a small typed strategy if that meaningfully improves cohesion. With three fixed credential variants, keep the security-critical order visible and mandatory; no open-ended configurable CoR unless independently extensible policies actually justify one.
```

## T25

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/JwtPrincipalBinding.java`
- line: 20 (originalLine: 20, startLine: 11)
- outdated: `True`
- graphql_id: `PRRT_kwDOVF_5xc7HyTw5`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023680615

### T25.1 — frederik-hoeft — 2026-12-22T20:46:10Z

- databaseId: `5023680615`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK29IZw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `True`

```markdown
could also benefit from an explanation / comment
```

## T26

- batch: H1-F2
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/JwtSignerName.java`
- line: 23 (originalLine: 23, startLine: 19)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyWjR`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023699954

### T26.1 — frederik-hoeft — 2026-12-22T20:47:48Z

- databaseId: `5023699954`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK2-T8g`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Coupling: this is the shared infra library which now needs to keep track of all its consumers, essentially. consider making this configurable or generic.

if completely unavoidable, consider at least separating policy (this) from the general implementation / parsing logic (below)
```

### T26.2 — frederik-hoeft — 2026-12-22T21:49:49Z

- databaseId: `5024397264`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3o30A`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed: retain the canonical category/purpose/deployment URI SAN wire format. Move IAM/Groups-specific purpose restrictions and convenience factories out of generic `JwtSignerName`/`JwtSignerPolicy` into the owning authority client/profile definitions. The shared parser validates canonical syntax, generic policy matches category/purpose exactly, and the shared service protocol binds its certified logical principal/deployment. Composition supplies the authority-owned policy; do not make verification accept arbitrary caller-provided names or weaken trust.
```

## T27

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/PkixCertificates.java`
- line: 24 (originalLine: 24, startLine: 24)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7Hyc5H`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023743730

### T27.1 — frederik-hoeft — 2026-12-22T20:51:39Z

- databaseId: `5023743730`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3A-8g`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
high-risk classes like this deserve higher comment-density (of useful comments)
```

## T28

- batch: H1-F2
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/PkixJwtSignatureService.java`
- line: 191 (originalLine: 191, startLine: 191)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyfWH`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023760798

### T28.1 — frederik-hoeft — 2026-12-22T20:53:02Z

- databaseId: `5023760798`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3CBng`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
perf: we're creating a disposable set of constants here in what in a tight loop.
```

### T28.2 — frederik-hoeft — 2026-12-22T21:49:56Z

- databaseId: `5024398599`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3o9Bw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed: investigate `JWTClaimsSet.getRegisteredNames()` from Nimbus and reuse it where exact semantics match the set of fields copied via typed setters. If not appropriate, hoist a single named immutable set out of the loop and avoid divergent registered-claim lists. Distinguish serialization-reserved names from credential-specific prohibited/required claims.
```

## T29

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/PkixJwtSignatureService.java`
- line: 33 (originalLine: 33, startLine: 33)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyhXV`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023775095

### T29.1 — frederik-hoeft — 2026-12-22T20:54:14Z

- databaseId: `5023775095`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3C5dw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
more comments: what are we doing and why. (keeping comments useful without restating each code line verbatim)
```

## T30

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/PkixPathValidator.java`
- line: 19 (originalLine: 19, startLine: 18)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyiEO`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023780034

### T30.1 — frederik-hoeft — 2026-12-22T20:54:40Z

- databaseId: `5023780034`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3DMwg`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
comments for "magic constants"
```

## T31

- batch: H1-F2 (tests) + H1-F6 (comments)
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/PkixTrust.java`
- line: 16 (originalLine: 16, startLine: 15)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HykIy`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023794243

### T31.1 — frederik-hoeft — 2026-12-22T20:55:51Z

- databaseId: `5023794243`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3EEQw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
comments for magic numbers: technical limits? chosen at random? chosen based on guesstimate or use-case?
```

### T31.2 — frederik-hoeft — 2026-12-22T21:49:59Z

- databaseId: `5024399183`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3o_Tw`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed: document the rationale for the inclusive chain-count and per-certificate DER limits (intended PKI hierarchy, wire-size amplification and bounded attacker-controlled parsing). Tie the limits to supported real certificate combinations and rejection tests; do not just label them technical limits without explaining why the chosen numbers suffice. See the central budget documentation thread.
```

## T32

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/ReloadingJwtSigner.java`
- line: 29 (originalLine: 29, startLine: 29)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyluU`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023805438

### T32.1 — frederik-hoeft — 2026-12-22T20:56:44Z

- databaseId: `5023805438`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3Ev_g`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
more comments
```

## T33

- batch: H1-F2
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/SigningMaterial.java`
- line: 80 (originalLine: 80, startLine: 73)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyoS8`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023822973

### T33.1 — frederik-hoeft — 2026-12-22T20:58:14Z

- databaseId: `5023822973`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3F0fQ`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
comments for magic bytes
```

### T33.2 — frederik-hoeft — 2026-12-22T21:50:03Z

- databaseId: `5024399796`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3pBtA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
Agreed: replace the repeated byte literals with a named constant for the fixed, non-secret key-correspondence challenge (e.g. descriptive ASCII string encoded explicitly). Explain that signing and verifying this same challenge proves correspondence; the bytes are an internal test message, not credential material or cryptographic randomness.
```

## T34

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/SigningMaterial.java`
- line: 74 (originalLine: 74, startLine: 74)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7Hyo6-`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023827193

### T34.1 — frederik-hoeft — 2026-12-22T20:58:32Z

- databaseId: `5023827193`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3GE-Q`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
import types instead of FQCN
```

## T35

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/security/SupplementaryCredentialRouter.java`
- line: 12 (originalLine: 12, startLine: 12)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7HyqhO`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023838196

### T35.1 — frederik-hoeft — 2026-12-22T20:59:25Z

- databaseId: `5023838196`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3Gv9A`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
SSOT for token/header limits or at least a comment for magic numbers
```

## T36

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/web/internal/SupplementaryCredentialIngressFilter.java`
- line: 30 (originalLine: 30, startLine: 30)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7Hyryi`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023846776

### T36.1 — frederik-hoeft — 2026-12-22T21:00:12Z

- databaseId: `5023846776`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3HReA`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
add comments
```

## T37

- batch: H1-F6
- path: `src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/web/AttestationTransport.java`
- line: 7 (originalLine: 7, startLine: 6)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7Hyspy`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5023852805

### T37.1 — frederik-hoeft — 2026-12-22T21:00:45Z

- databaseId: `5023852805`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3HpBQ`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
SSOT + comments
```

## T38

- batch: H1-F5
- path: `deploy/k3d/pki.py`
- line: 142 (originalLine: 142, startLine: 142)
- outdated: `False`
- graphql_id: `PRRT_kwDOVF_5xc7Hz2kk`
- url: https://github.com/frederik-hoeft/min-favs-sharewise/pull/67#discussion_r5024368345

### T38.1 — frederik-hoeft — 2026-12-22T21:47:07Z

- databaseId: `5024368345`
- comment_id: `PRRC_kwDOVF_5xc8AAAABK3nG2Q`
- commit: `429186b273e85ddca8275f1ef242c10459152f20`
- originalCommit: `429186b273e85ddca8275f1ef242c10459152f20`
- outdated: `False`

```markdown
**P2 · Root replacement must verify the newly issued leaf material, not just Certificate readiness (D5/C12).**

Confirmed this is the Kubernetes path: `deploy/scripts/test-k3d.sh` invokes `deploy/k3d/smoke.py`, which calls `replace_namespace_cas()` in the disposable k3d namespace immediately before restarting the backend (smoke.py:514–525). It is not retired Compose tooling. Deleting the leaf Secrets and waiting for existing Certificates to report Ready does not establish that the condition reflects reconciliation against the replacement CA.

Use a bounded verification/polling step before restarting consumers: each required Secret must exist, contain a matching key/certificate, validate against the newly installed appropriate root, and have the expected certified purpose/identity (DNS for Transport, URI SAN for JWT signing). A simple privileged acceptance utility is sufficient; do not introduce a custom controller. Include a regression for stale Ready / old leaf or missing Secret.
```

