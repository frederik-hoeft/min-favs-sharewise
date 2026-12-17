# Verified credentials and operation identity

ShareWise separates credential verification from the application decisions that depend on it. Before an application operation can use assertions supplied by a caller, the security boundary establishes which credentials are authentic and intended for that operation. The application then works with an immutable, operation-local view of their claims rather than with JWTs, servlet requests, or an ambient security principal. This separation lets IAM derive the caller's identity while leaving decisions about access to a particular resource with the context that owns that resource.

A verified credential is therefore **evidence**, not an authorization grant. Its signature and other validation checks establish the trustworthiness of its assertions under a configured issuer policy; they do not establish that an asserted role, identity, or capability permits a particular business action.

## Responsibilities and trust boundaries

The architecture separates six related questions, each answered at a different boundary:

| Responsibility | Question answered | Owner |
| --- | --- | --- |
| **Credential verification** | Is this credential authentic, intended for the expected audience and profile, and currently valid? | Trusted source-specific verification and credential providers |
| **Contextual admission** | Are independently verified credentials mutually consistent and bound to the admitted primary? | Mandatory correlation and domain validators |
| **Evidence access** | Which verified assertions and their origins are available to this operation? | Operation-scoped `AuthorizationContext` |
| **Semantic interpretation** | What application concept does that evidence establish, such as the caller's IAM identity? | Context-owned semantic services such as `IdentityContext` |
| **Authority-state verification** | Is the admitted caller still eligible according to current authority-owned state? | The owning authority through `IdentityPort` or `GroupAuthorizationPort` |
| **Business authorization** | May the caller perform this action on this resource in its current state? | The resource-owning application context |

This division matters whenever multiple authorities can assert facts about a caller. Claims may have identical names while referring to different resources, sessions, or issuers, so a generic list of claim values would be insufficient for reliable interpretation. Instead, the shared security infrastructure preserves the boundaries between credentials, and semantic contexts interpret those credentials in their own domain. In particular, the IAM identity derived from a primary credential does not also establish Group membership or authorize mutations in another context.

The published contracts follow the same division: `shared::security` provides JWT verification and signing as well as opaque application token mechanics, `shared::claims` exposes accepted evidence, and `shared::di` supplies the operation lifetime. IAM publishes `identity.IdentityContext` for interpreting primary identity and `identity.IdentityPort` for synchronous verification against its current state. Group Management publishes the equivalent membership contracts described in [distributed authorization](distributed-authorization.md#evidence-admission-and-semantic-authorization). Application services can therefore depend on semantic contracts without introducing transport or cryptographic concerns into their domain logic. The IAM and Group client artifacts own their verification profiles, public-key trust configuration, evidence providers and semantic contexts; a consumer can admit evidence without loading an issuer or its state. Authority artifacts alone compose issuance with private signing-key configuration. The modulith combines both sides in one process, not in separate security sandboxes.

## Credential evidence model

An **`AuthorizationCredential`** represents the assertions that arrived together in one accepted credential, abstracting away whether their source was a JWT or another verifiable format. Each credential contains an ordered collection of `Claim` values and a `ClaimOrigin` describing their provenance. The origin records the trusted issuer and credential profile, intended audiences, and applicable subject, credential identifier, and issuance/validity metadata. A claim carries its own type and value **plus the same origin**, so it remains meaningful when retrieved independently of the containing credential.

```mermaid
flowchart LR
    Context["AuthorizationContext"] -->|"0..* credentials"| Credential["AuthorizationCredential"]
    Credential -->|"ordered claims"| Claim["Claim"]
    Credential -->|"origin"| Origin["ClaimOrigin"]
    Claim -->|"origin"| Origin
```

The two paths to `ClaimOrigin` serve different use cases. Consumers can search for a claim and retain its provenance without navigating back to a credential, while those that need to correlate several assertions can inspect the ordered claims of **one** `AuthorizationCredential`. This avoids a cyclic object graph, yet preserves the grouping needed for correlation. Credential construction also checks that every contained claim has an equal origin and defensively copies its claim list, so repeated claim types and ordering are preserved without allowing a mixed-origin collection.

Origin equality is a provenance comparison, **not proof that two claims came from the same physical credential**. For example, independently issued tokens may share all recorded origin metadata when their optional credential identifiers are absent. Correlation that depends on claims arriving together must therefore use one credential's claim collection, rather than joining matches from independent credentials merely because their origin values agree.

The `AuthorizationContext` provides both forms of access. Its `credentials()` view retains the individual credential groups in provider order; `credentialsFrom(...)` narrows them by origin or by issuer and profile, and `findCredential(...)` selects a uniquely identified credential within an issuer/profile when a credential ID is available. Claim-oriented `find(...)` queries, by contrast, return matching claims with their origins intact. In neither case does selecting evidence imply permission: that interpretation belongs to a semantic or resource-owning context.

Consider an IAM access token whose `sub` identifies a user by canonical UUID and whose `sid` identifies the login session. Once verified, the IAM provider represents it as a credential with the configured IAM issuer, access-token profile, audience, and validity metadata in its origin, alongside the subject and session claims. The identity service can interpret that evidence without knowing the original JWT representation, while the session identifier remains a binding reference rather than a permission.

### Publication and operation snapshots

Constructing a `Claim` or an `AuthorizationCredential` does not establish trust. The modulith treats registered infrastructure as trusted application code, but providers contribute restricted-construction `VerifiedJwtCredentialCandidate` proofs rather than constructible claim values. Source verification establishes each candidate independently; an absent optional source contributes nothing, while invalid supplied evidence fails admission.

The correlation coordinator collects the candidates, enforces mandatory primary binding and runs ordered domain validators against the immutable candidate set. The security-enabled composition requires this admission hook, which the dispatcher invokes after scoped configuration initialization and before entry-service resolution. Validators return typed acceptance or rejection; only the admission infrastructure translates an expected rejection into the internal exception used for recovery. Only a successful correlation publishes the complete `AuthorizationContext`; repeated queries preserve provider order without reverifying signatures or performing implicit authority lookups. The [distributed authorization architecture](distributed-authorization.md#evidence-admission-and-semantic-authorization) explains the multi-credential flow and Group consistency rules.

Consequently, collaborators within one operation observe the same evidence even if they execute in different physical transaction segments. A later or concurrent operation, on the other hand, receives its own providers and snapshot, keeping identity and claims isolated from other callers.

## JWT verification and credential binding

JWT is one possible source format for the evidence model. Its verification begins with a **credential profile** chosen by trusted application configuration, not by fields in the unverified token. A profile describes one accepted credential category within an issuing authority, such as IAM access tokens or Group attestations. The issuer and application-defined profile name together identify that category: the same issuer can issue tokens for several purposes without making them interchangeable. Each profile fixes the expected issuer, protected token type, audience, primary or subordinate role, maximum lifetime, permitted clock skew, and compact-token size budget; a separately configured signature service supplies the trusted keys and algorithm.

The **profile name is not transmitted in the JWT**. For example, the application may identify a primary profile as `(https://iam.sharewise.test, iam-access)`, while the token carries `iss` and `aud` claims in its signed payload and `typ` (such as `sw-iam-access+jwt`) in its protected JOSE header. Only after the token satisfies that configured profile does its name become `ClaimOrigin.profile()` in the accepted evidence. Similarly, the primary/subordinate classification and the set of primary profiles trusted by a subordinate are local verification policy, not claims a token can assign to itself.

Verification has two complementary stages. The signature service checks the protected JOSE header and cryptographic signature against the configured keys; the credential validator then checks the typed JWT fields, issuer, audience, token type, timestamps, validity window, and profile-specific identity/session information. A successfully parsed JWT is not accepted evidence unless both stages succeed. In particular, fields supplied by a token cannot select a different issuer, profile, algorithm, or key source to bypass that configuration.

The configured signing strategy uses **ES256 with P-256 elliptic-curve keys**. Locally configured verification keys can overlap during rotation, while removing a key withdraws trust in signatures made with it; embedded token keys and token-supplied key URLs do not add trust anchors. Because the codec depends on an algorithm-independent signature service, its credential and binding rules remain separate from the signing mechanics. The validator uses an injected clock and bounded skew, and failure paths do not disclose credential or key material. The codec enforces a per-profile compact-token limit on both issuance and verification. The IAM access-token profile is additionally bounded to 4 KiB for HTTP transport, leaving room for other request headers within typical proxy and server header budgets; other token profiles may use larger limits where their ingress permits them.

For primary IAM credentials, the verified subject (`sub`) is a canonical user UUID and the `sid` claim identifies the associated login session. Together with the token's issuer, audience, type, identifier, and validity window, these values establish *which principal and session the credential describes*. They are not themselves a statement about Group privileges or the current eligibility of an account in persistent storage.

A subordinate credential introduces an additional trust dependency: independent source verification must be followed by correlation with a verified primary. The correlation coordinator enforces the subordinate profile's accepted issuer-qualified primary profiles, matching subject, `principal_iss` and `principal_sid` before evidence publication. The [distributed authorization trust model](distributed-authorization.md#authority-and-trust) defines the binding and resource-specific interpretation.

## Opaque application tokens

IAM refresh and Group invitations share the generation, parsing and verifier comparison mechanism in `shared::security`. An opaque application token contains a canonical lowercase UUID selector, a dot and 32 cryptographically random secret bytes encoded as canonical unpadded Base64URL. IAM allocates its non-secret UUIDv7 selector with `shared::identifiers`; Group invitations obtain theirs alongside the required database wall-clock observation. The caller persists the SHA-256 verifier of the decoded bytes, never the bearer itself. `ApplicationTokenGenerator` returns the generated bearer and a defensive copy of the verifier; the owning operation releases the bearer only after its corresponding transaction commits. `ApplicationTokenParser` rejects noncanonical encodings and returns an `ApplicationToken` containing the selector and verifier, not the plaintext secret. Matching requires selector equality and constant-time comparison of fixed-length verifiers. Token types redact their string representations.

The shared mechanism has no credential-store or lifecycle authority. IAM and Group resolve selectors in their respective stores and independently decide validity, rotation, expiration, revocation and allowed effects. An invitation token is a capability to request organizational membership, not a primary authentication credential or an attestation. It cannot establish `IdentityContext` or authorize Finance operations. See the [security design](../stack/security.md#group-invitations) for its admission and disclosure boundaries.

## From inbound request to operation identity

An HTTP request and an application operation have different lifetimes. The application-wide `/api/**` security chain composes IAM primary bearer verification and generic supplementary ingress. Verified candidates remain in request-local state until typed input contributors transfer them into the operation scope. Missing optional credentials remain absent; invalid supplied credentials are rejected rather than silently treated as anonymous.

```mermaid
flowchart LR
    Request["HTTP request"] --> Verify{"Primary and supplementary source verification"}
    Verify -->|"invalid"| Reject["Reject before dispatch"]
    Verify -->|"verified or absent"| Inputs["Request-side contributors"]
    Inputs --> Dispatch["Dispatch and initialize operation scope"]
    Dispatch --> Evidence["Correlate candidates and publish AuthorizationContext"]
    Evidence --> Identity["IdentityContext and application operation"]
```

Credential expiration is checked at **external admission**: every new HTTP request or independently initiated workflow that presents a JWT verifies it against its trusted profile, even if the same token was accepted previously. Ingress does not cache raw JWTs, verification decisions, or `VerifiedJwtCredentialCandidate` instances as reusable authentication for later, independent admissions. Once a workflow is admitted, however, its immutable evidence may be carried through subsequent operations **within that same workflow** without repeating JWT validation or failing merely because the token expires during execution. Trusted non-HTTP adapters own this distinction between a continuation and a new admission and must keep any retained proof within the admitted workflow's lifetime. Subordinate credentials are independently verified when admitted, but binding them to the admitted primary does not repeat the primary's expiration check. Authorization of scheduled or delayed work, including any additional freshness or revocation requirements, belongs to the owning business logic rather than to implicit JWT checks at operation-scope boundaries.

The request-side `OperationIngressDispatcher` composes `OperationInputContributor` services from the outer Spring request scope. Each contributor registers its own typed input with the core dispatcher; IAM contributes the previously verified primary candidate when one exists; the supplementary contributor transfers its independently verified candidates. This makes the boundary extensible without requiring controllers to enumerate all sources of operation state, while the separate operation scope keeps request-owned objects out of its bean graph.

Once input registration completes, the dispatcher activates the operation scope and runs its ordered configuration initializers. IAM and supplementary providers read finalized operation-local inputs. The generic `OperationAdmission` hook resolves the correlated evidence before constructing the entry service; semantic contexts consume that evidence through normal DI. The [DI architecture](dependency-injection.md#pre-dispatch-inputs-and-configuration-initialization) defines initialization and failure rules.

The same scope boundary also serves non-HTTP callers. Such adapters supply explicitly verified evidence, or omit optional identity inputs, through their own outer context; they neither fabricate an HTTP request nor inherit the identity of an unrelated operation. In particular, a user identifier recorded in a past event is historical event data rather than authentication of the event's current consumer.

### Semantic identity and authorization

`IdentityContext` interprets the evidence snapshot by selecting the credential matching the configured primary IAM issuer and profile. From that credential it derives canonical user and session UUIDs, rejecting malformed session claims or multiple candidate identities rather than choosing arbitrarily. Its public API exposes the verified `userId()` and `sessionId()` together, with required-value accessors for authenticated operations. Both identifiers originate from the same primary credential; the session UUID identifies a login session but is not a credential or proof of its current database eligibility. Consumers do not need to inspect raw claims to determine the operation's caller or session.

When no credential is present, identity is anonymous and the owning application service decides whether that is acceptable. By contrast, an evidence snapshot containing credentials but no valid primary IAM credential, or containing ambiguous primary identity, cannot be interpreted as a legitimate anonymous operation. This distinction protects the domain-facing identity contract from becoming a fallback for rejected or unrelated evidence.

Identity and evidence remain stable throughout one application operation, even when its work spans several sequential [transaction segments](transactions.md). Because they belong to the operation scope rather than to a database connection, HTTP request attribute, or process-global security context, concurrent operations can use the same Spring singletons without sharing credential state.

### Synchronous authority verification

Credential admission and current IAM eligibility answer different questions. `IdentityContext` identifies the caller from evidence accepted for the operation; `IdentityPort` synchronously verifies that same caller against IAM's authoritative account and session state. Application services can request a fresh decision for the admitted caller without supplying another identity, repeating credential verification or accessing IAM's persistence.

IAM confirms that the account exists and is enabled and that the admitted session belongs to it and is active: the session has been created, has not been revoked and has reached neither its idle nor its absolute expiration deadline. Login lockout restricts password authentication rather than invalidating existing sessions. Verification is read-only and does not renew the session.

A successful verification returns the checked user and session identifiers together with the evaluation instant. `INELIGIBLE` means IAM denied eligibility; `UNAVAILABLE` means a reliable decision could not be obtained. Anonymous callers are rejected, and unexpected errors or transaction-completion failures propagate. Consumers requiring fresh verification fail closed unless it succeeds. IAM completes its own read transaction before returning a result, following the [transaction boundaries](transactions.md#architectural-boundaries) for synchronous authority calls.

The client library defines the port; the modulith selects the local authority implementation at composition time. Remote implementations are a later extraction step, not a fallback selected by application services. Group Management provides the corresponding `GroupAuthorizationPort` for current membership and role; see [issuance and freshness](distributed-authorization.md#issuance-and-freshness).

The decision establishes **call-time domain validity**, not a new credential admission or a guarantee of continuing eligibility. IAM evaluates session deadlines after reading account and session state, so a delayed read cannot extend temporal validity. Account or session state can change after the read. The resource-owning context remains responsible for authorizing its own operation.

## Failure and enforcement boundaries

The boundaries above also determine where failures are handled. Invalid HTTP bearer credentials are rejected with `401` and a Bearer challenge before dispatch, while missing mandatory verifier configuration prevents API ingress with `503`. Within an operation, a provider failure prevents publication of the evidence snapshot, and identity selection rejects missing or conflicting primary evidence except in an explicitly anonymous operation. A service that requires authentication uses `requireUserId()` to reject the otherwise valid absence of a principal.

Successful credential verification is only the first step toward a domain authorization decision. The bearer filter authenticates evidence and the operation context makes it available; neither replaces resource-owned policy checks or authoritative business-state validation. This separation keeps the meaning of a credential tied to its source and the meaning of permission tied to the resource on which an operation acts.
