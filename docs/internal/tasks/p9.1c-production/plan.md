# P9.1c production - Implementation plan

**Status:** approved, with H1 scope revision. **Contract:** [Specification](specification.md). **Workflow:** [Autonomous workflow](workflow.md); [AI development workflow](../../../development/ai-development-workflow.md). Stage A's initial experiment is complete; A4 is the targeted H1 correction before the infrastructure handoff. **Planning baseline:** `main` including merged P9.2b1/b4 (`9016e586`); H1 candidate `32308673695fd7bd87a9d048fb1233dad4fe8bce` on `task/p9.1c-prod-k3s`. The agent commits locally and does not push; the human publishes at review gates.

This plan specifies the intent, integration boundaries, evidence and stop conditions of each increment. It deliberately does not prescribe a line-by-line implementation. Use the Twin Peaks Model where the specification leaves a mechanism open; investigate real behavior, choose the simplest reliable architecture that satisfies the contract, and refine the requirements with the maintainer when evidence invalidates an assumption. Do not interpret autonomy as permission to change the architecture, skip verification or expand scope silently.

## Working method and mandatory reviews

Before implementation, onboard to the actual starting revision, read `AGENTS.md`, the affected architecture/stack/development documents, the [P9 foundation](../../integration/phase-9-foundation.md), both P9.1c specifications, the existing release and deployment contracts, and the accepted P9.2b1/b4 specification/implementation if integrated. Follow the [local development workflow](../../../development/chatgpt-development-workflow.md) for patches where appropriate. Validate the unchanged baseline using the available environment and record failures separately from regressions; agree local Maven `testParallelism` through the gitignored agent configuration before any full-suite gate. This documentation commit does not require rerunning product builds.

**Engineering quality is mandatory, not a final cleanup pass.** At the start of every implementation phase, manually read the complete [engineering-quality](../../../../.agents/skills/engineering-quality/SKILL.md) and [autonomous-review](../../../../.agents/skills/autonomous-review/SKILL.md) skills, plus [documentation](../../../../.agents/skills/documentation/SKILL.md) when writing docs. Use the [engineering review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md) for self-review. Trace existing callers and ownership beyond the phase's changed files, including the other deployment profile, CI, release consumers, future PKI/service integration, and tests. Consolidate existing sound mechanisms; refactor cohesive weaknesses if justified. Do not duplicate lifecycle logic in another launcher, keep two authoritative manifest trees, introduce speculative abstractions, or preserve orphaned code for a superseded deployment path.

At every phase checkpoint:

1. Record the intent, exact starting revision(s) and affected contracts. Implement a coherent, focused increment and the corresponding tests. Run focused applicable checks and self-review the complete phase diff and its integration into the system; correct findings and re-verify.
2. Freeze an identified review candidate. **Delegate two separate adversarial code reviews to two independent subagents**, each with read-only access to the same candidate and its relevant baseline(s), both repositories where applicable, the authoritative requirements and sufficient tool access to traverse the whole system. They must not edit code, create commits, post comments or mutate deployment state. Permit read-only inspection and safe verification as appropriate. Do not share either agent's analysis, findings or the implementer's self-review conclusions before their independent reviews are returned.
3. Give each independent reviewer a neutral prompt of the following form. Supply actual revisions/diff boundaries, repo paths and concise phase intent, not a list of suspected faults, assertions that the implementation is correct, desired outcomes or a narrow checklist. The reviewers choose their own lines of inquiry and may inspect unchanged code, other phases, consumers and tests. The engineering-quality skill and relevant agent/development instructions apply to reviewers as well.

```text
Context: You are an independent reviewer, not the implementing agent.
Read AGENTS.md and the applicable repository-local skills, particularly
engineering-quality and its review checklist. You have read-only access
to <repositories, paths, baseline and candidate revisions, and available
inspection/verification tools>. Do not edit files or mutate repositories
or deployments. Report concrete findings and supporting evidence; do not
assume passing tests establish correctness.

Perform a careful, adversarial review of <identified change set> based on
<specification, plan, applicable shared contracts> and on how well the
changes integrate into the existing system. Your goal is to find
architectural, maintainability, security, test quality, and implementation
issues, as well as to falsify the implementation against its contract.

Intent: <concise, neutral description of the phase's purpose>.
```

4. Assess both reviews independently, deduplicate findings, fix valid issues, run relevant regression checks and have the reviewers re-review the updated candidate (with the whole change still in scope, not merely verify selected resolved findings). Substantive changes require renewed independent review of the resulting candidate by both reviewers. Record both reviewers' findings, severity, disposition, evidence and unresolved risks, including disagreements and any justified non-fixes. Do not close a phase with an unresolved substantive defect; escalate material design changes or genuinely disputed correctness decisions to the maintainer. If two independent subagents are unavailable, stop and request a review arrangement; one reviewer or self-review twice does not meet the requirement.
5. Produce a focused commit and update this plan/phase record with actual outcomes. If patch-based, publish a verified incremental patch and predecessor/resulting Git tree identities before advancing, following the [recovery contract](../../../development/chatgpt-development-workflow.md#autonomous-patch-exchange-and-recovery). Where the infrastructure repo is introduced, use separate reviewable commits and patches per repository and record the precise compatible pair and integration order. Never embed a nested Git repository in an application patch or claim a cross-repository atomic commit.

Every implementation phase below (including cleanup and documentation reconciliation) requires this cycle. It supplements the maintainer's gates, final independent MR review and acceptance; it does not replace them. Autonomous execution, if expressly authorized, may progress through ordinary checkpoints without additional routine human approvals. The default remains human-gated. Pause for external integration evidence and whenever an unsatisfied prerequisite blocks dependent work. Do not create real GitLab/Cloudflare resources, access production credentials, mutate the university host, or remove old data without the relevant maintainer authorization. Review and verify any production-facing bootstrap/cutover change with both independent reviewers before the authorized operator runs it on the real host, and incorporate live evidence before closing the phase.

## H0 - Architecture, plan and implementation baseline

- [x] Human approved the specification and this plan on 2026-12-24, including the P9.0 hostname and cookie residual, and autonomous execution through Stage A, stopping at H1. Isolated-workspace exception: commit locally; the human pushes at review gates; autonomous phases continue after local commits. Stage B and C wait for later human gates.
- [x] P9.2b1/b4 is merged on `main` (`9016e586`). Reuse cert-manager and the PEM mount contract; do not rebuild signing or CA mechanisms. Deploy contract tests passed on the H0 baseline (`1560fc6c`): 303 tests, 7 skipped (Nginx absent locally). Full Maven/frontend suites run before A1, not for this documentation commit.
- [x] Original H0 canonical origins (staging choice superseded at H1): production `https://sharewise.hoeft.foo` (tunnel or SSH/hosts); staging defaults to localhost on the Docker host; optional later staging overlay `https://sharewise-staging.hoeft.foo`. Parent `hoeft.foo` is maintainer-controlled. Distinct hostnames have distinct cookie jars; all localhost profiles share one jar (separate browser profile). DNS names and tunnels are not created yet; GitLab infra repo location remains an H1 operator prerequisite. Application-owned CI roles are backend `production` and frontend `static` with `target` on each descriptor image. Maintainer (2026-12-24): no dual Compose exact-set parser; Compose is retired on this branch. PostgreSQL is not a CI role; A2 pins official `postgres:18-trixie` and mounts the init script. `iam-key-init` stays Compose-only until C2.

## Stage A - Production-shaped local deployment, without Flux

Use the repository's existing k3d stack and shared manifests as the starting point. Do not begin with a duplicated infrastructure repo, Flux or new service topology. A1–A3 describe the initial deployment experiment; retain their implementation/evidence records as history. Where their requirements conflict with A4 or the revised specification (in particular localhost staging, alternate SUTs and staging-specific automation), A4 supersedes them. H1 does not require repeating the original temporary staging test matrix.

### Phase A1 - Complete Kubernetes release set

**Intent:** Make CI produce a complete, validated and deployable set of **application-owned** images for the Kubernetes modulith: backend (`--target production`) and frontend (`--target static`). One in-tree descriptor schema: each image has `ref` and `target`. Refuse missing, extra or `runtime` targets. Do not keep a second exact-set parser for Compose; this branch retires Compose and the frozen university host is not a consumer of new descriptors. PostgreSQL and `iam-key-init` are **not** CI roles. Pin Kaniko `--target` rather than relying on Dockerfile last-stage defaults. Verify all consumers and retire obsolete assumptions rather than weakening checks to make the pipeline green.

**Integration responsibility:** Trace CI jobs, build contexts/Dockerfiles, registry preflight and promotion, release descriptor creation/validation, existing image-list consumers, image-level smoke and backend/frontend build gates. Avoid creating a parallel role inventory that can silently diverge. Retain the former runtime only as long as needed for the explicit transition; don't add support for upgrading it.

**Gate (P91CP-T01):** Focused daemon-free negative/positive registry/release tests and applicable packaging checks; a protected GitLab preview run must produce a complete descriptor with observed remote digests/config and same source revision. If the agent cannot publish/observe a real preview, publish the reviewed prerequisite patch and stop for the maintainer before the first live staging deployment against that release. A fake-registry pass does not authorize promotion.

Suggested commit: `P9.1c-A1: Publish a complete Kubernetes release set`

### Phase A2 - Shared workload and persistent-state contract

**Intent:** Turn the production overlay into a real deployable configuration. Keep a single workload graph and production-shaped environment configuration that will move to the infra repo without being rewritten for Flux. Use a single-instance PostgreSQL StatefulSet with safe storage continuity/cutover. Pin official `postgres:18-trixie` by digest and mount `10-create-roles.sh` as a ConfigMap; stop building `deploy/postgres/Dockerfile` for cluster workloads (Compose may keep that image until C2). Preserve application role, migration, readiness, route and credential requirements. Use actual released digest references in staging and leave developer working-tree image delivery working. Integrate the accepted cert-manager/PKI work; make ingress TLS and network isolation real, keep private services private, and refine bootstrap/secret management pragmatically. Existing manual key/secret bootstrap must not silently regenerate material for established state.

**Integration responsibility:** Align the workload changes with `deploy/k3d/`, local/disposable deployments, static render assertions and the current application production settings, including PKIX size budgets and future b5 transport boundary. Consider complete lifecycle behavior, not only creation of a fresh stack. Preserve the existing direct ingress contract. Stage A must not require Flux or Cloudflare merely to run the application.

**Gate (P91CP-T02/T04/T06/T07, relevant T03):** Render each profile with meaningful parity assertions and negative configuration tests; prove target/ownership isolation, safe persistence transition, initialization/recovery and actual host/route/certificate behavior in a real disposable/staging cluster once available. Confirm intentional handling of retained local PVCs before any destructive transition. Do not mark issuance alone as effective renewal. An unavailable live cluster is reported and addressed at the next explicit live acceptance gate, not treated as passing.

Suggested commit: `P9.1c-A2: Establish production-shaped Kubernetes workloads`

### Phase A3 - Staging lifecycle, direct acceptance and optional tunnel

**Intent:** Establish the isolated staging k3d lifecycle from the Dev Container using the same production-shaped workload declarations and released images. Reuse shared launch/runtime validation and smoke/benchmark workload logic, keep cluster/checkout selection explicit, and support the direct verified ingress independently of Cloudflare. Add the optional cloudflared deployment and documented external Access/DNS prerequisites, with verified origin TLS and independent environment identity. Install pinned clients/controllers through an explicit bootstrap path; do not download mutable tools implicitly during a routine deployment. Test the actual issued/renewed credentials and TLS connection, not just manifest contents.

**Integration responsibility:** Preserve developer and disposable isolation, image origin, alternate-SUT selection, report truthfulness and scoped teardown. Keep real application smoke assertions and private fixture coverage; use direct ingress for core acceptance and benchmark; test the external route independently. A missing optional connector must not hold core application readiness hostage. Hostname and parent-domain cookie trust are already accepted at P9.0; A3 records host egress and Access requirements only. Never use production keys or tunnel identity in a staging fixture.

**Gate (P91CP-T02–T07):** Full applicable deployment-contract checks; on real Docker/k3d, exercise the current developer workflow and disposable smoke plus named benchmark against appropriate revisions, actual release-pinned staging smoke/browser, direct HTTPS and restricted paths, persistent-state/restart and certificate renewal. With maintainer-provided staging tunnel/Access configuration, verify real authorized and unauthorized requests plus invalid origin trust; verify application continues via direct ingress with the connector absent. Document any missing external prerequisite and obtain acceptance of a bounded deferral before proceeding, without waiving direct-path and certificate evidence.

Suggested commit: `P9.1c-A3: Rehearse the released topology in local staging`

### Phase A4 - Simplify the accepted staging experiment before handoff

**Intent:** Reduce the Stage A implementation to the topology and tooling that will survive the infra/Flux transition (specification D1–D5). The real CI-built release already came up and passed human smoke testing through Access. Delete staging-specific application tests/benchmark hooks, descriptor/provenance and host-pull machinery, token/config generation and deployment lifecycle duplication rather than polishing them. Keep only the thin named-staging cluster lifecycle and explicit bootstrap interface; use a documented manual Kustomize apply and standard diagnostic commands until B2. Prefer deleting obsolete options and tests to inventing more abstractions. Keep the CI release gate and existing developer/disposable application coverage intact.

**Integration responsibility:** Trace all callers, scripts, configuration, CI, tests and active documentation. Consolidate common release manifests and environment deltas; keep a single canonical staging origin independent of the declarative optional cloudflared Deployment. Use dashboard-managed routes, native Secret references, explicit Access validation and verified origin TLS. Prepare the same SOPS/age Secret contract that Flux will consume, using standard tools without adding Flux yet. Ensure startup config changes cause native workload rollout; keep persistent identities and the accepted PKI intact. Use minimal foreground deletion/wait or explicit disposable reset for the one-time PostgreSQL transition. Remove alternate application checkout selection across the runner and benchmark, retain same-checkout disposable isolation and report provenance; compatible infra checkout integration belongs in B1. Stop defending unsupported behaviors with test matrices or brittle source-text assertions; keep behavioral regression tests for retained contracts. Do not weaken real isolation, TLS or authorization to simplify tooling.

**Gate (P91CP-T02–T07, scoped to this correction):** Require both independent adversarial reviews of the whole change as defined above. Run focused render, configuration/rollout and affected tooling tests, the existing developer/disposable smoke and a named benchmark; check that the retained CI release contract has not regressed. Rehearse the simplified production-shaped staging deploy from the already validated digest pair, using explicit standard bootstrap and the new declarative shape; verify direct canonical-origin access and optional authorized Cloudflare access through ordinary diagnostics and targeted manual acceptance. Demonstrate that enabling/disabling the connector leaves the host path and app config unaffected. Record actual observed evidence and any external prerequisites. No custom staging acceptance runner, migration preservation framework, foreign-kubeconfig adversarial matrix or duplicate full application suite. Keep any still-outstanding actual TLS/Access negative cases, effective certificate renewal and retained-state/network-policy checks explicit for B2/H2 (and native-host checks for C1), rather than expanding the temporary manual path to automate them. Record the scope and human acceptance of deferred evidence before handoff; do not defer a material known security or persistence defect.

Suggested commit: `P9.1c-A4: Simplify production-shaped staging before GitOps`

### H1 - Manual staging acceptance and infra-repo handoff prerequisite

- [x] Maintainer reports the CI-built staging deployment came up and passed manual smoke testing through Cloudflare Access. This establishes Stage A's initial functional/topology objective; it is not evidence that every negative test, renewal and isolation scenario passed.
- [x] Maintainer accepts A4's simplified end state and focused evidence, both independent review records and any explicitly bounded remaining B2/H2 security/operational verification. Resolve material security, persistence or ingress defects before GitOps handoff. Do not demand production-grade manual reconciliation from Stage A.
- [x] Obtain the actual protected GitLab infrastructure repository (created by an authorized operator), target branch/path and bootstrap access arrangement. Confirm the proposed gitignored nested checkout path. Publish reviewed Stage A state; do not create or push to a guessed repository or embed credentials in a patch. Nested checkout: `deploy/.infra/sharewise-infra` (`git@gitlab.gwdg.de:min-favs/infrastructure.git`). T04–T07 negatives remain B2/H2.

## Stage B - Infrastructure repository and local Flux GitOps

### Phase B1 - Transfer workload ownership and integrate the nested checkout

**Intent:** Move the accepted shared manifests, environment overlays and relevant infrastructure tests into the dedicated repository with one authoritative source of desired state. Establish separate cluster paths and explicitly selected, gitignored nested checkout integration for developer tooling, preserving local uncommitted iteration. Reconcile app-owned CI/deployment-contract/fixture/benchmark responsibilities against that new boundary. Do not twin-maintain manifests, implicitly pull/rebase the user's checkout, or quietly render incompatible versions.

**Integration responsibility:** Deliver the compatible infra addition and source removal/consumer changes in coordinated reviewable commits. The new infra revision must be reachable and accepted before dependent app changes assume it exists; separately record application and infrastructure revision/dirty state. Test meaningful manifest transformation and same-application-checkout developer/disposable workflows, including missing infra inputs, and ensure the nested checkout is excluded from build contexts. Keep relevant tests in the correct repo and verify both CI contracts; avoid requiring the application pipeline to have infra write/cluster privileges. Compare the common workload topology to Stage A, not just matching resource counts. Do not reintroduce alternate SUT selection or a staging script that generates overlays.

**Gate (P91CP-T03/T08):** Demonstrate developer and disposable workflows using the nested checkout on a compatible revision, explicit failure on bad input and no overwritten local changes; review the paired diffs and confirm the staged transfer does not remove live resource ownership or leave divergent static manifest copies. Actual infra repository integration is a human prerequisite where the agent cannot perform it.

Suggested commits: `P9.1c-B1: Establish authoritative ShareWise infrastructure tree` (infra); `P9.1c-B1: Consume the infra checkout from local tooling` (app).

### Phase B2 - Flux bootstrap and reviewed release promotion

**Intent:** Establish pull-based local staging reconciliation using the transferred desired state and real GitLab repository. Provision pinned Flux components with environment-local, least-privilege Git and registry access, separate from bootstrap authority. Use native Flux SOPS/age decryption of environment-specific encrypted Secrets and declarative dependencies; remove temporary manual workload application tooling/procedures from the supported staging workflow after ownership transfer. Protect persistent resources, root trust and credentials from unintended pruning/recreation. A manually reviewed change promotes the validated full release set and relevant topology; make readiness, image/commit observation, drift and failed rollout recovery straightforward with ordinary Flux/Kubernetes tools. Keep promotion manual and test compatible reverts without claiming database rollback. No custom reconciliation software.

**Integration responsibility:** Ensure the staging profile mirrors what production will consume, without two active reconcilers. Explicitly adopt the manually applied staging resources or bootstrap fresh isolated staging with permission; preserve established data/trust when retaining state. Trace Job/ConfigMap/Secret update and immutable resource behavior, availability during interrupted rollout, audit/diagnostics and token expiry. Coordinate certificate renewal with P9.2b4/b5 and leave hooks for P9.3 broker readiness without implementing broker logic.

**Gate (P91CP-T04–T09):** Run real staging Flux reconciliation from a reviewed Git revision through a successful release or startup configuration change, then a controlled failed revision and compatible recovery; demonstrate actual drift correction, controller restart, unchanged state/pruning protection, native secret decryption and observed release digests. Close outstanding A-stage evidence through the actual Flux-managed topology: effective certificate renewal, negative CA/name and unauthorized Access cases (including connector evidence enforcement), isolation and retained-state checks. Verify that app CI lacks infrastructure modification authority and ordinary Flux needs only read access. Record exact infra commits and app releases. If GitLab/Flux access or live evidence is absent, stop at this external integration gate and supply the reviewed commits and actionable verification instructions.

Suggested commit: `P9.1c-B2: Manage staging with Flux and reviewed release promotion`

### H2 - GitOps staging acceptance

- [ ] Maintainer verifies both repositories at the recorded revisions, reviews both independent-review records, and accepts actual Flux staging rollout, recovery, persisted state and existing developer smoke. Close outstanding H1 security/operational scenarios (T04–T07) against the reconciled topology; positive manual smoke alone does not close them. Confirm production promotion input, host prerequisites, credentials and cutover time; approve bounded remedies for any unaccepted DNS, certificate or host risk before enabling the university route.
- [ ] Confirm scope of the old Compose installation's retention and any optional offline data export/import. No upgrade of old credentials or preservation of test data is a prerequisite. Do not proceed to live host changes without explicit approval.

## Stage C - Native university K3s and Compose retirement

### Phase C1 - Reproduce and accept production topology

**Intent:** Prepare the minimal native K3s bootstrap and production overlay/cluster path from accepted staging configuration. Use the same tested versions, application image set, trust and reconciliation contracts, with host-specific binding, resource and environment-local secret settings. Validate native host feasibility and the approved two access paths rather than assuming k3d proves them. Establish a fresh authoritative environment, coordinated with stopping/fencing the old ingress/writer; keep old assets intact until explicitly disposed of.

**Integration responsibility:** Prevent host port and firewall conflicts, unintended API/database exposure, competing writers, accidental staging-to-production credential reuse and uncontrolled root regeneration. Measure actual host/controller overhead, idle and workload budget and deployment peaks using existing metrics and named benchmark where feasible without affecting another workload or live dataset. Keep benchmarks isolated and comparable; do not substitute local results for host feasibility or assert distributed scalability. Document diagnosis and compatible rollout/rollback/restart procedures and any limitations.

**Gate (P91CP-T04/T05/T06/T07/T10):** Authorized operator bootstraps the actual native host; verify GitLab/registry egress, readiness and image lineage, direct canonical-origin access, external Access/tunnel if configured, real application smoke and browser acceptance, effective certificate renewal and restart/state retention, expected isolation and measured resource budget. If blocked, record observed evidence and return to P9.0 for the bounded decision; do not implement a competing platform. Developer-only or mocked success does not close P9.1c production.

Suggested commit: `P9.1c-C1: Bootstrap the university K3s deployment from GitOps`

### H3 - Production cutover and authorization to retire Compose

- [ ] Human accepts actual university K3s feasibility, production operational/security evidence, and GitOps rollout of the agreed modulith release. Record external tunnel acceptance or explicit host-only deferral, and the decision about old test data/credentials. Confirm the new environment is authoritative and the old one is stopped/fenced.
- [ ] Human authorizes removal of obsolete application Compose implementation from active source. Physical deletion of old host volumes or credentials is separate and requires explicit authorization. Do not perform destructive host cleanup from the development agent as part of this source change.

### Phase C2 - Remove superseded deployment paths

**Intent:** Complete the platform cutover at the source, CI and tooling boundaries. Remove obsolete application Compose configurations, former Nginx public-edge runtime, host scripts/rehearsal and stale cleanup/publication paths. Preserve existing static frontend serving and reusable configuration, bootstrap and image/registry checks. Retain meaningful behavior and safety assertions by moving or adapting them to supported Kubernetes paths; remove tests that only defend removed contracts. Remove stale callers, docs pointers, build targets and compatibility branches rather than leaving ambiguous dual support. Dev Container Compose/database tooling is not an application deployment target and stays supported.

**Integration responsibility:** Trace public commands, CI stages, Docker builds, deployment-contract tests, scripts, readmes and benchmark selection across all call sites. Ensure post-cutover tests actually exercise the supported runtime and no old helper is accidentally still required by developer launch or by PKIX provisioning. Do not rewrite unrelated historic accepted task records or remove useful historical Git provenance.

**Gate (P91CP-T01/T03/T11):** Applicable complete deployment, release/registry, source/tooling and image checks; rerun developer/disposable smoke, staged release reconciliation and relevant acceptance against the integrated revision. Capture known environment gaps and human disposition, not a false green gate. Maintain reviewable source changes; old production deployment teardown is an authorized operator action, not incidental script side effect.

Suggested commit: `P9.1c-C2: Retire the obsolete application Compose deployment`

### H4 - Aggregate implementation acceptance

- [ ] Inspect complete app and infra branch diffs against the approved spec and all cross-task contracts. Resolve both-reviewer findings and publish the aggregate reviewed evidence and compatible revision pair. Run the entire applicable suites per autonomous-review/development workflow at the configured worker count, including GitLab CI, deployment-contract tests, actual disposable smoke and manual operational/browser acceptance. Record which tests cannot run locally, who must run them and the actual outcome; human approval of a documented exception is required for any permitted final deviation.
- [ ] Human accepts implementation before steady-state documentation reconciliation. A live external test that remains required is not accepted merely because its implementation or staging counterpart passed.

## Phase G - Documentation reconciliation

**Intent:** Explain the supported steady-state developer, staging and production workflows in their natural documentation homes, using the documentation skill. Reconcile the deployment guide, development/ChatGPT workflow, benchmark/report provenance guide, CI/test documentation, architecture/stack and security sections, links, task backlog and shared P9 foundation. Keep authoritative infrastructure-repo bootstrap/promotion/diagnosis documentation with that repo and link from the app documentation; avoid duplicating changeable procedures. Describe actual accepted behavior, environment prerequisites and limits, direct and tunneled access, local trust, release and rollback/recovery, state reset and root replacement. Remove obsolete active application Compose instructions; historical approved plans remain historical. Coordinate P9.2b4/b5 and P9.4a/b remaining work rather than declaring them complete prematurely.

**Gate:** Existing two independent adversarial reviews of the reconciliation and its consistency with implementation, link/source checks, clean diff and relevant regression checks if behavior changed. Record actual acceptance evidence separately from planned scenarios.

Suggested commit: `P9.1c-G: Reconcile Kubernetes deployment documentation`

## H5 - Final independent review and merge authorization

- [ ] Obtain independent final MR review of the complete current application and infrastructure changes on the exact candidate revisions; phase reviews do not waive this gate. Resolve accepted findings, re-review/revalidate affected behavior, and ensure final docs match the verified state.
- [ ] Record the tested release digests, source/infra revisions, live gates, unresolved risks and accepted deferrals. Obtain explicit human authorization before marking P9.1c production complete and merging; coordinate the approved cross-repository merge order. P9.4a/b retain their work for the distributed topology.

## Phase record

Fill this table at each completed checkpoint. Retain the actual two independent reviews (findings and disposition, or a reference to their review records), self-review, verification commands/results and handoff revisions with the phase entry.

| Phase | Status | Review/evidence |
| --- | --- | --- |
| H0 | This commit | Two independent reviews: genuine pass (no P1/P2). Earlier P2s fixed: kube-apiserver vs Traefik on 16443; localhost cookie jar; descriptor `stage` with Compose exact-set refusal; official Postgres pin in A2; P9.0 residual in the foundation. Baseline deploy tests at `1560fc6c`: 303 ran, 7 skipped (Nginx absent). |
| A1 | This commit | Kaniko `--target production`/`static`; descriptor `{ref,target}`; Compose `check-compose`/`deploy.sh` refuse static frontend. Daemon-free: registry 28, descriptor 10, deploy 18 (11 skipped). Baseline before A1: Unit BUILD SUCCESS, IT 152, E2E 325, frontend 742. Two-reviewer: P1 Compose-consume fixed; remaining T01 live GitLab preview is the A3 gate. |
| A2 | This commit | StatefulSet retains `postgres-data`; official `postgres:18-trixie@sha256:5bf055c7…` + ConfigMap init; origin-only fixture NetworkPolicy; production origin `sharewise.hoeft.foo`; staging overlay `localhost:28447` with ingress Certificate. k3d tests 104 OK. Two-reviewer P1 (fixture deny) fixed. Live T02/T07 wait for a cluster; T01 preview still blocks A3. |
| A3 | This commit | Isolated `sharewise-staging-k3d` on `https://localhost:28447` (API `16444`, HTTP `18182`); T01 `0.1.1023-p91c-prod2` production/static digests via GitLab pull secret; cert-manager `sharewise-tls`; smoke: origin_checks, IAM CSRF, DB marker retained across postgres pod replace. Developer kubeconfig/cluster untouched (`0/1` stayed stopped). Two-reviewer P1s fixed: loopback publish guard; recovery names `staging-k3d.sh destroy --yes`. `--tunnel` refused (T05: JWT, DNS, Access, origin TLS). H1: infra repo; T06 leaf reissue; K3s `--secrets-encryption` on native host. |
| H1 scope revision | Maintainer direction | Real CI-published staging release with Cloudflare Access passed manual smoke (human report). Simplify before infra transfer; negative and operational evidence remains separate from that result. |
| A4 | This commit | One origin `https://sharewise-staging.hoeft.foo`; `staging-tunnel` and token/rewrite/smoke/host-pull gone; optional cloudflared is a Component + selector overlay (`TUNNEL_TOKEN`, `--metrics 0.0.0.0:2000`, origin CA pool). SOPS/age pins and per-env `.sops.yaml`; hashed `sharewise-origin` on local/staging/production; `--sut` removed. Live: overlay apply; health `200` via `--connect-to`; replacement connector Ready with origin TLS to Traefik; public origin HTTP 302 to Access; connector scaled to 0 left origin and direct health unchanged. Developer `k3d.sh up`; `test-k3d.sh`; short `hot-spread` `ok=true`. PR #68 follow-up: registry example drops `auth`; staging apply refuses established cluster without `postgres-data`; tests drop source-string/T01-digest coupling. Overlay consolidation deferred to B1. H1: infra repo; T04–T07 negatives/renewal at B2/H2. Agent does not push. |
| B1 | This commit | Infra `09c554fce6ceed83a5d8dfac778a25540407e026` (local; human publishes). App consumes gitignored `deploy/.infra/sharewise-infra` via `SHAREWISE_INFRA_CHECKOUT` or that default path; fail-closed on missing/invalid/ambiguous checkout; no fetch/rebase. `k3d.sh up` resolves the checkout before cluster/image mutation; status/down/destroy do not need it. Overlay topology, secret-example and postgres pin tests live in infra CI (checksum-pinned kubectl). App deploy tests 336 OK skipped=18; infra overlay tests 10 OK. Two-reviewer: P1s fixed (namespace path, production signer URIs, app CI without nested checkout, origin_plan isolation). Remaining T04–T07 and Flux at B2/H2. Agent does not push. |
| B2 | Pending | |
| C1 | Pending | |
| C2 | Pending | |
| G | Pending | |
