# P9.1c production - Autonomous workflow

**Status:** authorized. **Specification:** [specification.md](specification.md). **Plan:** [plan.md](plan.md).

The human approved autonomous implementation of Stage A on 2026-12-24, stopping at the plan's human gates. This file records the delegated scope; it does not replace the specification or the AI development workflow.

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
4. A3 isolated staging k3d on localhost

Stop and wait for the human at:

| Gate | Why |
| --- | --- |
| H1 | Aggregate Stage A acceptance; GitLab infra repo; T01 protected preview if not already run; T05 if a staging tunnel is still absent |
| Before A3 | If A1 has no real GitLab preview descriptor, do not deploy staging against an unpublished release |
| Material defect or contract change | Revised specification/plan required |
| H2, H3, H4, H5 | As in the plan; Stage B and C are not in this autonomous slice |

H0 does not rerun product Maven suites. The unchanged-baseline full suite runs before A1 implementation.

## Forbidden actions

The agent does not create Cloudflare DNS or tunnels, create the infrastructure GitLab repository, access production credentials, mutate the university host, delete old Compose volumes, or `git push`.

## Reviewers

At every implementation checkpoint, two independent read-only subagents review the same candidate against the specification and plan. Do not share the implementer's self-review with them before they return findings. Substantive fixes require both to re-review the resulting candidate.
