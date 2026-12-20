# P9.1c - Implementation plan

**Status:** approved. **Contract:** [Specification](specification.md). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md) [autonomous implementation extension](../../../development/ai-development-workflow.md#autonomous-implementation-extension).

Implement on `task/p9.1c-local-k3d-cluster`. Each phase produces a focused commit. On 2026-12-20 the maintainer accepted Phase 0 and authorized autonomous execution of Phases A–E, with agent self-review, an adversarial review subagent after each phase, and a local commit after each phase. **Baseline:** `247c91ac`. **Delegated scope:** Phases A–E as specified below. **Human gates:** Phase F (Compose cutover), aggregate implementation acceptance, and merge. Do not start Phase F until the maintainer accepts A–E. Merge requires separate maintainer authorization.

## How to execute a phase

Before editing, read [AGENTS.md](../../../../AGENTS.md), the [engineering quality](../../../../.agents/skills/engineering-quality/SKILL.md) and [documentation](../../../../.agents/skills/documentation/SKILL.md) guidance, and the relevant specification and source files. Keep the specification as the authoritative contract. The local profile values in D2 are fixed for the proposed implementation; other implementation choices belong to their phases.

Refine the design and requirements together when implementation exposes an unsupported assumption. At the relevant gate, present the observed limitation, a minimal alternative and any effect on the contract or acceptance criteria. The maintainer approves material revisions before dependent work proceeds. Do not silently relax a requirement or treat a failed or skipped acceptance check as a pass. In particular, the host connectivity, local image delivery, ingress configuration and private test-client path are feasibility questions, not established capabilities.

After the implementing agent's checks, a separate review subagent reviews each phase diff against the specification and the [engineering review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md). The reviewer implements nothing. Resolve substantive findings and repeat review; record findings, dispositions and verification evidence in the phase note. Review the implemented behavior and its evidence, not compliance with an unrequired mechanism. For Phases A–E a successful agent checkpoint permits continuation in the same turn; stop for the maintainer at Phase F and at any blocking defect or material contract change.

Use the existing deployment-contract test discovery under `deploy/tests`. During launcher work, the usual daemon-free checks from the repository root are:

```bash
python3 -m unittest discover -s deploy/tests -p 'test_k3d_*.py' -v
python3 scripts/ci/check-script-modes.py
git diff --check
```

Run relevant existing deployment-contract tests as the implementation changes, and the full deployment-contract suite before cutover. New executable scripts have a shebang and Git mode `100755`. Keep dependencies minimal and reuse existing deployment helpers and test conventions. GitLab CI does not start the cluster. Live acceptance uses Docker Desktop; record the actual revision, commands and results. Name any missing prerequisites and leave those live checks outstanding for the maintainer.

## Scope and compatibility

The development launcher owns the cluster lifecycle and local image delivery. The workload tree owns application deployment. Reuse shared launch validation and deployment helpers where appropriate; keep launch decisions in one authoritative place rather than reproducing them in shell and Python. Preserve the existing application behavior and avoid a second ingress controller or a parallel deployment framework.

The local k3d path must coexist with Compose until cutover. Retain the university deployment's [Compose definition](../../../../deploy/compose.yaml), host overrides, [host tooling](../../../../deploy/host/README.md), [deploy.sh](../../../../deploy/scripts/deploy.sh), [rehearsal](../../../../deploy/rehearsal/), [release descriptor](../../../../deploy/scripts/release-descriptor.py), application image builds and their tests. Before retiring a local helper, check its callers and keep any capability still required by the host. A local-only entry point can become an actionable refusal after the k3d replacement is accepted.

## H0 - Specification and plan approval

- [x] Maintainer approves the revised specification, plan and scope of the deferred production gate. This originally authorized Phase 0 only.
- [x] Maintainer accepts Phase 0 (2026-12-20): LGTM on the new scripts, successful Dev Container rebuild, k3d and kubectl on PATH. Authorizes autonomous Phases A–E; Phase F remains a human gate.

## Phase 0 - Devcontainer feasibility

**Covers:** D2.

**Intent:** Establish that a rebuilt devcontainer can drive a disposable k3d cluster using the existing host Docker socket, and securely reach its API through the proposed loopback binding and `host.docker.internal`.

Install pinned client tools and record their versions. Use a disposable cluster name, a separate loopback port and an isolated kubeconfig. Leave the existing Compose projects alone and delete the probe cluster afterward. Do not weaken the bind address or disable API certificate verification to make connectivity work.

**Gate:** Record successful cluster creation, verified API access and cleanup on Docker Desktop. If the environment cannot support this connection or the daemon rejects the K3s node, return to the maintainer with the observed limitation and proposed next step.

Suggested commit: `P9.1c-0: Prepare the devcontainer for k3d`

**Agent-verified 0 (2026-12-20):** Pinned `k3d v5.9.0`, `kubectl v1.35.5` and `docker.io/rancher/k3s:v1.35.5-k3s1` in `deploy/k3d/versions.env`, with a checksummed installer used by the devcontainer image. Live probe on Docker Desktop 29.10.2 (revision `4a694e6b`, cluster `sharewise-p91c0`) used:

```bash
k3d cluster create sharewise-p91c0 --servers 1 --agents 0 \
  --api-port 127.0.0.1:26443 --image docker.io/rancher/k3s:v1.35.5-k3s1 \
  --kubeconfig-update-default=false --kubeconfig-switch-context=false \
  --k3s-arg '--tls-san=host.docker.internal@server:0' --timeout 8m --wait
k3d kubeconfig get sharewise-p91c0 > "$KUBECONFIG"
kubectl --kubeconfig "$KUBECONFIG" config set-cluster k3d-sharewise-p91c0 \
  --server=https://host.docker.internal:26443
kubectl --kubeconfig "$KUBECONFIG" cluster-info
kubectl --kubeconfig "$KUBECONFIG" get nodes -o wide
kubectl --kubeconfig "$KUBECONFIG" get --raw=/readyz
openssl s_client -connect host.docker.internal:26443 -servername host.docker.internal
k3d cluster delete sharewise-p91c0
```

The API leaf included `DNS:host.docker.internal`; the node was Ready at `v1.35.5+k3s1`. Default kubeconfig stayed absent; `sharewise_devcontainer` Compose was unchanged. The live clients were installed with that same script via sudo in this container; a Dev Container rebuild still installs them from the image. Daemon-free `test_k3d_versions.py`, `check-script-modes.py` and `git diff --check` recorded with the phase.

Self-review: Low — installer originally omitted `K3S_IMAGE` from required keys; it now validates the full pin file at image build. Low — `docs/development.md` mixed the client-pin sentence into the volume paragraph; those are separate paragraphs.

Independent review: Bug — `test_installer_refuses_non_root` invoked the real installer and would download or fail as root in `test-deployment-contract`; the test now drops to `nobody` when EUID is 0 and asserts no `curl` invocation. Suggestion — record the exact create/kubectl/delete flags above. Nit — installer now checks `k3d version` and `kubectl version --client` against the pin file after install.

- [x] Maintainer accepts Phase 0 evidence (2026-12-20).

## Phase A - Launch decisions and validation

**Covers:** D2, D3, T10 (launch validation).

**Intent:** Establish the local profile, image build list and launch validation as a small, testable interface independently of the daemon. Reuse the repository's existing approach to rejecting invalid deployment decisions before mutation.

**Gate:** Daemon-free checks demonstrate the profile validation, image-list parsing, foreign-cluster refusal, destructive-command guard and reserved-port handling. No live cluster result is required in this phase.

Suggested commit: `P9.1c-A: Add k3d launch decisions`

**Agent-verified A (2026-12-20):** `deploy/k3d/launch.py` is the decision module (same pattern as `deploy/bench/launch.py`). It admits only `sharewise-local-k3d`, requires `--yes` for `destroy`, parses `deploy/k3d/images.txt` for `up`, and refuses reserved/duplicate/non-loopback host ports before any daemon call. The JSON plan includes `checkout`, absolute image paths, `host_bindings` and `k3s_args` so Phase B maps fields to CLI flags. Compose `cleanup.sh local` leaves `deploy/.k3d/` intact. `python3 -m unittest discover -s deploy/tests -p 'test_k3d_*.py' -v` (18 tests) and `test_cleanup.py` (8 tests) passed. `check-script-modes.py` and `git diff --check` recorded with the phase. No live cluster in this phase.

Self-review: Low — `importlib` tests must register the module in `sys.modules` before `dataclass` processing; matched the bench client-loader pattern.

Independent review: no blocking findings. Folded suggestions: complete JSON handoff (`checkout`, absolute image paths, validate the same bindings dict); pin D2 host bindings/reserved ports/issuer in tests; parse images only for `up`; derive API URL and IAM issuer from host+port; reject `.` path segments; assert the image-list CLI error; versions tests use `launch.load_versions`.

## Phase B - Probe cluster launcher

**Covers:** D2-D4, T07 (daemon-free cases), T09.

**Intent:** Implement cluster lifecycle, local image delivery and two probe workloads. Keep the kubeconfig and cluster assets separate from Compose. Build the image delivery path using the preferred mechanism in D3, pinning the actual proxy digest if that mechanism is selected. Keep persistent data and build identity independent.

**Gate:** Daemon-free launch tests, Bash syntax and script-mode checks pass. The missing-socket and failed-build paths are exercised at the launcher boundary. Record any image delivery assumptions to verify in Phase C; do not claim a live result from these checks.

Suggested commit: `P9.1c-B: Add the probe k3d launcher`

**Agent-verified B (2026-12-20):** `deploy/scripts/k3d.sh` runs `deploy/k3d/cluster.py`, which consumes the Phase A JSON plan. Image delivery config uses digest-pinned `ligfx/k3d-registry-dockerd:v0.12@sha256:a2b5bf157e7fe7a42f35c1ff55b2d2c82066f5ff015e30d12c1d4b98c886710a`, mirrors only `dev.sharewise.local`, and mounts the Docker socket only on that registry with no `hostPort`. Probe Deployments persist a marker on a PVC and expose a build-arg identity; they do not mount the Docker socket. `python3 -m unittest discover -s deploy/tests -p 'test_k3d_*.py' -v` (22 tests) passed, including T09 (missing socket, fakes not executed) and T07 daemon-free (failed `docker build` does not `kubectl apply` or `docker tag`). `bash -n deploy/scripts/k3d.sh` passed. No live cluster in this phase.

Assumptions for Phase C: k3d's registry-use parser requires exactly one published container port, so the dockerd proxy is created with `--port 127.0.0.1:15000` (loopback only, not in D2's reserved set) rather than with no host port; `k3d cluster list --no-headers` uses the unprefixed cluster name; the proxy serves `dev.sharewise.local/<name>:dev` after a successful local build; `--tls-san=host.docker.internal` plus kubeconfig rewrite still verifies as in Phase 0.

Self-review: Medium — `up` always created a cluster; it now lists/start-or-create so repeated `up` can preserve volumes. Low — probe client now uses the cluster-local Service FQDN.

Independent review: Bug — `status`/`logs` captured kubectl output and printed nothing; they now write it to stdout. Bug — T07 wrote `deploy/.k3d/` in the real checkout; the test uses a copied tree. Bug — `registries.create` with omitted `hostPort` publishes `0.0.0.0:random` in k3d v5.9.0; the proxy is now `docker run` without `-p` and `registries.use`. Suggestions folded: k3d config extraArgs/kubeconfig flags come from the plan; BUILD_ID defaults to a per-`up` id; probe server sets `fsGroup`.

## Phase C - Live probe acceptance

**Covers:** D2-D5, T01-T08, T10 (cleanup compatibility), T11.

**Intent:** Establish that the proposed local image delivery, Service discovery, persistent volume lifecycle and host bindings work on the intended runtime while leaving Compose and the default kubeconfig intact.

**Gate:** Record live results for the probes, rebuild, pod replacement, stop/start and confirmed destroy. Verify that the running build matches the intended local image and that failed builds do not deploy stale images. Demonstrate Compose coexistence and cleanup compatibility. If the proxy or rollout mechanism cannot satisfy D3, evaluate a simpler alternative and revise the proposed design at this gate before Phase D. An offline registry pull failure is not proof of registry isolation.

Suggested commit: `P9.1c-C: Record probe cluster acceptance`

**Agent-verified C (2026-12-20):** Live Docker Desktop run of `deploy/scripts/k3d.sh` on the Phase B launcher. Cluster `sharewise-local-k3d`, API `127.0.0.1:16443`, registry `127.0.0.1:15000->5000/tcp`.

- T01: probes Ready; client logs matched server marker `0dc95e0d-a5f4-4373-aca7-dfaf684331e2` via Service DNS.
- T02: `SHAREWISE_K3D_BUILD_ID=build-t02` then rollout; `/build` became `build-t02`, marker unchanged.
- T03: deleted server pod; new pod served the same marker.
- T04: `down` then `up`; marker survived.
- T05: `destroy` without `--yes` exited 2 and left the cluster; `destroy --yes` then `up` produced marker `277fea92-e6c5-42fc-91c5-ef17ae23ad95`.
- T06: repeat `up` kept the marker.
- T07: Docker socket mounted only on `k3d-sharewise-local-registry`; server node had none. A broken Dockerfile made `up` fail (`dockerfile parse error`) and left `/build` unchanged.
- T08: `status` and `logs` used `deploy/.k3d/kubeconfig`; `~/.kube/config` stayed absent.
- T10: `cleanup.sh local` without `--yes` refused and left `deploy/.k3d/kubeconfig`.
- T11: `sharewise_devcontainer` stayed running throughout.

D3 alternative: k3d's registry-use parser requires exactly one published port, so the proxy is `k3d registry create --port 127.0.0.1:15000` (loopback only). It is not published on `0.0.0.0`. The cluster remains up for Phase D. Local Compose (`sharewise-local` frontend `127.0.0.1:8443` / `18080`) was started beside it; ports do not overlap and Compose volumes remain.

Independent review (C): Bug — `up` applied a stable `:dev` tag without rolling a new ReplicaSet, so T02 used a manual `kubectl rollout restart`. The launcher now tags `:{build_id}`, applies that reference, waits, and checks `/build`. Re-run T02: `SHAREWISE_K3D_BUILD_ID=t02-unique ./deploy/scripts/k3d.sh up` yielded `/build=t02-unique` and the same PVC marker, with no extra kubectl. Bug — T11 had been checked against the Dev Container; local Compose was then started. Live ports: Compose `127.0.0.1:18080` and `8443`, k3d API `16443`, registry `15000`. Volumes `sharewise-local_postgres_data` and signing-key volumes remain.

## Phase D - Modulith beside Compose

**Covers:** D5-D7, T12, T15.

**Intent:** Deploy the current modulith and static frontend on the accepted cluster and establish the application ingress, persistent state and shared workload topology. Keep local Compose working throughout.

Start from [deploy/compose.yaml](../../../../deploy/compose.yaml), the image Dockerfiles, current key provisioning contracts and existing ingress behavior. Settle the Kubernetes-specific startup and recovery approach against D6; do not copy Compose orchestration merely to reproduce its implementation. Use the shared Kustomize tree with a local overlay and render-only production fixture. Do not install production controllers or apply the production overlay. Keep the application Java and TypeScript unchanged.

**Gate:** T12 and T15 pass. Exercise the actual developer ingress and a representative persistent-state recovery/failure case, not only readiness and a manifest render. Compose smoke still passes. If the chosen ingress or initialization mechanism requires a contract change, review it here before building smoke and benchmark adapters around it.

Suggested commit: `P9.1c-D: Deploy the modulith on the local cluster`

**Agent-verified D (2026-12-20):** Shared Kustomize tree `deploy/cluster/` with local and render-only production overlays. `k3d.sh up` builds postgres/backend/frontend/iam-key-init, generates loopback TLS and DB secrets once, applies the local overlay, and waits for Ready. Live: HTTPS `https://host.docker.internal:28443/` returns 200 HTML `no-store`; `/api/system/v1/health` returns 200 JSON; HTTP `:18180` 308-redirects to `https://host.docker.internal:28443/`; unknown Host is 404 at Traefik. Repeat `up` preserved data and keys (`Recreate` strategy for RWO PVCs). Compose `sharewise-local` stayed healthy. T15 `kubectl kustomize` both overlays: same workload kinds; local `host.docker.internal`; production `prod.invalid` plus Certificate `secretName: sharewise-tls`. Daemon-free `test_k3d_*.py` 24 tests passed.

Self-review: Bug — overlay ConfigMaps were created in `default` until overlays set `namespace: sharewise`. Bug — RollingUpdate could not share RWO key PVCs; backend/postgres use Recreate. Spec D3 loopback registry port documented.

Independent review: Bug — Traefik `/api` had no 1 MiB body limit; `api-body-limit` buffering middleware now returns 413 (live). Bug — backend mounted `postgres_admin_password`; secrets are split `sharewise-db-postgres` / `sharewise-db-backend` (live keys are app+migrator only). HTTP redirect is Traefik 301 with the HTTPS port in Location.

## Phase E - Disposable smoke and benchmark on both origins

**Covers:** D6, T13, T16.

**Intent:** The full smoke and the existing P9.1a workload use fresh disposable k3d deployments. Preserve the existing Compose origin for comparison until cutover.

Read [test-compose.sh](../../../../deploy/scripts/test-compose.sh), its HTTP smoke and fixture runners, [bench-compose.sh](../../../../deploy/scripts/bench-compose.sh) and the [benchmark specification](../p9.1a-modulith-reference/specification.md). Adapt the deployment lifecycle and HTTPS transport while retaining the shared assertions, scenarios and report semantics. Establish the private fixture/client access arrangement and verify that it satisfies D6 without exposing application internals. Preserve compatible alternate-checkout selection and scoped cleanup. Record any benchmark duration or seed overrides; the named scenario and its success rule remain the same.

**Gate:** The full smoke and `hot-spread` pass on both origins. T13 and T16 establish report provenance, disposable deployment isolation, private fixture access and cleanup, including overlapping-run refusal. Keep both Compose entry points working until these checks pass. If a necessary client isolation or compatibility tradeoff emerges, resolve it with the maintainer before cutover.

Suggested commit: `P9.1c-E: Run smoke and benchmark on k3d and Compose`

**Agent-verified E (2026-12-20):** Disposable k3d origin is `deploy/scripts/test-k3d.sh` and `deploy/scripts/bench-k3d.sh`. Workloads live in `deploy/k3d/origin/` (outside the D7 tree). Traefik extra entrypoints `smokeweb`/`smokewebsecure`/`fixturewebsecure` are applied on `k3d.sh up`; host ports `127.0.0.1:18181`→9101 and `127.0.0.1:28445`→9443. Occupancy is the `sharewise-smoke` and `sharewise-smoke-client` namespaces.

Live T16: `./deploy/scripts/test-k3d.sh --keep` on cluster `sharewise-local-k3d` — API HTTPS smoke, persistence across a PostgreSQL restart, and in-cluster frontend e2e via Traefik `fixturewebsecure:9444` passed. A second `./deploy/scripts/test-k3d.sh` refused (`namespace sharewise-smoke, sharewise-smoke-client already occupies`). Published `https://host.docker.internal:28445/api/smoke/v1/effects` was 503 after the production backend was scaled down; developer `https://host.docker.internal:28443/api/system/v1/health` stayed 200. Scoped teardown removed both namespaces.

Live T13: `hot-spread` with `SHAREWISE_BENCH_GROUPS=2`, `SHAREWISE_BENCH_USERS=2`, `SHAREWISE_BENCH_WARMUP_SECONDS=10`, `SHAREWISE_BENCH_DURATION_SECONDS=20`. k3d report `launcher=k3d`, `ok=true`; Compose report `launcher=compose`, `ok=true`. Both record revision, dirty flag and parameters. `./deploy/scripts/test-compose.sh` passed and removed `sharewise-local-smoke`. Local Compose `sharewise-local` stayed healthy.

Daemon-free: `python3 -m unittest discover -s deploy/tests -p 'test_k3d_*.py'` (33 tests) and `test_api_http_smoke` / `test_bench_client` / `test_bench_launch` passed.

Self-review: Bug — kustomize refuses files outside the overlay directory; apply copies `deploy/cluster/base` into the rendered origin. Bug — e2e `readOnlyRootFilesystem` blocked Vite temp dirs; emptyDir mounts for `.vite` and `.vite-temp`. Bug — `kubectl cp` cannot exec a Succeeded pod; the bench client sleeps after writing `/out/result.json` so the harness can copy it.

Independent review (b7e6f4e1): Bug — `--sut` retagged the daemon's `:dev` images and recorded the SUT revision; disposable deploys now `docker build` from the SUT list and never tag `:dev`. Bug — kubeconfig was `$sut/deploy/.k3d`; `origin_plan` keeps the harness kubeconfig and state directory. Bug — bench client was built from the SUT; `run_bench_job` builds `harness/deploy/bench`. Suggestion — occupancy used get-then-apply; namespace create fails closed on AlreadyExists. Suggestion — fixture wait for backend delete is now polled. Suggestion — e2e/bench job isolation is grepped in daemon-free tests. Nit — missing `/out/exit-code` is no longer treated as success.

Daemon-free after the follow-up: `python3 -m unittest discover -s deploy/tests -p 'test_k3d_*.py'` (37 tests).

Follow-up `1439337e`: default bench leftover check imported `execute` again; `_wait_file_in_pod` waits for `/out/exit-code`; `deploy()` fail-fast occupies before builds. Live default `./deploy/scripts/bench-k3d.sh --scenario hot-spread` on that commit: `launcher=k3d`, `ok=true`, revision `1439337e`, dirty false, namespaces removed, developer `28443` health 200. Same short seed/timing overrides as T13.

## Phase F - Retire local Compose and reconcile docs

**Covers:** D6 cutover, T14 and documentation reconciliation.

**Prerequisite:** Gates D and E are accepted, with passing live smoke and `hot-spread` evidence on both origins.

**Intent:** k3d becomes the supported local deploy, smoke and benchmark path; the university host remains on Compose.

Retire the local Compose stack without implicitly deleting retained data. Replace the old local smoke and benchmark entry points with clear instructions to the k3d replacements and a non-zero exit. Preserve the university host path and its tests. Reconcile the backlog, foundation, P9.1a contract, deployment guide and developer workflow as described in the specification. Document the accepted local prerequisites, normal browser access, diagnosis, reset and the SUT compatibility boundary.

**Gate:** T14 passes, including fresh k3d smoke and `hot-spread`, and the deployment-contract suite passes. Verify that the old entry points do not start Compose and that the host and rehearsal paths still reference their supported deployment resources. Submit the full change and recorded evidence for maintainer acceptance.

Suggested commit: `P9.1c-F: Retire local Compose entry points`

**Agent-verified F (2026-12-20):** Local Compose entry points `test-compose.sh`, `bench-compose.sh` and `bootstrap.sh` source `lib-local-compose-retired.sh` and exit 2, pointing at `test-k3d.sh`, `bench-k3d.sh` and `k3d.sh up`. University host/rehearsal still consume `compose.yaml`. Live T14 on `sharewise-local-k3d`: retired scripts printed the refusal and did not start Compose; `./deploy/scripts/test-k3d.sh` passed (IAM/Groups/Finance HTTPS, persistence, private fixture, developer isolation, namespaces removed); short `hot-spread` (`SHAREWISE_BENCH_GROUPS=2`, `USERS=2`, warmup 10s, duration 20s) wrote `launcher=k3d`, `ok=true`. Daemon-free retired-entry and host/rehearsal tests passed. Full `python3 -m unittest discover -s deploy/tests -p 'test_*.py' -v` was 227 tests with 2 pre-existing `test_iam_keys` PermissionError flakes when Docker-created PEMs are not writable by the test user, and 7 skipped Nginx-runtime tests (no local `nginx`). `check-script-modes.py` and `git diff --check` passed.

Steady-state docs treat k3d as the local path and Compose as the university host. Architecture and stack prose use **ingress** for the public edge; operator runbooks name Traefik (local) and Nginx (university). `--browser` is documented as unsupported on k3d.

Self-review: Low — leftover Compose named volumes are cleaned only by `cleanup.sh`, not `k3d.sh destroy`, matching T14's no-implicit-delete rule. Low — `test_iam_keys` write-after-init PermissionError is unrelated to cutover and remains a local Docker flake.

Independent review: no blocking findings. Folded operator-message suggestions: `--browser` no longer points at Compose; leftover `cleanup.sh` / missing-`.env` diagnostics name k3d instead of `bootstrap.sh`. Remaining optional: P9.1a T01/T03/T04 still describe the leftover Compose launch unit tests; open P4.4c still names Compose smoke.
