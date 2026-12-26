# P9.1c production - Autonomous workflow

**Status:** authorized. **Specification:** [specification.md](specification.md). **Plan:** [plan.md](plan.md).

The human approved autonomous implementation of Stage A on 2026-12-24, stopping at the plan's human gates. H1 accepted A4, recorded remaining T04–T07 evidence for B2/H2, and provided the nested infrastructure checkout at `deploy/.infra/sharewise-infra`. Stage B was authorized through H2. On 2026-12-26 the maintainer reported successful local GitOps rehearsal and authorized source-only Compose retirement before the deferred native university rollout. Autonomous work is extended to C2 (after H2 evidence reconciliation and revised H3 authorization) and G (after H4 acceptance); stop for H4/H5 human gates and any missing prerequisite. This file records the delegated scope; it does not replace the specification or the AI development workflow.

## Baseline and publication

- Task branch: `task/p9.1c-prod-k3s`
- Source baseline at H0: `1560fc6c` on top of `main` with P9.2b1/b4 merged (`9016e586`)
- Git author: `frederik-hoeft <frhoeft@ext.teachx.ai>`
- Isolated workspace: the agent **commits locally and does not push**. The human publishes at H0/H1/H2/H3/H4/H5. Autonomous phases continue after local commits without waiting for a remote push.
- Local Maven workers: `testParallelism = 24` in `.agents/local.toml`

## Delegated phases

Authorized without routine intermediate human approval, each with the plan's two independent adversarial reviews, focused tests, self-review and a local commit:

1. H0 documentation (this commit)
2. A1 complete Kubernetes release set (backend + static frontend)
3. A2 production-shaped workloads
4. A3 isolated staging k3d (initial experiment)
5. A4 targeted scope correction (complete)
6. B1 transfer workload ownership into the nested infrastructure checkout
7. B2 Flux bootstrap and reviewed staging promotion
8. B3 local staging infrastructure branch selection (pre-H2 amendment)
9. H2 evidence reconciliation and revised H3 source-only retirement authorization
10. C2 retire application Compose from active source, CI and tooling; stop at H4
11. G reconcile steady-state documentation and cross-task contracts after H4 acceptance; stop at H5

Stop and wait for the human at:

| Gate | Why |
| --- | --- |
| H1 | Complete. Nested infra checkout provided; T04–T07 remain B2/H2. |
| H2 | Maintainer reports successful live rehearsal; reconcile actual release/infra revisions and T01–T09 evidence, including outstanding local T04–T07. Stop for missing evidence or a required maintainer decision; do not require university access. |
| Material defect or contract change | Revised specification/plan required |
| H3 | Source-only retirement authorized in the scope amendment after H2; no university host/production action. |
| H4 | Human accepts aggregate platform implementation and actual checks before G. |
| H5 | Human accepts final independently reviewed compatible application/infra revisions and authorizes merge; P9.1c university rollout stays open. |

H0 does not rerun product Maven suites. The unchanged-baseline full suite runs before A1 implementation. This H2 scope-revision documentation patch likewise does not rerun product builds. Apply the autonomous-review skill and full applicable gate suites to the remaining implementation; do not treat a prior pass as evidence for C2. The separate P9.1c university rollout (original C1/operational H3) is not in this autonomous slice.

## Forbidden actions

The agent does not create Cloudflare DNS or tunnels, create the infrastructure GitLab repository, access production credentials, mutate either university VM, delete old Compose volumes/configuration/credentials or historical release artifacts, or `git push`. Removing versioned obsolete application Compose artifacts does not authorize actions on the running host. Native production setup and cutover need separate human authorization.

## Reviewers

At every implementation checkpoint, two independent read-only subagents review the same candidate against the specification and plan. Do not share the implementer's self-review with them before they return findings. Substantive fixes require both to re-review the resulting candidate.
