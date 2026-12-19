# P9.1c - Local k3d development cluster

**Status:** Approved. **Plan:** [Implementation plan](plan.md). **Scope:** [P9.1c](../backlog.md#p91---transition-foundation-and-behavioral-baseline).

P9.1c provides a local Kubernetes cluster on which later Phase 9 tasks can deploy services and exercise their communication while the production GitOps track is still open. The cluster is created from the devcontainer with the host Docker daemon, local image builds, and one script. It is not a production platform and it is not evidence that host K3s, Flux, or the university VM work.

The [Phase 9 foundation](../../integration/phase-9-foundation.md#deployment-platform-and-gitops) remains the production target: a single host K3s node, Flux pulling a separate infrastructure repository, and digest-pinned images from the GitLab registry. Local Compose, described in the [deployment guide](../../../../deploy/README.md), keeps running the modulith until the k3d deployment is stable. This task then retires that local stack. It does not replace the production host, and a green local run does not close host K3s, Flux, or the university VM.

## Topology

The local target is one k3d node on the developer machine. Docker Desktop is the only supported host: the devcontainer reaches a port published on the host loopback through `host.docker.internal`. A native Linux Docker daemon is out of scope. The devcontainer builds images in the host dockerd and applies manifests through the published API. Traefik is the edge. It terminates TLS and routes HTTP. `/api` goes to the backend. Every other request goes to a static file server, which does not terminate TLS and does not proxy the API. Probe traffic stays inside the cluster and does not use that ingress.

```mermaid
flowchart TB
  dev["Devcontainer: k3d.sh, docker build, kubectl, curl"]
  dockerd["Host dockerd"]
  proxy["k3d-registry-dockerd, Docker socket, no host port"]
  lb["k3d load balancer 127.0.0.1:18180 and :28443"]
  subgraph node ["k3d, one K3s node"]
    api["K3s API published at 127.0.0.1:16443"]
    ctd["containerd"]
    traefik["Traefik, the edge"]
    static["Static file server"]
    backend["backend ClusterIP"]
    pg[("PostgreSQL PVC")]
    keys[("IAM and Group key PVCs")]
    pclient["probe client"]
    pserver["probe server"]
    pvol[("probe PVC")]
  end
  dev -->|"build and tag dev.sharewise.local/name:dev"| dockerd
  proxy -->|"read local images"| dockerd
  ctd -->|"pull only dev.sharewise.local"| proxy
  dev -->|"https://host.docker.internal:16443"| api
  dev -->|"HTTP :18180 and HTTPS :28443"| lb
  lb --> traefik
  traefik -->|"/api"| backend
  traefik -->|"other paths"| static
  backend --> pg
  backend --> keys
  pclient -->|"http://probe-server.sharewise-probes.svc"| pserver
  pserver --> pvol
```

The production target is a different track. It is one host K3s node, not k3d. Flux reconciles an infrastructure repository. The node pulls digest-pinned images from GitLab. There is no Docker socket and no registry proxy. The public request path has the same application shape: the university boundary, then Traefik as the edge. `/api` goes to the backend. Every other request goes to a static file server. cert-manager provisions the certificate Traefik serves. Probes are not part of this deployment. Later services are additional Deployments behind ClusterIP; this diagram is the modulith that local manifests must be able to become.

```mermaid
flowchart TB
  browser["Browser"]
  edge["University proxy or tunnel"]
  infra["Infrastructure Git repository"]
  flux["Flux"]
  gitlab["GitLab registry, digest-pinned images"]
  cm["cert-manager"]
  subgraph host ["Host K3s, one node"]
    k3s["K3s and containerd"]
    traefik["Traefik, the edge"]
    static["Static file server"]
    backend["backend ClusterIP"]
    pg[("PostgreSQL PVC")]
    keys[("IAM and Group key PVCs")]
  end
  browser --> edge
  edge --> traefik
  traefik -->|"/api"| backend
  traefik -->|"other paths"| static
  backend --> pg
  backend --> keys
  cm -->|"certificate Secret"| traefik
  infra -->|"reviewed manifests"| flux
  flux -->|"reconcile"| k3s
  k3s -->|"digest pull"| gitlab
```

## Starting point

No Kubernetes manifests, cluster launcher, or in-cluster registry exist. Local and host installations both run the Compose stack. The devcontainer shares the Docker daemon and not its network namespace, so its own `127.0.0.1` is not the host. On Docker Desktop, `host.docker.internal` reaches a port published on the host loopback. That is the only supported development host. P9.1a uses the separate network namespace for the benchmark client and explicitly leaves a cluster launcher to this task, describing P9.1c as the K3s feasibility gate.

The approved foundation asks that gate to demonstrate host K3s, Flux, cert-manager, mounted certificates, and the university network before platform-specific infrastructure is committed. This specification narrows the gate. Approving it splits evidence into two tracks and amends only that sequencing. It does not change the production runtime, and a green local run does not close the host, registry-egress, ingress, or DNS-trust questions.

## Architectural solution

### D1 - Local iteration and production GitOps are different tracks

Local development and test deployments live in this repository. Production and production-like deployments live in their own infrastructure repository and are reconciled by Flux. The local cluster is where deployment units and service communication are iterated quickly. Those manifests inform a later production deployment; they are not applied by Flux and they are not a second production implementation.

Workload manifests are ordinary Kubernetes objects. They do not reference k3d, a Docker socket, or Flux types. Cluster creation and the local image proxy stay in the launcher. D7 is where that workload shape lives, including after it moves.

### D2 - One script owns the local cluster

`deploy/scripts/k3d.sh` is the only supported entry point. Operators do not run `k3d`, `kubectl`, or `docker build` themselves to bring this environment up.

| Command | Effect |
| --- | --- |
| `up` | Ensure pinned tools, create the cluster if absent, build every listed image, apply the local manifests, and return only when the probe workloads are ready. |
| `down` | Stop the cluster. Keep its volumes and the local images. |
| `destroy --yes` | Delete the cluster and its volumes. Without `--yes`, refuse. |
| `status` | Report cluster and workload readiness without changing them. |
| `logs` | Show the probe workloads' logs. |

`up` is safe to repeat. A second run against a healthy cluster rebuilds images, reapplies manifests, and does not recreate an existing volume. Failure to become ready exits non-zero and leaves the cluster in place so `status` and `logs` still work. `down` corresponds to Compose `down` without `-v`. `destroy` is the explicit volume deletion.

The script uses the Docker socket the devcontainer already has. It does not start a private dockerd. It writes its kubeconfig under ignored `deploy/.k3d/` and does not create or switch a context in the default kubeconfig. `deploy/scripts/cleanup.sh local` deletes `deploy/.local` and must not delete `deploy/.k3d`. From the devcontainer the API address is `host.docker.internal` and a dedicated host port, never the devcontainer's own loopback and never the Compose or dev-server ports (`18080`, `8443`, `3000`, `8080`) or the devcontainer Postgres port. The cluster name is `sharewise-local-k3d`, distinct from the Compose projects `sharewise-local`, `sharewise-local-smoke*`, and `sharewise-local-bench*`. The script never invokes Docker Compose.

The cluster is one K3s server and no agents. Packaged defaults stay enabled: containerd, CoreDNS, local-path storage, the NetworkPolicy controller, metrics-server, and Traefik. The probes do not use Traefik. A default is turned off only when Docker prevents it, and that exception is recorded rather than hidden. k3d, K3s, kubectl, and the registry proxy are pinned. A missing socket, or a daemon that refuses the privileged K3s container, fails before any apply and says why. The launcher is for a developer's own Docker daemon, the same trust boundary as the existing socket-using Compose tooling.

Pinned `k3d` and `kubectl` client binaries are installed into the devcontainer image. They are not added to GitLab CI images or the production host image. `deploy/scripts/k3d.sh` uses the copies on `PATH` and refuses to run when they are missing or do not match `deploy/k3d/versions.env`. It does not download its own copies. The devcontainer is the only supported place to run it. GitLab does not run this cluster.

### D3 - Local images are built, not pushed

The cluster pulls images through [k3d-registry-dockerd](https://github.com/ligfx/k3d-registry-dockerd), pinned by digest. The proxy container mounts the host Docker socket and is not published on a host port. `up` builds each listed image with `docker build` and tags it `dev.sharewise.local/<name>:dev`. It does not push to a registry and it does not import images with `k3d image import`. A rebuild must change the bytes the running container executes. Pull-always on an unchanged pod template is not that change. The running container reports its own build id, and that is what `up` waits for.

`dev.sharewise.local` is not a public registry. A name under that host which this checkout did not build is not fetched from anywhere else, including by the registry proxy. The proof is a pull that fails while upstream registries are unreachable. Packaged K3s images may still come from their usual registries. The proxy and the socket mount are lab machinery. They are not represented in workload manifests and are not part of the production image contract. Production continues to mean a GitLab digest, pulled by the node's own containerd, configured in the infrastructure repository. This task does not prove digest pulls through the proxy. A disposable smoke or benchmark run uses its own image tags, so it cannot change the image the long-lived stack is running.

The build list is data next to the manifests, not a pair of names hardcoded only inside the script. The probe phase registers two probe images. D6 adds the modulith images as further rows in that same list. A task after P9.1c adds an image by extending the list and adding a workload that uses the same tag convention. It does not add a second launcher.

### D4 - Two probes establish the communication and volume contract

The applied tree is a dedicated namespace containing two Deployments. The server writes a random marker onto a persistent volume the first time that file is absent, and it never overwrites an existing marker from the image. It serves that marker over plaintext HTTP. A separate build id in the image is how a rebuild is observed. The client reads the marker through the server's cluster DNS name. It does not use a host port, a pod IP, or an address outside the cluster. That DNS name is the communication contract later services reuse.

Replacing the server pod keeps the volume and the marker. Stopping the cluster and starting it again keeps the marker. Destroying the cluster removes it, so the next `up` creates a different marker.

Plaintext between the probe workloads is the foundation's explicit isolated local profile. A ready probe does not imply cert-manager or unattended renewal. The modulith ingress in D6 may still use a self-signed certificate. The only NetworkPolicy in this task denies traffic for the key-init Jobs. This task does not claim general network isolation.

### D5 - What a later P9 task may assume

A later task may add a locally built image and a workload to this cluster and call another workload at `http://<service>.<namespace>.svc.cluster.local`. It may rely on a local-path volume surviving pod replacement and `down`/`up`. It may not rely on Flux, a GitLab pull, a production hostname, cert-manager, general NetworkPolicy, or more than one node. Until the D6 cutover, the modulith smoke and the P9.1a benchmark keep a working Compose origin. After that cutover they run only on this cluster, each against a disposable namespace rather than the long-lived developer stack.

### D6 - Run k3d beside Compose, then retire the local stack

Local Compose is how the modulith is deployed, smoked, and benchmarked today. It is not a second platform this task keeps. The Compose files under `deploy/`, `deploy/scripts/test-compose.sh`, and `deploy/scripts/bench-compose.sh` stay in place and keep passing while the same modulith is brought up on the cluster. The k3d path never stops, recreates, or deletes those Compose projects or their volumes, and its published ports stay clear of them so both can be up together.

The cluster then runs the modulith those scripts already know: the static frontend, the Spring Boot backend, and PostgreSQL on a local-path volume. The devcontainer reaches that stack through the packaged Traefik ingress. Traefik is the edge: it terminates TLS and routes HTTP. `/api` goes to the backend. Everything else goes to a static file server. That server does not terminate TLS and does not proxy. It does not have to be the Compose frontend image or that image's entrypoint. Compose keeps its current edge, including its 421 responses.

The edge keeps the properties the backend already depends on. Cleartext HTTP on the public host redirects to the same path on HTTPS. An unknown host or a forged `Host` is not served as the application. A certificate name that is not the public host is not presented as that host. The backend observes the public scheme, host, and port of the connection the edge accepted, and a client-supplied forwarding header cannot change that. The current body limit and the `no-store` behavior on `/api` remain. Do not change the backend's origin filter. One certificate covers the public host for both the long-lived stack and any ephemeral route. The served certificate is the one that was issued for that route. The local certificate may be self-signed, as the Compose bootstrap is. That fixture is not cert-manager and does not close production TLS. Images for the long-lived stack are local builds under the D3 tag convention.

Database passwords and TLS material are created only when the database volume does not already exist. A later `up` does not replace a Secret that already exists. If that Secret is missing while the database volume remains, `up` fails instead of rotating the password. Initialization is resumable until the database and the key volumes have both completed once. After that, a missing half is a failure, not a new signer. Keys that survive do not require the old database when that volume is gone. An explicit reset deletes the database and the key volumes together. The key-init Pods keep the Compose constraints: a read-only root filesystem, no capability except `CHOWN`, no ServiceAccount token, and no network. `up` does not start the backend or the edge until the database is ready and the key Jobs have succeeded.

Smoke and benchmark gain a k3d origin and no new scenarios. Neither run uses the long-lived `sharewise` namespace, its volumes, or its image tags, and the two runs do not share published ports. Each run creates a namespace with its own database and key volumes, exercises it through its own published ingress, and deletes that namespace and those volumes afterward. The HTTP smoke and the benchmark each get a transport adapter. Pointing a Compose-only client at a new URL is not that adapter. The authorization fixture is exercised on a private HTTPS path. The published edge cannot reach it, and the published route still serves the normal modulith when the fixture is removed. The checks `test-compose.sh` already makes, and the named P9.1a scenarios, stay the assertions. A rejected host need not use nginx's 421. Both origins pass before any local Compose file is removed. The cutover then removes that local stack and the scripts and docs that present it as the way to deploy, smoke, or benchmark on a developer machine. The k3d origin is the one that remains. The modulith's application behavior does not change.

`deploy/host`, `deploy/scripts/deploy.sh`, and the rehearsal of the university host are outside this cutover. They deploy the current VM. Replacing them belongs to the infrastructure repository and host K3s.

### D7 - One Kustomize tree, applied two ways

The modulith topology is one Kustomize base and two overlays. An overlay does not auto-merge. Its `kustomization.yaml` names the base and lists every change. Anything it does not mention comes from the base unchanged.

Until the infrastructure repository exists, that tree is `deploy/cluster/` in this repository. `base/` holds the Namespace, the backend and static-server Deployments and ClusterIP Services, the Traefik HTTP routes, the PostgreSQL StatefulSet, the key Jobs and volumes, and the key-init network deny. Those objects mount Secrets and key volumes by name. The base contains neither the bytes, nor a GitLab `imagePullSecret`, nor a Flux object, nor a ServiceMonitor. `overlays/local/` sets the local image tags and the `host.docker.internal` settings. The build id that triggers a rollout is applied at `up` and is not committed. `overlays/prod/` is a shape fixture: a placeholder digest, `IfNotPresent`, the hostname `prod.invalid`, and a cert-manager Certificate that writes the TLS Secret the edge uses. Nobody applies `overlays/prod`.

Host ports, Service ports, and container ports are three different numbers. An added Traefik entrypoint does not reuse a port the packaged chart already listens on. The long-lived stack is published on `127.0.0.1:18180` and `127.0.0.1:28443`. Smoke and benchmark publish on other host ports and never on those. Nothing is published on `0.0.0.0`.

`k3d.sh` applies whatever `overlays/local/` is on disk, including an uncommitted branch. It does not install Flux. The long-lived `sharewise` namespace is the developer stack. Smoke and benchmark are not clients of it. Each uses a dev-only overlay outside `deploy/cluster/`, applied into its own namespace and then removed. Probes stay under `deploy/k3d/` and are not part of this tree.

Rendering `overlays/local` and `overlays/prod` must match once images, pull policy, the ConfigMap bodies, Secret material, and the Certificate are ignored. That comparison is how the two environments are kept from drifting. This task does not create the infrastructure repository and does not add a submodule. When that repository is created, `deploy/cluster/` moves once to `apps/sharewise/` there and this repository does not keep a copy. `k3d.sh` then takes a sibling checkout and applies `apps/sharewise/overlays/local`. Flux, from `clusters/prod` in that other repository, applies `apps/sharewise/overlays/prod` from the `main` commit it has reconciled. It never reads the developer's working tree.

## Acceptance requirements

The live rows are operator runs against a Docker daemon that allows privileged containers. They are not GitLab CI. Daemon-free rows join the existing deployment-contract tests under `deploy/tests` and do not require a daemon. Evidence identifies the revision and does not treat a unit test as a running cluster.

| ID | Scenario and setup | Expected outcome and evidence |
| --- | --- | --- |
| P91C-T01 | No `sharewise-local-k3d` cluster. Run `up`. | Both probe images are built locally and tagged `dev.sharewise.local/<name>:dev`. There is no registry push. Both workloads become ready. The client observes the server's marker via the Service DNS name. Live run. |
| P91C-T02 | Cluster from T01. Change the server image's build id, not the volume marker, and run `up` again. | The running container reports the new build id. The volume marker is unchanged. No push and no image import. Live run. |
| P91C-T03 | Cluster from T02. Delete only the server pod. | The volume remains. The replacement pod serves the same marker and its boot count increased. Live run. |
| P91C-T04 | Cluster from T03. `down`, then `up`. | The cluster is stopped rather than deleted, then started. The same marker is still served. Live run. |
| P91C-T05 | `destroy` without `--yes`, then `destroy --yes`, then `up`. | The first command changes nothing. The second removes the cluster and volume. The following `up` serves a different marker. Live run. |
| P91C-T06 | Healthy cluster. Run `up` again without changing sources. | The command completes successfully and the existing volume is not replaced. Live run. |
| P91C-T07 | Inspect the applied workloads, the launcher config, and the host's published ports. | Pods use `dev.sharewise.local` tags and `imagePullPolicy: Always`. Workload manifests contain no k3d or Flux types. The proxy is not published on a host port. The API port avoids the reserved ports in D2. Daemon-free inspection of fixtures plus a live port check. |
| P91C-T08 | Run `status` and `logs` from the devcontainer. | Both use the launcher kubeconfig through `host.docker.internal` and work without the operator exporting a kubeconfig or calling `kubectl`. Live run. |
| P91C-T09 | Invoke the script with no usable Docker socket, with fake `docker`, `k3d`, and `kubectl` on `PATH`. | Non-zero exit, a message that names the missing socket, and none of those fakes was executed. Daemon-free. |
| P91C-T10 | Unit-test the cluster name, the destructive-command guard, the image-list parser, and the reserved-port check. | `sharewise-local`, smoke, and bench project names are rejected as the k3d cluster name. `destroy` without `--yes` is rejected. A list row becomes `dev.sharewise.local/<name>:dev`. The reserved ports are rejected. No daemon. |
| P91C-T11 | The local Compose stack is running. Run k3d `up`. | Compose containers and volumes are unchanged. The k3d ports do not collide with the Compose ports. Live run. |
| P91C-T12 | Probe cluster from T01. Deploy the modulith on that cluster from local builds. | Frontend, backend, and PostgreSQL become ready. Health and the front page succeed through the cluster ingress from the devcontainer. `test-compose.sh` still passes. Live run. |
| P91C-T13 | A fresh k3d namespace, not the long-lived developer stack. Run one named P9.1a scenario on that origin, and run the same scenario through `bench-compose.sh`. | The k3d scenario completes with the harness success result against its own ingress, then its namespace and volumes are gone. The Compose benchmark still completes that scenario against its own project. Live run. |
| P91C-T14 | T12 and T13 have passed. Remove the local Compose stack. | `test-compose.sh` and `bench-compose.sh` no longer start Compose. The k3d smoke and the same benchmark scenario pass. `deploy/host` and `deploy/scripts/deploy.sh` are still present. Live run. |
| P91C-T15 | Render `overlays/local` and `overlays/prod`. | After images, pull policy, ConfigMap bodies, Secret material, and the Certificate are removed, the remaining documents match. `overlays/prod` contains `prod.invalid` and is not applied. The static server does not terminate TLS or proxy the API. The edge routes `/api` to the backend and uses the Certificate's Secret. No document is a Flux custom resource. Daemon-free render with the pinned kubectl. |

## Documentation reconciliation

Implementation updates the steady-state developer docs after the behavior exists. While both origins work, the [deployment guide](../../../../deploy/README.md) documents both entry points and states that local Compose is transitional. At the D6 cutover it describes only the k3d script for local deploy, smoke, and benchmark. It points here for the task contract and does not duplicate it.

Approval of this specification is what authorizes the shared-contract edits. They land with that documentation reconciliation, worded as the current split rather than as a changelog:

- The P9.1c backlog entry describes the local cluster, the side-by-side modulith period, and the local Compose cutover, and it names the deferred production checks.
- The Phase 9 foundation's platform section keeps host K3s and Flux as the production target, states that P9.1c evidences the local track, and describes local Compose as transitional until the k3d smoke and benchmark replace it.
- The P9.1a statement that P9.1c is the K3s feasibility gate is restated so it does not claim host or Flux evidence this task does not produce. The benchmark's later k3d origin is this task's D6 cutover.

## Explicitly deferred

Host K3s, the university VM, a native Linux Docker host, Flux, the infrastructure repository, GitLab registry pulls and credentials, cert-manager and any TLS beyond the local self-signed ingress fixture, NetworkPolicies other than the key-init deny, public ingress, the parent-domain cookie assessment, a resource budget for the full system, RabbitMQ, and any change to modulith application behavior. The production host path in `deploy/host` and `deploy/scripts/deploy.sh` stays. Retiring it is not part of the local Compose cutover.
