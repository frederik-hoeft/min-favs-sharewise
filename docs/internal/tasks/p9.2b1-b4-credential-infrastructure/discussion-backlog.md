# P9.2b1/b4 - Deferred H1 discussion notes

**Status:** data for the H1 aggregate gate. These items are not implementation work in Phases B–D. **Specification:** [Agreed architecture](specification.md). **Plan:** [Implementation plan](plan.md).

The notes below record design questions that surfaced during Phase A and should be discussed with the maintainer at H1. They do not change the approved contract or authorize follow-up implementation on this branch.

## Coupling in `JwtSignerName`

`JwtSignerName` encodes category, purpose and deployment as one URI SAN, and its constructor already binds IAM and Groups to a single purpose each (`access`, `membership`). Service signers reuse the purpose segment for the logical principal (`JwtSignerName.service(principal, deployment)` / `JwtSignerPolicy.service(principal)`).

That makes signer policy matching a structural property of the name: category+purpose identify the profile, and deployment is omitted from the verifier policy so any certified replica of that purpose is accepted. The coupling is convenient for the one-SAN model, but it also means a Service Principal cannot have a purpose distinct from its principal identifier, and IAM/Groups cannot grow a second signing purpose without changing the name type.

H1 should decide whether this identifier/policy overlay stays the long-term model or whether purpose and principal should become independent fields.

## `Set.of("iss", "sub", "aud", "iat", "nbf", "exp", "jti")` in `PkixJwtSignatureService`

`PkixJwtSignatureService.nimbusClaims` rebuilds a Nimbus claim set from Spring's `JwtClaimsSet` and skips registered JWT names with a freshly materialized `Set.of(...)`. `JwtCredentialClaims` already keeps `RESERVED_CLAIMS` (those names plus `sid` / `principal_iss` / `principal_sid`) and `METADATA_CLAIMS` (`iss`, `aud`, `iat`, `nbf`, `exp`, `jti` — no `sub`).

The PKIX skip set exists because Spring stores `iss` as a `URL`/`Instant` that Nimbus Gson cannot serialize, so those members are copied through typed Nimbus setters (including `sub`). The inline set is easy to drift from the claims helper, and the surrounding comments explain a Spring/Nimbus impedance mismatch rather than a credential invariant.

H1 should decide whether registered-name handling becomes one shared constant with an explicit `sub` rule, and how much of that Spring/Nimbus detail belongs in comments.

## Inline comments in `de.hsh.favs.sharewise.shared.infra.security`

The PKIX JWT layer carries a high density of comments: Spring Instant/URL conversion, TrustAnchor date checking, cache key identity, SAN bind, and rejected JOSE headers. Some restate type names or library quirks; others document fail-closed rules that are not obvious from signatures.

H1 should set the expected comment density for this package so later phases neither strip load-bearing trust notes nor keep commentary that duplicates the specification.

## BouncyCastle inclusion

`bcpkix-jdk18on` 1.80 is a test-scoped dependency of `shared` (`PkixTestCertificates`) and a main-scoped dependency of `test-support` (`CredentialCertificates`). Production code uses JCA/PKIX and Nimbus only. `shared` cannot depend on `test-support`, so the cert factory is duplicated.

H1 should confirm that BouncyCastle remains test-only, whether the two factories should stay duplicated, and whether a future test-only helper module is worth the extra artifact.

## Max header size tracking SSOT

Certificate-bearing token budgets are currently stated in several places that must stay aligned:

- IAM compact JWT: `IamCredentialVerifier.MAX_HTTP_ACCESS_TOKEN_LENGTH` (8192) and the IAM profile
- Supplementary compact JWT: `SupplementaryCredentialRouter.MAX_TOKEN_LENGTH` (4096)
- Attestation header: `AttestationTransport.MAX_HEADER_LENGTH` (16384) and `MAX_COUNT`
- Absolute profile cap: `JwtCredentialProfile.ABSOLUTE_MAXIMUM_TOKEN_LENGTH` (16384)
- Frontend: `src/frontend/lib/api/authorization-protocol.ts` (`MAX_ATTESTATION_LENGTH` / `MAX_ATTESTATION_HEADER_LENGTH`)
- Server: `server.max-http-request-header-size=48KB`
- Proxy: Compose nginx `large_client_header_buffers 4 32k`

Phase A coordinated those values from generated certificates. There is still no single published constant or table that every layer imports.

H1 should decide whether budgets stay as reviewed duplicated constants with tests at each boundary, or whether a generated/shared manifest becomes the source of truth across Java, TypeScript and proxy config.

## Outbound HTTP resilience for b2/b3

The shared destination client now carries per-call authentication intent, an optional JSON body and a split between Unauthorized (`401` / `invalid_credential`) and authoritative `403` denial. Circuit breaking and GET-only retry stay as they are.

Per-destination concurrency (bulkhead), a monotonic end-to-end call budget across signing and transport, and retry of only classified transients belong to the first real authority adapters in **b2/b3**. Those tasks should size the limits against `IdentityPort.verifyCurrent` and `GroupAuthorizationPort.verifyCurrent` rather than extending this client in isolation.
