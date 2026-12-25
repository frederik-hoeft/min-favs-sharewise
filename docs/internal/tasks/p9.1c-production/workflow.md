# P9.1c production - Autonomous workflow

**Status:** authorized. **Specification:** [specification.md](specification.md). **Plan:** [plan.md](plan.md).

The human approved autonomous implementation of Stage A on 2026-12-24, stopping at the plan's human gates. H1 accepted A4, recorded remaining T04–T07 evidence for B2/H2, and provided the nested infrastructure checkout at `deploy/.infra/sharewise-infra`. Stage B is authorized through H2. This file records the delegated scope; it does not replace the specification or the AI development workflow.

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
8. B3 local staging infrastructure branch selection (pre-H2 amendment); stop at H2

Stop and wait for the human at:

| Gate | Why |
| --- | --- |
| H1 | Complete. Nested infra checkout provided; T04–T07 remain B2/H2. |
| H2 | Accept Flux staging rollout from a selected candidate branch, explicit switching, failure/recovery off protected `main`, persisted state and developer smoke; close outstanding T04–T07 against the reconciled topology. |
| Material defect or contract change | Revised specification/plan required |
| H3, H4, H5 | As in the plan; Stage C is not in this autonomous slice |

H0 does not rerun product Maven suites. The unchanged-baseline full suite runs before A1 implementation.

## Forbidden actions

The agent does not create Cloudflare DNS or tunnels, create the infrastructure GitLab repository, access production credentials, mutate the university host, delete old Compose volumes, or `git push`.

## Reviewers

At every implementation checkpoint, two independent read-only subagents review the same candidate against the specification and plan. Do not share the implementer's self-review with them before they return findings. Substantive fixes require both to re-review the resulting candidate.
