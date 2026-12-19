# P9.1c - Implementation plan

**Status:** Approved 2026-12-19. Rewritten 2026-12-20 so this plan states intent and settled invariants. The specification is the contract. Phase 0 still runs first. Follows the approved [specification](specification.md) and the [AI development workflow](../../../development/ai-development-workflow.md). This is the default human-gated workflow, not the autonomous extension. Do not start the next phase until the maintainer checks the current gate. One phase is one commit. Do not merge to `main` or open a pull request unless the maintainer asks.

The implementing agent works on `task/grok/p9.1c-local-k3d-cluster`. Live cluster runs happen in the devcontainer. Daemon-free unit tests are the agent's gate for Phases A and B. Live rows in the specification are real Docker runs. Never mark T01–T15 passed from a skipped command, a mocked cluster, or a run that did not happen.

## How to execute a phase

Before editing, read [AGENTS.md](../../../../AGENTS.md), the [engineering-quality skill](../../../../.agents/skills/engineering-quality/SKILL.md), and the specification sections named by the phase. Read the [documentation skill](../../../../.agents/skills/documentation/SKILL.md) before Phase F. Read every file the phase names. Do not invent a second launcher, a new Helm chart, a second ingress controller, a Flux install, an operator, or a Compose replacement for the university host.

Meet the intent in the specification. A settled value in the table below is fixed. Anything else is a means, not a requirement. Do not copy a Compose mechanism into the cluster when the property can be met another way, and do not enumerate proxy headers, status codes, or image-digest fields that the specification does not name.

A phase is not complete until a separate review subagent has examined it. The implementing agent starts that subagent after its own checks and before the phase commit. The subagent implements nothing. It reads [engineering quality](../../../../.agents/skills/engineering-quality/SKILL.md), the [engineering review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), and [autonomous review](../../../../.agents/skills/autonomous-review/SKILL.md), then reviews the phase diff against the specification. It checks that the intent and the settled invariants are actually met, not that a particular mechanism was used. A different mechanism that meets the intent is not a finding. A mechanism that misses the intent, or a property that is only claimed and not tested, is a finding. The implementing agent fixes every substantive finding and runs the subagent again. Repeat until the subagent reports no remaining substantive finding. Record each finding and its disposition in the phase note. Skipping the subagent, or committing over an open finding, means the phase is not done.

From the repository root, the usual daemon-free checks are:

```bash
python3 -m unittest discover -s deploy/tests -p 'test_k3d_*.py' -v
python3 scripts/ci/check-script-modes.py
git diff --check
```

Load new Python modules from their file path with `importlib`, as [deploy/tests/test_bench_launch.py](../../../../deploy/tests/test_bench_launch.py) does. Add no dependency to a requirements file or the frontend. A new shell script needs a shebang and Git mode `100755` (`git update-index --chmod=+x`). When Python, Bash and Git are available, also run `python3 -m unittest discover -s deploy/tests -p 'test_*.py' -v`. If a prerequisite is missing, record which command did not run. Do not weaken a test to avoid it. Do not add a GitLab CI job that starts Kubernetes. The new unit module is picked up by the existing deployment-contract discovery of `deploy/tests`.

`deploy/k3d/plan.py` owns every settled value the shell would otherwise reimplement. `deploy/scripts/k3d.sh` calls that module and then runs Docker, k3d, and kubectl. A settled value that exists only in the shell is a defect.

## Settled invariants

Do not make these configurable and do not pick different values. Host ports, Service ports, and container ports are three different numbers. Do not reuse a port the packaged Traefik chart already listens on.

| Decision | Value |
| --- | --- |
| Cluster name | `sharewise-local-k3d` |
| Servers / agents | 1 / 0 |
| API publish | `127.0.0.1:16443` on the Docker host |
| kubeconfig server | `https://host.docker.internal:16443` |
| kubeconfig path | `deploy/.k3d/kubeconfig` |
| Client tools | `k3d` and `kubectl` on the devcontainer `PATH`, versions from `deploy/k3d/versions.env` |
| Probe namespace | `sharewise-probes` |
| Probe Service | `probe-server` |
| Modulith namespace | `sharewise` |
| Long-lived host publish | `127.0.0.1:18180` and `127.0.0.1:28443` |
| Ephemeral host publish | `127.0.0.1:18181` and `127.0.0.1:28445`, for smoke and benchmark only |
| Public host | `host.docker.internal` |
| Long-lived issuer | `https://host.docker.internal:28443` |
| Image reference | `dev.sharewise.local/<name>:dev` for the long-lived stack |
| Image list | `deploy/k3d/images.txt` |
| Registry mirror host | `dev.sharewise.local` only. Do not mirror `*` or `docker.io`. |

Reserved host ports, which the launcher must not publish: `3000`, `8080`, `15432`, `18080`, `8443`, `18443`, `18444`, `28080`, `28081`. Those belong to the dev servers, the devcontainer Postgres publish, the long-lived Compose stack, `test-compose.sh`, and `bench-compose.sh`.

The supported host is Docker Desktop. The devcontainer reaches a port bound on the daemon host's loopback at `host.docker.internal`. Do not bind these ports on `0.0.0.0`. A native Linux Docker host is out of scope. If `host.docker.internal` cannot connect on Docker Desktop, stop and record that fact. Do not switch the bind address.

Do not disable K3s Traefik, the NetworkPolicy controller, metrics-server, local-path, CoreDNS, or ServiceLB. Do not push images, run `k3d image import`, publish the registry proxy on a host port, or mount the Docker socket into a workload pod. Do not bind-mount `deploy/.local` or any devcontainer path into a pod. A path inside the devcontainer is not a path on the Docker host. `down` keeps volumes. `destroy` without `--yes` does not call k3d. `up` never deletes a persistent volume. The script never invokes `docker compose`.

## What must survive the cutover

Phase F removes the local developer entry points for Compose. It does not remove the university host path. Do not delete or stop maintaining these, and do not stop `deploy.sh` from running the Compose file it already uses:

- [deploy/compose.yaml](../../../../deploy/compose.yaml) and the Compose overrides the host or `deploy.sh` still reference
- [deploy/host/](../../../../deploy/host/README.md), [deploy/scripts/deploy.sh](../../../../deploy/scripts/deploy.sh), and [deploy/rehearsal/](../../../../deploy/rehearsal/)
- [deploy/scripts/release-descriptor.py](../../../../deploy/scripts/release-descriptor.py) and the image Dockerfiles
- Tests of the host bootstrap, `deploy.sh`, the release descriptor, and image contents

Before deleting any other file, search the repository for its name. If `deploy.sh`, the host runbook, the rehearsal, or a host test still executes it, keep it. A local script that only the developer smoke or benchmark used may be replaced by a refusal in Phase F, not before.

## H0 - Plan approval

- [x] Maintainer approves this plan against the specification. Approved 2026-12-19. Rewritten 2026-12-20 to follow the specification's intent. Phase 0 runs before Phase A. Later phases stay stopped until their own gate is checked.

## Phase 0 - Devcontainer can drive k3d

**Covers:** D2. No acceptance row.

**Intent:** A rebuilt devcontainer can create a disposable k3d cluster through the host Docker socket and reach its API at `host.docker.internal`.

**Constraints:** Install pinned `k3d` and `kubectl` on the image `PATH` and record them in `deploy/k3d/versions.env`. Do not add a private dockerd, and do not make the devcontainer privileged. The disposable cluster is not `sharewise-local-k3d` and does not publish the settled modulith ports. It does not modify the default kubeconfig or any Compose project. Delete it before the phase ends. If the daemon refuses a privileged K3s container, stop.

**Done when:** The smoke passed on Docker Desktop, or the maintainer ran it and the result is recorded here.

Suggested commit: `P9.1c-0: Prepare the devcontainer for k3d`

## Phase A - Decisions and daemon-free tests

**Covers:** D2, D3, P91C-T10.

**Intent:** The settled values live in `deploy/k3d/plan.py` and are rejected by tests when misused.

**Constraints:** Do not create the cluster, the manifests, the probe images, or `k3d.sh`. P91C-T09 is Phase B, because it has to execute the script. Tests do not open a socket or import Docker.

**Done when:** `test_k3d_plan.py` passes and `git diff --check` is clean. Stop for review.

Suggested commit: `P9.1c-A: Add k3d launch decisions`

## Phase B - Probe cluster launcher

**Covers:** D2, D3, D4, P91C-T09, the probe half of P91C-T07.

**Intent:** `k3d.sh` builds the two probe images, starts the cluster, and shows that one pod can read the other's volume marker through cluster DNS.

**Constraints:** Read [deploy/scripts/bench-compose.sh](../../../../deploy/scripts/bench-compose.sh) for how a shell script refuses a bad decision before the first Docker invocation. Match that order. T09 runs the script with fake `docker`, `k3d`, and `kubectl` and a missing socket, and fails if any fake was executed. The registry proxy is pinned by a digest from `docker buildx imagetools inspect`, not from memory. Ignore `deploy/.k3d/`. Do not claim a live cluster in this phase.

**Done when:** The daemon-free tests pass, including T09 and a parse of the committed image list. `bash -n deploy/scripts/k3d.sh` and `check-script-modes.py` pass. Stop for review.

Suggested commit: `P9.1c-B: Add the probe k3d launcher`

## Phase C - Live probe acceptance

**Covers:** P91C-T01 through T08 and T11.

**Intent:** The probe contract holds on a real cluster: local builds, a rebuild reported by the container, a marker that survives pod replacement and `down`, a marker that changes after `destroy`, and no interference with Compose or the default kubeconfig.

**Constraints:** Record the commit, the command, and the observed marker. A failure stays a failure. Restore any temporary build-id edit before the commit. Also show that a `dev.sharewise.local` name this checkout did not build fails while upstream registries are unreachable, and that `cleanup.sh local` does not delete `deploy/.k3d`.

**Done when:** The observations are recorded, or the maintainer has run them and pasted the result. Stop for review.

Suggested commit: `P9.1c-C: Record probe cluster acceptance`

## Phase D - Modulith beside Compose

**Covers:** D5, D6, D7, P91C-T12, P91C-T15.

**Intent:** The long-lived namespace runs the modulith behind Traefik, from local builds, while Compose still passes its own smoke. The rendered local and prod overlays differ only where D7 allows.

**Constraints:** Reuse the Dockerfiles Compose already builds. Read [deploy/compose.yaml](../../../../deploy/compose.yaml) for the environment, secret file names, health checks, and volume roles. Do not modify application Java or TypeScript, the production nginx template, `deploy/compose.yaml`, `test-compose.sh`, or `bench-compose.sh`. `cleanup.sh` may change only to keep `deploy/.k3d` out of `local`, with a test that proves it. Do not create the infrastructure repository, a submodule, or a Flux object. Do not apply `overlays/prod`.

**Done when:** T12 and T15 are recorded, or T12 is explicitly left to the maintainer because this environment cannot run it. Compose files are unchanged. Stop for review.

Suggested commit: `P9.1c-D: Deploy the modulith on the local cluster`

## Phase E - Smoke and benchmark on both origins

**Covers:** D6, P91C-T13, and the k3d half of the smoke that T14 will keep.

**Intent:** The k3d smoke and one P9.1a scenario meet the same assertions as Compose, each on its own disposable stack, and Compose still passes.

**Constraints:** Read [deploy/scripts/test-compose.sh](../../../../deploy/scripts/test-compose.sh) and [deploy/bench/launch.py](../../../../deploy/bench/launch.py) from start to end. Give the HTTP smoke and the benchmark a transport adapter. Do not point the Compose clients at a new URL and call that done. Keep `test-compose.sh` and `bench-compose.sh` working. A shortened benchmark is allowed only when the scenario name and the success rule stay the ones P9.1a defined, and the phase note records the overrides. While both origins work, [deploy/README.md](../../../../deploy/README.md) says `k3d.sh` is the local cluster and Compose is the transitional local modulith path. Do not rewrite the host runbook.

**Done when:** Both smokes and both `hot-spread` runs are recorded as actually executed, or the missing ones are named for the maintainer. Neither Compose entry point was removed. Stop for review.

Suggested commit: `P9.1c-E: Run smoke and benchmark on k3d and Compose`

## Phase F - Retire the local Compose entry points and reconcile docs

**Covers:** D6 cutover, P91C-T14, the documentation reconciliation in the specification.

Do not start this phase unless Gate E recorded passing k3d smoke, passing `test-compose.sh`, passing k3d `hot-spread`, and passing `bench-compose.sh`.

**Intent:** A developer deploy, smoke, and benchmark use the k3d scripts. The university host still uses Compose.

Replace the bodies of `test-compose.sh` and `bench-compose.sh` with a refusal that names the k3d scripts and exits non-zero. Update tests that execute those scripts so they expect the refusal, and keep tests that cover `deploy.sh`, the host bootstrap, the rehearsal, and the release descriptor. Point local deploy, smoke, and benchmark docs at the k3d scripts, including [docs/development/benchmark.md](../../../development/benchmark.md), [docs/development/production-compose.md](../../../development/production-compose.md), and [docs/development/ai-development-workflow.md](../../../development/ai-development-workflow.md). Leave every instruction that is about the university host, `deploy.sh`, or the rehearsal on Compose. Apply the documentation reconciliation list in the specification. Rename the production-compose page only if the old name would claim Compose is still the local path.

Then run the k3d smoke and `hot-spread` again. Confirm the Compose scripts exit non-zero without starting a Compose project, and that `deploy.sh` still references the Compose file. This is T14.

**Done when:** The doc diffs match the specification, T14 is recorded, and no host file was deleted. Stop for the maintainer's acceptance. Do not merge without it.

Suggested commit: `P9.1c-F: Retire local Compose entry points`

## Explicitly not in this plan

Host K3s, the university VM, a native Linux Docker host, Flux, creating the infrastructure repository, a Git submodule, GitLab registry pulls, cert-manager installation, NetworkPolicies other than the key-init deny, RabbitMQ, a change to modulith application behavior, and deletion of the host Compose path. `overlays/prod` is only the shape fixture in D7.
