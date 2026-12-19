# P9.1c - Local k3d development cluster

**Status:** Proposed for review. **Scope:** [P9.1c](../backlog.md#p91---transition-foundation-and-behavioral-baseline). No implementation plan until this specification is approved.

P9.1c provides a local Kubernetes cluster on which later Phase 9 tasks can deploy services and exercise their communication while the production GitOps track is still open. The cluster is created from the devcontainer with the host Docker daemon, local image builds, and one script. It is not a production platform and it is not evidence that host K3s, Flux, or the university VM work.

The [Phase 9 foundation](../../integration/phase-9-foundation.md#deployment-platform-and-gitops) remains the production target: a single host K3s node, Flux pulling a separate infrastructure repository, and digest-pinned images from the GitLab registry. Compose remains the local modulith adapter described in the [deployment guide](../../../../deploy/README.md). This task does not replace either one.

## Starting point

No Kubernetes manifests, cluster launcher, or in-cluster registry exist. Local and host installations both run the Compose stack. The devcontainer shares the Docker daemon and not its network namespace, so a process inside the devcontainer cannot treat the daemon host's loopback as its own. P9.1a uses that constraint for the benchmark client and explicitly leaves a cluster launcher to this task, describing P9.1c as the K3s feasibility gate.

The approved foundation asks that gate to demonstrate host K3s, Flux, cert-manager, mounted certificates, and the university network before platform-specific infrastructure is committed. This specification narrows the gate. Approving it splits evidence into two tracks and amends only that sequencing. It does not change the production runtime, and a green local run does not close the host, registry-egress, ingress, or DNS-trust questions.

## Architectural solution

### D1 - Local iteration and production GitOps are different tracks

Local development and test deployments live in this repository. Production and production-like deployments live in their own infrastructure repository and are reconciled by Flux. The local cluster is where deployment units and service communication are iterated quickly. Those manifests inform a later production deployment; they are not applied by Flux and they are not a second production implementation.

Workload manifests are ordinary Kubernetes objects. They do not reference k3d, a Docker socket, or Flux types. Cluster creation and the local image proxy stay in the launcher, so the workload shape can move to the infrastructure repository without taking the lab runtime with it.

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

The script uses the Docker socket the devcontainer already has. It does not start a private dockerd. It writes its kubeconfig under ignored `deploy/.local/k3d/` and does not replace the default kubeconfig. From the devcontainer the API address is `host.docker.internal` and a dedicated host port, never the devcontainer's own loopback and never the Compose or dev-server ports (`18080`, `8443`, `3000`, `8080`) or the devcontainer Postgres port. The cluster name is `sharewise-local-k3d`, distinct from the Compose projects `sharewise-local`, `sharewise-local-smoke*`, and `sharewise-local-bench*`. The script never invokes Docker Compose.

The cluster is one K3s server and no agents. Packaged defaults stay enabled: containerd, CoreDNS, local-path storage, the NetworkPolicy controller, metrics-server, and Traefik. The probes do not use Traefik. A default is turned off only when Docker prevents it, and that exception is recorded rather than hidden. k3d, K3s, kubectl, and the registry proxy are pinned. A missing socket, or a daemon that refuses the privileged K3s container, fails before any apply and says why. The launcher is for a developer's own Docker daemon, the same trust boundary as the existing socket-using Compose tooling.

Pinned `k3d` and `kubectl` binaries are installed into `deploy/.local/k3d/` on first use so the devcontainer image and CI do not gain a cluster toolchain. GitLab does not run this cluster.

### D3 - Local images are built, not pushed

The cluster pulls images through [k3d-registry-dockerd](https://github.com/ligfx/k3d-registry-dockerd), pinned by digest. The proxy container mounts the host Docker socket and is not published on a host port. `up` builds each listed image with `docker build` and tags it `dev.sharewise.local/<name>:dev`. It does not push to a registry and it does not import images with `k3d image import`. Workloads reference that tag with `imagePullPolicy: Always`, so the next pod created after a rebuild runs the new build.

`dev.sharewise.local` is not a registry that exists on the network. A name under that host fails closed when the proxy does not have the image, instead of falling through to Docker Hub. The proxy and the socket mount are lab machinery. They are not represented in workload manifests and are not part of the production image contract. Production continues to mean a GitLab digest, pulled by the node's own containerd, configured in the infrastructure repository. This task does not prove digest pulls through the proxy; that path is a known weak point of the proxy and is outside the local track.

The build list is data next to the manifests, not a pair of names hardcoded only inside the script. This task registers two probe images. A later task adds an image by extending that list and adding a workload that uses the same tag convention. It does not add a second launcher.

### D4 - Two probes establish the communication and volume contract

The applied tree is a dedicated namespace containing two Deployments. The server stores a marker on a persistent volume and serves it over plaintext HTTP. The client reads that marker through the server's cluster DNS name. It does not use a host port, a pod IP, or an address outside the cluster. That DNS name is the communication contract later services reuse.

Replacing the server pod keeps the volume and the marker. Stopping the cluster and starting it again keeps the marker. Destroying the cluster removes it.

Plaintext inside this cluster is the foundation's explicit isolated local profile. cert-manager, certificate mounts, and renewal are not part of this task and are not implied by a ready cluster. The NetworkPolicy controller remains installed and unused. This task does not claim network isolation.

### D5 - What a later P9 task may assume

A later task may add a locally built image and a workload to this cluster and call another workload at `http://<service>.<namespace>.svc.cluster.local`. It may rely on a local-path volume surviving pod replacement and `down`/`up`. It may not rely on Flux, a GitLab pull, a production hostname, cert-manager, NetworkPolicy, or more than one node. The modulith smoke and the P9.1a benchmark stay on Compose.

## Acceptance requirements

The live rows are operator runs against a Docker daemon that allows privileged containers. They are not GitLab CI. Daemon-free rows join the existing deployment-contract tests under `deploy/tests` and do not require a daemon. Evidence identifies the revision and does not treat a unit test as a running cluster.

| ID | Scenario and setup | Expected outcome and evidence |
| --- | --- | --- |
| P91C-T01 | No `sharewise-local-k3d` cluster. Run `up`. | Both probe images are built locally and tagged `dev.sharewise.local/<name>:dev`. There is no registry push. Both workloads become ready. The client observes the server's marker via the Service DNS name. Live run. |
| P91C-T02 | Cluster from T01. Change the marker source, run `up` again. | The client observes the new marker. No push and no image import. Live run. |
| P91C-T03 | Cluster from T02. Delete only the server pod. | The volume remains. The replacement pod serves the marker from T02. Live run. |
| P91C-T04 | Cluster from T03. `down`, then `up`. | The cluster is stopped rather than deleted, then started. The marker from T02 is still served. Live run. |
| P91C-T05 | `destroy` without `--yes`, then `destroy --yes`, then `up`. | The first command changes nothing. The second removes the cluster and volume. The following `up` serves the image's original marker, not the T02 marker. Live run. |
| P91C-T06 | Healthy cluster. Run `up` again without changing sources. | The command completes successfully and the existing volume is not replaced. Live run. |
| P91C-T07 | Inspect the applied workloads, the launcher config, and the host's published ports. | Pods use `dev.sharewise.local` tags and `imagePullPolicy: Always`. Workload manifests contain no k3d or Flux types. The proxy is not published on a host port. The API port avoids the reserved ports in D2. Daemon-free inspection of fixtures plus a live port check. |
| P91C-T08 | Run `status` and `logs` from the devcontainer. | Both use the launcher kubeconfig through `host.docker.internal` and work without the operator exporting a kubeconfig or calling `kubectl`. Live run. |
| P91C-T09 | Invoke the script with no usable Docker socket. | Non-zero exit, a message that names the missing socket, and no cluster created. Daemon-free test with the socket path overridden. |
| P91C-T10 | Unit-test the cluster name, the destructive-command guard, the image-list parser, and the reserved-port check. | `sharewise-local`, smoke, and bench project names are rejected as the k3d cluster name. `destroy` without `--yes` is rejected. A list row becomes `dev.sharewise.local/<name>:dev`. The reserved ports are rejected. No daemon. |

## Documentation reconciliation

Implementation updates the steady-state developer docs after the behavior exists. The [deployment guide](../../../../deploy/README.md) gains a short local-cluster section: what the script does, the Docker-outside-of-Docker address rule, and the plaintext local profile. It points here for the task contract and does not duplicate it.

Approval of this specification is what authorizes the shared-contract edits. They land with that documentation reconciliation, worded as the current split rather than as a changelog:

- The P9.1c backlog entry describes the local cluster and names the deferred production checks.
- The Phase 9 foundation's platform section keeps host K3s and Flux as the production target and states that P9.1c evidences only the local track.
- The P9.1a statement that P9.1c is the K3s feasibility gate is restated so it does not claim host or Flux evidence this task does not produce.

## Explicitly deferred

Host K3s, the university VM, Flux, the infrastructure repository, GitLab registry pulls and credentials, cert-manager and any TLS inside the cluster, NetworkPolicy rules, public ingress, the parent-domain cookie assessment, a resource budget for the full system, RabbitMQ, PostgreSQL, ShareWise application images, and any change to Compose, the benchmark, or application behavior.
