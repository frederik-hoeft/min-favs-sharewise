# P9.1c - Implementation plan

**Status:** Approved 2026-12-19. D7, the Kustomize layout, was added the same day. Phase 0, the devcontainer k3d prerequisite, was inserted ahead of Phase A and does not reopen H0. Phase A is otherwise unchanged. Follows the approved [specification](specification.md) and the [AI development workflow](../../../development/ai-development-workflow.md). This is the default human-gated workflow, not the autonomous extension. Do not start the next phase until the maintainer checks the current gate. One phase is one commit. Do not merge to `main` or open a pull request unless the maintainer asks.

The implementing agent works on `task/grok/p9.1c-local-k3d-cluster`. Phase 0 runs first. Live cluster runs happen in the devcontainer, which shares the host Docker daemon and not its network namespace. Daemon-free unit tests are the agent's gate for Phases A and B. Live rows in the specification are real Docker runs. Never mark T01–T15 passed from a skipped command, a mocked cluster, or a run that did not happen.

## How to execute a phase

Before editing, read [AGENTS.md](../../../../AGENTS.md), the [engineering-quality skill](../../../../.agents/skills/engineering-quality/SKILL.md), and the specification sections named by the phase. Read the [documentation skill](../../../../.agents/skills/documentation/SKILL.md) before Phase F. Read every file the phase names. Do not invent a second launcher, a Helm chart, a Flux install, an operator, or a Compose replacement for the university host.

A phase is not complete until a separate review subagent has examined it. The implementing agent starts that subagent after its own checks and before the phase commit. The subagent implements nothing. It reads [engineering quality](../../../../.agents/skills/engineering-quality/SKILL.md), the [engineering review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), and [autonomous review](../../../../.agents/skills/autonomous-review/SKILL.md), then reviews the phase diff against the specification. The implementing agent fixes every substantive finding and runs the subagent again. Repeat until the subagent reports no remaining substantive finding. Record each finding and its disposition in the phase note. Skipping the subagent, or committing over an open finding, means the phase is not done.

From the repository root, the usual daemon-free checks are:

```bash
python3 -m unittest discover -s deploy/tests -p 'test_k3d_*.py' -v
python3 scripts/ci/check-script-modes.py
git diff --check
```

Load new Python modules from their file path with `importlib`, as [deploy/tests/test_bench_launch.py](../../../../deploy/tests/test_bench_launch.py) does. Add no dependency to a requirements file or the frontend. A new shell script needs a shebang and Git mode `100755` (`git update-index --chmod=+x`). When Python, Bash and Git are available, also run `python3 -m unittest discover -s deploy/tests -p 'test_*.py' -v`. If a prerequisite is missing, record which command did not run. Do not weaken a test to avoid it. Do not add a GitLab CI job that starts Kubernetes. The new unit module is picked up by the existing deployment-contract discovery of `deploy/tests`.

`deploy/k3d/plan.py` owns every decision the shell would otherwise reimplement: the cluster name, the ports, the image-list parser, the image reference, the destroy guard, and the kubeconfig server URL. `deploy/scripts/k3d.sh` calls that module and then runs Docker, k3d, and kubectl. A decision that exists only in the shell is a defect.

## Fixed decisions

Do not make these configurable and do not pick different values.

| Decision | Value |
| --- | --- |
| Cluster name | `sharewise-local-k3d` |
| Servers / agents | 1 / 0 |
| API publish | `127.0.0.1:16443` on the Docker host |
| kubeconfig server | `https://host.docker.internal:16443` |
| kubeconfig path | `deploy/.local/k3d/kubeconfig` |
| Client tools | `k3d` and `kubectl` on the devcontainer `PATH`, versions from `deploy/k3d/versions.env` |
| Probe namespace | `sharewise-probes` |
| Probe Service | `probe-server` |
| Modulith namespace | `sharewise` |
| Modulith publish | host `127.0.0.1:18180` to Traefik port `80`; host `127.0.0.1:28443` to Traefik port `443` |
| Public host and IAM issuer | `host.docker.internal` and `https://host.docker.internal:28443` |
| Image reference | `dev.sharewise.local/<name>:dev` |
| Image list | `deploy/k3d/images.txt` |
| Registry mirror host | `dev.sharewise.local` only. Do not mirror `*` or `docker.io`. |

Reserved host ports, which the launcher must not publish: `3000`, `8080`, `15432`, `18080`, `8443`, `18443`, `18444`, `28080`, `28081`. Those belong to the dev servers, the devcontainer Postgres publish, the long-lived Compose stack, `test-compose.sh`, and `bench-compose.sh`.

The devcontainer reaches a port bound on the daemon host's loopback at `host.docker.internal`, which is the same rule the Compose Postgres override already uses. Do not bind these ports on `0.0.0.0`. If `host.docker.internal` cannot connect, stop and record that fact. Do not switch the bind address without a maintainer exception.

Do not disable K3s Traefik, the NetworkPolicy controller, metrics-server, local-path, CoreDNS, or ServiceLB. Traefik is the cluster ingress. For the modulith it only forwards TCP: entrypoint `web` to the nginx Service port 80, and entrypoint `websecure` to the nginx Service port 443, with TLS passthrough. Traefik does not terminate that TLS and does not serve the static files or proxy the API. Nginx keeps the certificate, the 308 redirect, the 421 SNI and Host check, and the API proxy, which is what the smoke already asserts. Removing nginx in favor of Traefik HTTP routes is out of scope. Probe workloads have no Ingress and no published port; they talk only through ClusterIP DNS.

Do not push images, run `k3d image import`, publish the registry proxy on a host port, or mount the Docker socket into a workload pod. The proxy container is the only socket mount, and it is launcher machinery, not a manifest under `deploy/k3d/manifests/`.

Do not bind-mount `deploy/.local` or any devcontainer path into a pod. A path inside the devcontainer is not a path on the Docker host. Build contexts go through `docker build`. Secret and certificate bytes go through `kubectl create secret`. Database and key material go on local-path persistent volumes.

`down` stops the k3d cluster and does not delete volumes. `destroy` without `--yes` prints a refusal and exits non-zero before it calls k3d. `destroy --yes` deletes the cluster. `up` never deletes a persistent volume. The script never invokes `docker compose` and never names a Compose project.

## What must survive the cutover

Phase F removes the local developer entry points for Compose. It does not remove the university host path. Do not delete or stop maintaining these, and do not stop `deploy.sh` from running the Compose file it already uses:

- [deploy/compose.yaml](../../../../deploy/compose.yaml) and the Compose overrides the host or `deploy.sh` still reference
- [deploy/host/](../../../../deploy/host/README.md), [deploy/scripts/deploy.sh](../../../../deploy/scripts/deploy.sh), and [deploy/rehearsal/](../../../../deploy/rehearsal/)
- [deploy/scripts/release-descriptor.py](../../../../deploy/scripts/release-descriptor.py) and the image Dockerfiles
- Tests of the host bootstrap, `deploy.sh`, the release descriptor, and image contents

Before deleting any other file, search the repository for its name. If `deploy.sh`, the host runbook, the rehearsal, or a host test still executes it, keep it. A local script that only the developer smoke or benchmark used may be replaced by a refusal in Phase F, not before.

## H0 - Plan approval

- [x] Maintainer approves this plan against the specification. Approved 2026-12-19, including the Traefik passthrough to nginx and the per-phase review subagent. Phase 0 runs before Phase A. Later phases stay stopped until their own gate is checked.

## Phase 0 - Devcontainer can drive k3d

**Covers:** D2. No acceptance row. This phase only proves the devcontainer can run k3d against the host Docker daemon.

**Modify:** `.devcontainer/Dockerfile`, and `docs/development.md` only to name the new client tools and the rebuild.

**Create:** `deploy/k3d/versions.env`.

**Do not create** `sharewise-local-k3d`, the probe manifests, `k3d.sh`, or any Flux object. Do not publish ports `16443`, `18180`, or `28443`. Do not change GitLab CI images or the production host image.

The devcontainer already has the `docker-outside-of-docker` feature and `host.docker.internal` via `host-gateway`. Do not add a private dockerd, and do not mark the devcontainer service `privileged`. k3d needs the host daemon to start a privileged K3s container. The devcontainer only needs the Docker socket.

Install pinned `k3d` and `kubectl` into the image on `PATH`. Write the same pins in `deploy/k3d/versions.env`: `K3D_VERSION`, `K3S_IMAGE`, and `KUBECTL_VERSION`. Use a current stable k3d release and the k3s image tag that release documents. Use a kubectl minor that matches that k3s. Verify the published checksums in the Dockerfile. Refuse a non-`x86_64` image build rather than downloading the wrong archive. `kubectl kustomize` is the renderer. Do not install a second kustomize binary. The registry proxy digest is chosen in Phase B, not here.

From a rebuilt devcontainer, the smoke is:

1. `docker info` succeeds. `/var/run/docker.sock` is a socket, not a directory, and it is the socket the Docker client is using.
2. `host.docker.internal` resolves.
3. `k3d cluster create sharewise-k3d-doctest` with one server, zero agents, and an API port that is not in the reserved set and is not `16443`. No registry and no application port mapping.
4. Rewrite that cluster's kubeconfig server to `https://host.docker.internal:<api-port>`. `kubectl get nodes` shows the node Ready. A connection to `127.0.0.1` inside the devcontainer does not count.
5. `k3d cluster delete sharewise-k3d-doctest` removes it. `docker ps` shows no leftover k3d containers from this test.
6. The Compose projects `sharewise-local`, `sharewise-local-smoke*`, and `sharewise-local-bench*` are unchanged.

If the daemon refuses the privileged K3s container, stop. Record the error. Do not weaken k3s to make the smoke pass.

**Gate 0:** The rebuilt devcontainer passed the smoke, or the maintainer ran it and the result is recorded here. The disposable cluster is gone. Stop for review.

Suggested commit: `P9.1c-0: Prepare the devcontainer for k3d`

## Phase A - Decisions and daemon-free tests

**Covers:** D2, D3, P91C-T09, P91C-T10.

**Create:** `deploy/k3d/plan.py`, `deploy/tests/test_k3d_plan.py`.

**Do not create** the cluster, the manifests, the probe images, or `k3d.sh` in this phase.

`plan.py` exports the fixed values in the table above and these operations:

- `image_ref(name)` returns `dev.sharewise.local/<name>:dev`. Reject a name that is not `^[a-z0-9]+(-[a-z0-9]+)*$`.
- `parse_image_list(text)` ignores blank lines and `#` comments. Each remaining line is `name dockerfile context`, with paths relative to the repository root. Reject a short line, a duplicate name, an absolute path, and a path that escapes the repository with `..`.
- `reject_cluster_name(name)` accepts only `sharewise-local-k3d`. It rejects `sharewise-local`, every `sharewise-local-smoke*` name, every `sharewise-local-bench*` name, and any other string.
- `assert_ports_free()` raises if any published port is in the reserved set or is duplicated.
- `destroy_allowed(args)` is true only when `args` contain `--yes`. Any other destroy invocation raises before a cluster command exists.
- `kubeconfig_server()` returns `https://host.docker.internal:16443`.
- `missing_socket_message(path)` includes that path and does not suggest creating a replacement daemon.

The tests plant each rejection and the successful image reference. They do not open a socket, import Docker, or read the real Docker socket. Cover T09 by calling the message function with a fake path. Cover T10 with the name, destroy, image-list, and port cases in the specification.

**Gate A:** `test_k3d_plan.py` passes, `git diff --check` is clean, and no other tree is modified. Stop for review.

Suggested commit: `P9.1c-A: Add k3d launch decisions`

## Phase B - Probe cluster launcher

**Covers:** D2, D3, D4, the probe half of P91C-T07.

**Create:** `deploy/k3d/cluster.yaml`, `deploy/k3d/images.txt`, `deploy/k3d/probes/marker.txt`, `deploy/k3d/probes/server/Dockerfile`, `deploy/k3d/probes/client/Dockerfile`, `deploy/k3d/manifests/probes/`, `deploy/scripts/k3d.sh`.

**Modify:** `deploy/tests/test_k3d_plan.py` only to point the parser at the committed `images.txt`.

Read [deploy/scripts/bench-compose.sh](../../../../deploy/scripts/bench-compose.sh) for how a shell script calls a Python plan and refuses a bad decision before the first Docker invocation. Match that order. `k3d.sh up` calls `plan.py` first. On a missing socket it prints `missing_socket_message` and exits non-zero without `k3d cluster create`.

### Pins

`versions.env` already holds `K3D_VERSION`, `K3S_IMAGE`, and `KUBECTL_VERSION` from Phase 0. Add `REGISTRY_PROXY_IMAGE` only. Pin `ligfx/k3d-registry-dockerd` as `image@sha256:<digest>` from `docker buildx imagetools inspect`, not `:latest` and not a digest typed from memory. Record the inspect command and the digest in the phase note. `k3d.sh` uses `k3d` and `kubectl` on `PATH`. If either is missing, or the version does not match `versions.env`, it exits non-zero and names the devcontainer rebuild. It does not download binaries and it does not write them under `deploy/.local`.

### Registry and cluster

`cluster.yaml` is a k3d `Simple` config. It sets the cluster name, one server, zero agents, the API port, and host port maps `127.0.0.1:18180` to loadbalancer port `80` and `127.0.0.1:28443` to loadbalancer port `443`. Those loadbalancer ports are Traefik's `web` and `websecure` entrypoints. The modulith manifests in Phase D attach nginx behind them. Phase B does not create that route, and the probe ports are not published. The config does not pass `--disable` for any packaged component. It attaches a k3d-managed registry whose image is the pinned proxy, mounts only `/var/run/docker.sock` into that registry container, and sets no host port on it. If `/var/run/docker.sock` is not the socket the Docker client is using, stop. Do not mount a missing path; Docker would create a directory and hide the failure.

The containerd mirror config inside the cluster has one entry. `dev.sharewise.local` uses the registry's in-cluster HTTP address. There is no other mirror. A pull of that host must not fall through to a public registry. Leave the default endpoint in place only because `https://dev.sharewise.local` does not exist; do not add a public endpoint for it.

### Probes

`images.txt` has two rows: `probe-server` and `probe-client`, with the Dockerfiles and contexts under `deploy/k3d/probes/`. Both images `COPY` the same `deploy/k3d/probes/marker.txt`. The server image's default marker is that file at `/opt/default-marker`. On start the server serves `/data/marker`. If that file is missing or its contents differ from `/opt/default-marker`, the server replaces it with the default and then serves it. It increments `/data/boots` on every start. Both files live on one `ReadWriteOnce` persistent volume mounted at `/data`. The Service is ClusterIP port 80. Nothing in this namespace has a host port.

The client Deployment has `imagePullPolicy: Always` and so does the server. The client readiness probe fetches `http://probe-server.sharewise-probes.svc.cluster.local/` and becomes ready only when the body equals its own copy of `marker.txt`. It logs that body. It does not use a pod IP, a host port, or an address outside the namespace.

Manifests for the probes are ordinary Deployments, a Service, a Namespace, and a PersistentVolumeClaim. They contain no Ingress, no Traefik type, no k3d type, and no Flux type, and no image name other than `dev.sharewise.local/...:dev`. `up` runs `docker build` for each `images.txt` row, tags `plan.image_ref`, applies `deploy/k3d/manifests/probes`, and waits until both pods are Ready. It does not return success on timeout. The cluster is left up for `status` and `logs`. `logs` prints both workloads through the launcher kubeconfig. `status` prints cluster and workload readiness. Neither command requires the operator to export `KUBECONFIG`. The script sets `KUBECONFIG` to `deploy/.local/k3d/kubeconfig` and calls `kubectl` from the devcontainer `PATH`.

After writing the kubeconfig, rewrite its server to `kubeconfig_server()` if k3d wrote `0.0.0.0` or `127.0.0.1`. `kubectl` from the devcontainer must use `host.docker.internal`.

**Gate B:** Daemon-free tests still pass, including a parse of the committed `images.txt`. `bash -n deploy/scripts/k3d.sh` and `check-script-modes.py` pass. Do not claim a live cluster. Stop for review.

Suggested commit: `P9.1c-B: Add the probe k3d launcher`

## Phase C - Live probe acceptance

**Covers:** P91C-T01 through T08 and T11.

Run these from the devcontainer against the Docker daemon. Record the commit, the command, and the observed marker and boot count in this plan. A failure stays a failure.

1. `deploy/scripts/k3d.sh destroy --yes` so no cluster exists, then `up`. Confirm both images exist in `docker image ls` as `dev.sharewise.local/probe-server:dev` and `dev.sharewise.local/probe-client:dev`, and that no `docker push` or `k3d image import` ran. `logs` shows the client received `marker.txt` via the Service DNS name. This is T01.
2. Change `marker.txt`, run `up`, and confirm the client log shows the new text. Restore the file in the working tree after the observation, without committing the temporary text. This is T02.
3. Delete only the server pod. Confirm the PVC still exists, the new pod's log or an exec shows `/data/boots` increased, and the served body is still the T02 text. This is T03.
4. `down`, then `up`. Confirm the served body is still the T02 text. This is T04. Restore `marker.txt` to the committed original before T05.
5. `destroy` without `--yes` changes nothing. `destroy --yes` removes the cluster. The following `up` serves the committed marker, not the T02 text. This is T05.
6. On that healthy cluster, `up` again. Record the PVC uid before and after. It must be the same. This is T06.
7. Inspect the applied YAML and `docker ps`. Pods use the `dev.sharewise.local` tags and `imagePullPolicy: Always`. Workload manifests have no k3d or Flux types. The registry container has no host port. The API and ingress ports are the fixed ones and are not in the reserved set. This is T07.
8. Run `status` and `logs` in a shell that has no `KUBECONFIG` variable set. Both work through the devcontainer's `kubectl`. This is T08.
9. With the long-lived Compose project running, or with its containers noted if it is already up, run `up` again. `docker compose -p sharewise-local ps` and its volume list are unchanged. This is T11. If Compose is not already up, start it with the documented `deploy` commands, then run this check. Do not point Compose at the k3d ports.

**Gate C:** The nine observations are recorded, or the maintainer has run them and pasted the result. The temporary marker edit is not part of the commit. Stop for review.

Suggested commit: `P9.1c-C: Record probe cluster acceptance`

## Phase D - Modulith beside Compose

**Covers:** D5, D6, D7, P91C-T12, P91C-T15.

**Create:** `deploy/cluster/base/`, `deploy/cluster/overlays/local/`, `deploy/cluster/overlays/prod/`, and `deploy/tests/test_k3d_overlay.py`.

**Modify:** `deploy/k3d/images.txt`, `deploy/scripts/k3d.sh`.

**Do not create** the infrastructure repository, a submodule, a Flux custom resource, or `deploy/k3d/manifests/modulith/`. Do not modify application Java or TypeScript, `deploy/compose.yaml`, `test-compose.sh`, or `bench-compose.sh`. Compose must still start and `test-compose.sh` must still be the Compose smoke.

Add image rows, reusing the Dockerfiles Compose already builds. Do not write new application Dockerfiles.

| Name | Dockerfile | Context |
| --- | --- | --- |
| `postgres` | `deploy/postgres/Dockerfile` | repository root, matching Compose `context: ..` |
| `key-init` | `deploy/iam-key-init/Dockerfile` | the context that Dockerfile already uses |
| `backend` | the backend Dockerfile Compose uses | `src/backend/sharewise` |
| `frontend` | the frontend Dockerfile Compose uses | `src/frontend` |

Read those Dockerfiles and [deploy/compose.yaml](../../../../deploy/compose.yaml) before writing manifests. Copy the environment, secret file names, health checks, and volume roles. Do not invent a shorter configuration.

Namespace `sharewise` contains:

- A PostgreSQL StatefulSet, one replica, a volumeClaimTemplate on the local-path class, no host port. The same `pg_isready` health check. The same secret files at `/run/secrets`, created with `kubectl create secret` from generated files. Generate those files with the existing `deploy/scripts` helpers if they can write into `deploy/.local` without starting Compose. If they cannot, stop and extend the helper rather than copying passwords into the manifest.
- Two key Jobs, IAM and Groups, using `dev.sharewise.local/key-init:dev` and the Compose environment for each authority. Each private and public half has its own persistent volume. The Jobs are not the backend. `up` deletes and recreates the Job objects so the image's idempotent check runs again, and it never deletes those volumes. Backend mounts the private and public volumes read-only, the public volume only where Compose mounts it.
- A backend Deployment. `SHAREWISE_IAM_AUTH_ISSUER` and the Group issuer and trusted primary issuer use `https://host.docker.internal:28443` and the Group path Compose appends. Audience and key ids stay the local Compose defaults. Readiness is the existing `http://127.0.0.1:8080/api/system/v1/health` check. The script applies the backend only after the key Jobs have completed successfully and Postgres is ready.
- A frontend Deployment using the existing nginx image and TLS secret. The certificate's DNS SAN is `host.docker.internal`, generated the way [deploy/scripts/bootstrap.sh](../../../../deploy/scripts/bootstrap.sh) generates the Compose certificate, and stored as a Secret. `SHAREWISE_PUBLIC_HOST` is `host.docker.internal`. `SHAREWISE_HTTPS_PORT` is `28443`, the port the client uses, not nginx's container port. The Service is ClusterIP on ports 80 and 443. Two Traefik `IngressRouteTCP` resources forward entrypoints `web` and `websecure` to those ports. The `websecure` route sets TLS passthrough and does not configure a Traefik certificate. Do not create a Traefik HTTP `Ingress` or `IngressRoute` for this traffic, and do not give the frontend Service `type: LoadBalancer` or a `hostPort`. If passthrough cannot be expressed with the Traefik CRDs shipped in the pinned k3s, stop and record the CRDs that are present. Do not fall back to publishing nginx beside Traefik.

`up` builds the new rows, applies the probes, then runs `kubectl apply -k deploy/cluster/overlays/local` and waits for readiness. It applies the working tree, not a Git revision. It does not apply `overlays/prod` and it does not install Flux. Probes stay. A modulith failure does not delete the probe namespace.

`overlays/prod` names the same base. Its image references are `image@sha256:` placeholders, its pull policy is `IfNotPresent`, its hostname ConfigMap is `prod.invalid`, and it adds a cert-manager Certificate whose Secret name is the one nginx mounts. It contains no real digest, hostname, or secret bytes. `test_k3d_overlay.py` checks those static rules without kubectl, so CI can run it. With the pinned kubectl installed, the same test renders both overlays and fails unless they match after images, pull policy, ConfigMap bodies, Secret material, and the Certificate are removed. The phase is not done until that render has actually run. This is T15.

From the devcontainer, `curl --fail --insecure https://host.docker.internal:28443/api/system/v1/health` contains `"status":"UP"`, and `https://host.docker.internal:28443/` returns 200. Then run `deploy/scripts/test-compose.sh`. It must still pass. This is T12. Record both results. If the full Compose smoke cannot be run in this environment, say so and leave T12 open for the maintainer. Do not claim it.

**Gate D:** The modulith manifests and image rows are in the commit, and the live T12 evidence is recorded or explicitly left to the maintainer. Compose files are unchanged. Stop for review.

Suggested commit: `P9.1c-D: Deploy the modulith on the local cluster`

## Phase E - Smoke and benchmark on both origins

**Covers:** D6, P91C-T13, and the k3d half of the smoke that T14 will keep.

**Create:** `deploy/scripts/k3d-smoke.sh`, `deploy/scripts/k3d-bench.sh`.

**Modify:** `deploy/k3d/plan.py` and its tests only if a new decision is required. Keep `test-compose.sh` and `bench-compose.sh` working and unchanged in behavior.

Read [deploy/scripts/test-compose.sh](../../../../deploy/scripts/test-compose.sh) from start to end. `k3d-smoke.sh` performs every check that script performs, against the k3d modulith, including the health body, the static routes, the 308 redirect, the forged-host 421, `api-http-smoke.py`, the Flyway migrator role, the privilege marker, and the authorization-smoke fixture. Run the HTTP checks with `kubectl exec` into the backend pod and `curl --connect-to`, aimed at the frontend Service, so SNI and Host match `host.docker.internal`. Do not drop a check because it is inconvenient. The authorization fixture may use a separate namespace and the existing smoke image targets, applied only for the duration of the smoke and torn down afterwards without deleting the modulith Postgres or key volumes. That overlay lives under `deploy/k3d/authorization-smoke/` and references the modulith base by a relative path. It is not inside `deploy/cluster/`, so it is not part of the tree that later moves and it is not part of the T15 comparison. If a check cannot be expressed without changing application code or the Compose file, stop and ask. Do not delete it.

`k3d-bench.sh` reuses the client image and scenario catalog under `deploy/bench/`. It does not copy the workload driver. It runs one named scenario, default `hot-spread`, against `https://host.docker.internal:28443`, and writes the report under `deploy/.local/bench/` with a distinct file name so it does not overwrite a Compose report. The client container reaches that URL from the Docker host network path the devcontainer already uses. It does not join a Compose network.

Run `k3d-bench.sh --scenario hot-spread` and `bench-compose.sh --scenario hot-spread`. Both must report the harness success result. A shortened duration is allowed only when the scenario name and the success rule stay the ones P9.1a defined, and the phase note records the overrides. This is T13. Also run `k3d-smoke.sh` and `test-compose.sh`. Both must pass before Phase F.

While both origins work, add a short section to [deploy/README.md](../../../../deploy/README.md): `k3d.sh` is the local cluster, Compose is still the local modulith path, and Compose is transitional. Do not yet rewrite the host runbook or delete Compose instructions. Point to this task for the contract. Do not duplicate the specification.

**Gate E:** Both smokes and both `hot-spread` runs are recorded as actually executed, or the missing ones are named for the maintainer. Neither Compose entry point was removed. Stop for review.

Suggested commit: `P9.1c-E: Run smoke and benchmark on k3d and Compose`

## Phase F - Retire the local Compose entry points and reconcile docs

**Covers:** D6 cutover, P91C-T14, the documentation reconciliation in the specification.

Do not start this phase unless Gate E recorded passing k3d smoke, passing `test-compose.sh`, passing k3d `hot-spread`, and passing `bench-compose.sh`.

Replace the bodies of `test-compose.sh` and `bench-compose.sh` with a refusal that names `deploy/scripts/k3d-smoke.sh` and `deploy/scripts/k3d-bench.sh` and exits non-zero. They must not call `docker compose`. Update tests that execute those scripts so they expect the refusal, and keep tests that cover `deploy.sh`, the host bootstrap, the rehearsal, and the release descriptor.

Search docs for local `docker compose up`, `test-compose.sh`, and `bench-compose.sh`. Point local deploy, smoke, and benchmark at the k3d scripts. Leave every instruction that is about the university host, `deploy.sh`, or the rehearsal on Compose. In particular:

- [deploy/README.md](../../../../deploy/README.md) describes `k3d.sh` as the local deployment and keeps the host runbook link.
- [docs/development/benchmark.md](../../../development/benchmark.md) and [docs/development/production-compose.md](../../../development/production-compose.md) follow that split. Rename the production-compose page only if the old name would claim Compose is still the local path; keep a redirecting stub heading if other docs link to it.
- [docs/development/ai-development-workflow.md](../../../development/ai-development-workflow.md) names `k3d-smoke.sh` as the local smoke gate.
- The P9.1c bullet in [docs/internal/tasks/backlog.md](../backlog.md) describes the local cluster, the side-by-side period, and this cutover, and it names the deferred production checks: host K3s, Flux, the infrastructure repository, GitLab pulls, cert-manager, and the university network and DNS questions.
- [docs/internal/integration/phase-9-foundation.md](../../integration/phase-9-foundation.md) keeps host K3s and Flux as the production target. It states that P9.1c evidenced the local track only. It describes local Compose as retired for developer deploy, smoke, and benchmark, and still present for the current university host until the infrastructure repository replaces that host. Delete the sentences that say P9.1c demonstrates Flux, cert-manager renewal, and the university VM.
- The P9.1a sentence that calls P9.1c the K3s feasibility gate is restated so it does not claim host or Flux evidence. The benchmark's k3d origin is this cutover.

Then run `k3d-smoke.sh` and `k3d-bench.sh --scenario hot-spread` again. Confirm `test-compose.sh` and `bench-compose.sh` exit non-zero without starting a Compose project. Confirm `deploy/host` and `deploy/scripts/deploy.sh` are still present and `deploy.sh` still references the Compose file. This is T14.

**Gate F:** The doc diffs match the list above, T14 is recorded, and no host file was deleted. Stop for the maintainer's acceptance. Do not merge without it.

Suggested commit: `P9.1c-F: Retire local Compose entry points`

## Explicitly not in this plan

Host K3s, the university VM, Flux, creating the infrastructure repository, a Git submodule, GitLab registry pulls, cert-manager installation, NetworkPolicy objects, RabbitMQ, a change to modulith application behavior, and deletion of the host Compose path. `overlays/prod` is only the shape fixture in D7.
