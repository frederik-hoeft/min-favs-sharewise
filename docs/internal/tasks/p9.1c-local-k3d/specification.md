# P9.1c - Local k3d development cluster

**Status:** approved. **Plan:** [Implementation plan](plan.md). **Scope:** [P9.1c](../backlog.md#p91---transition-foundation-and-behavioral-baseline).

This is the historical local-cluster contract. The approved [P9.1c production specification](../p9.1c-production/specification.md) extends it with released-image staging, a nested infrastructure checkout, Flux and native K3s cutover; the production transition supersedes the deferred choices about the final manifest location and continuing Compose support. The H1 scope revision also supersedes the alternate application SUT checkout requirement (including T13); smoke and benchmark use the same application checkout as their tools, with a compatible explicit infra checkout after transfer. Other local isolation and behavior contracts remain.

P9.1c establishes a Kubernetes development environment for the transition from the modulith to independently deployed services. Developers build application images from their working tree, deploy them on a local k3d cluster and exercise communication between workloads. The existing modulith is the first application deployment on that cluster. Once its smoke and benchmark run successfully on k3d, local Compose is retired as a supported development environment.

The [Phase 9 foundation](../../integration/phase-9-foundation.md#deployment-platform-and-gitops) defines the separate production target: host K3s, Flux and a GitLab-backed release workflow. P9.1c establishes local feasibility only. The suitability of the university host, production networking, certificate management and GitOps deployment still needs to be established before that platform is adopted.

## Topology

The proposed local topology is a single k3d node driven from the devcontainer through the host Docker daemon. The initial image delivery approach uses a registry proxy to make locally built images available to the node. Traefik terminates HTTPS and routes API requests to the backend; the frontend serves exported static content. The probe workloads demonstrate Kubernetes Service discovery and persistent storage independently of the application ingress.

```mermaid
flowchart TB
  dev["Devcontainer: k3d.sh, docker build, kubectl, curl"]
  dockerd["Host dockerd"]
  proxy["k3d-registry-dockerd, Docker socket, 127.0.0.1:15000"]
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
  proxy -->|"resolve image in host daemon"| dockerd
  ctd -->|"pull dev.sharewise.local images"| proxy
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

The intended production topology uses one host K3s node, Flux, digest-pinned images from GitLab and certificates provisioned by cert-manager. It shares the application-facing routing model with local development. The university ingress boundary, deployed transport security and GitOps reconciliation remain subject to the separate production feasibility gate.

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

The [deployment guide](../../../../deploy/README.md) describes the existing Compose deployment, shared by local development and the university host. The devcontainer shares the Docker daemon but has its own network namespace. The intended k3d setup uses Docker Desktop and accesses loopback-published host ports through `host.docker.internal`; Phase 0 establishes whether that connection works with a verified API certificate. Native Linux Docker hosts are outside this task.

The earlier P9.1c feasibility gate in the foundation and P9.1a covered both local iteration and the university deployment. This specification proposes separating those gates so work on the service topology can proceed locally. Production feasibility remains open and must be recorded separately in the shared planning documents.

## Architectural solution

### D1 - Local iteration and production GitOps are different tracks

Developers apply workload manifests from their working tree, including uncommitted changes. Cluster provisioning and local image delivery belong to the development launcher. The workloads use ordinary Kubernetes resources and configuration contracts; they do not depend on the Docker socket, k3d or Flux.

The production track will reconcile a reviewed infrastructure repository through Flux and pull released images by digest. D7 defines how the local workload tree prepares for that transition without maintaining two independent application topologies.

### D2 - Local cluster lifecycle

`deploy/scripts/k3d.sh` manages the development cluster from the devcontainer. The operator does not need to invoke Docker, k3d or kubectl directly for routine deployment.

| Command | Effect |
| --- | --- |
| `up` | Create or start the cluster, build and deploy the current workloads, and wait for readiness. This covers the probes initially and the modulith after D6. |
| `down` | Stop the cluster while retaining its persistent data and local images. |
| `destroy --yes` | Delete the development cluster and its persistent data. Refuse without `--yes`. |
| `status` | Report cluster and workload readiness. |
| `logs` | Provide logs for the deployed workloads, including failed or incomplete startup. |

Repeated `up` preserves existing persistent data and deploys the current working tree, including changed images and workload configuration. An unsuccessful build, apply or readiness check exits non-zero. The cluster remains available for diagnosis if it was created. Destructive recovery requires an explicit operator action. The launcher scopes operations to the named development cluster and does not modify Compose projects or the user's default kubeconfig.

Use the existing host Docker socket and pinned versions of k3d, K3s and kubectl. Install the client tools on the devcontainer's `PATH`; the launcher checks their versions and does not download tools at runtime. The devcontainer does not run its own Docker daemon or require privileged mode. K3s itself requires the host daemon to permit its privileged node container. An absent socket, unavailable daemon or rejected node creation fails with an actionable diagnostic before applying workloads. Prefer the packaged K3s defaults, including Traefik, CoreDNS, ServiceLB, local-path storage, metrics-server and the NetworkPolicy controller. A necessary deviation must be justified and reviewed before dependent work proceeds.

The following identifiers and host bindings define the initial local profile. Kubernetes Service and container ports are implementation details and need not equal the host ports.

| Setting | Value |
| --- | --- |
| Cluster name; server / agent count | `sharewise-local-k3d`; 1 / 0 |
| API binding; API server URL | `127.0.0.1:16443`; `https://host.docker.internal:16443` |
| Local cluster state | Ignored `deploy/.k3d/`, including `kubeconfig` |
| Client tool version file | `deploy/k3d/versions.env` |
| Probe namespace; Service | `sharewise-probes`; `probe-server` |
| Developer namespace | `sharewise` |
| Developer HTTP and HTTPS bindings | `127.0.0.1:18180`, `127.0.0.1:28443` |
| Disposable HTTP and HTTPS bindings | `127.0.0.1:18181`, `127.0.0.1:28445` |
| Application host; developer IAM issuer | `localhost`; `https://localhost:28443` |
| Local image build list | `deploy/k3d/images.txt` |
| Registry proxy binding | `127.0.0.1:15000` |

The application hostname is `localhost`, matching Compose, so a browser on the Docker host opens `https://localhost:28443`. The Dev Container is on a different network namespace: it reaches those loopback-published ports at `host.docker.internal` while Host, SNI and the IAM issuer stay `localhost`. The cluster API remains `https://host.docker.internal:16443`. Cookies are hostname-scoped, not port-scoped; use a separate browser profile while Compose `https://localhost:8443` and k3d `https://localhost:28443` both run.

The application bindings are loopback-only on the Docker host. The API and application ports must not conflict with the devcontainer or Compose ports (`3000`, `8080`, `15432`, `18080`, `8443`, `18443`, `18444`, `28080`, `28081`). Compose cleanup leaves `deploy/.k3d/` intact. The cluster and its credentials belong to the local developer's trusted environment; no cluster deployment runs in GitLab CI.

### D3 - Images from the working tree

The launcher builds a declared set of application images from the selected checkout and makes them available to the cluster. `up` succeeds only if the intended build is running; a failed build or a stale image must not be reported as a successful deployment. The exact rollout and image identity mechanism is left to implementation. The probes provide separate observable build and persistent-data identities for testing this contract.

The preferred implementation is [k3d-registry-dockerd](https://github.com/ligfx/k3d-registry-dockerd), pinned by digest, with the host Docker socket mounted only in the proxy. k3d's registry-use parser requires exactly one published container port, so that proxy is bound on loopback as `127.0.0.1:15000` and is not published on all interfaces. Application images use `dev.sharewise.local/<name>:dev` for the developer stack, with separate tags for disposable deployments. Configure the mirror for `dev.sharewise.local` only. Packaged K3s images and build dependencies retain their normal registry access. The proxy may attempt an upstream pull for a missing image; preventing arbitrary external image pulls is outside the local MVP. The launcher therefore requires successful local builds before deploying their references and verifies the expected image identity. A failed build must never fall back to a previously tagged image.

The expected workflow requires neither pushing application images to an external registry nor manually importing them. Phase C verifies image delivery on Docker Desktop, including rebuilds. If the proposed proxy cannot reliably deliver the intended builds, revisit that choice before deploying the modulith. A later P9 task extends the image list and workload manifests without introducing another cluster launcher. The production image contract remains a digest-pinned release from GitLab.

### D4 - Service communication and persistent storage

Two probe Deployments establish the local communication and storage contracts. The server initializes a random marker on a persistent volume only when the marker does not exist, and serves it over HTTP. Its image has a separate observable build identifier. The client reads the marker via the server's Kubernetes Service DNS name.

Pod replacement and `down` followed by `up` retain the marker. Destroying the cluster removes its volume, so a fresh cluster produces a different marker. Updating the image changes the observed build identity without changing the persistent marker.

Plaintext communication is permitted in the trusted local development profile defined by the foundation. The probes do not establish production transport security, certificate renewal or isolation between arbitrary workloads.

### D5 - What a later P9 task may assume

After probe acceptance, another task can deploy a locally built image, discover a Service via Kubernetes DNS and use local-path persistent storage on a single node. After modulith acceptance, it can also reuse the application ingress and disposable test deployment. Production registry access, transport security, GitOps, multi-node behavior and general network isolation are separate concerns.

### D6 - Modulith deployment and local Compose cutover

#### Application ingress

The k3d cluster runs the existing Spring Boot modulith, PostgreSQL and static frontend alongside the Compose deployment. Traefik terminates TLS and routes the existing API namespace to the backend. The static server serves frontend routes and assets without proxying API requests or terminating TLS. Reuse the frontend build and application Dockerfiles where practical; the static serving configuration need not use the Compose nginx entrypoint.

The application is served on the configured HTTPS origin. HTTP redirects to the corresponding HTTPS URL, including its published port, path and query. Requests for an unrecognized host must not reach the application. The backend receives the accepted public scheme, host and port; request headers supplied by the client cannot override that origin. The existing origin and CSRF checks, request body limit, API `no-store` policy and static route behavior remain effective. The two ingress implementations need not return identical rejection or redirect status codes where the existing application contract does not require them.

The local TLS certificate covers the application hostname and is trusted explicitly by test clients. It may be self-signed. Use a common certificate for the developer and disposable routes, which share the same hostname. TLS material has its own lifecycle: replacing or renewing an ingress certificate does not require a database reset or signing key rotation. Automatic renewal and production trust are deferred. Only the intended local ingress and cluster API are published on the host; the database and backend have no direct host-published service.

#### Persistent state and initialization

Database data, database credentials and IAM/Groups signing keys belong to a deployment. Ordinary redeployments and restarts preserve them. Generate database credentials for a new database and retain those credentials for the life of its data. A missing or inconsistent credential for an existing database is an error. Do not silently replace it or reinitialize the database.

Initialize signing keys for a fresh deployment using the existing key provisioning contract. Subsequent deployments use the existing key material. If key material is missing or incomplete for an established deployment, fail with a diagnostic rather than generating a replacement signer. The signing key lifecycle does not depend on database volume existence. If an established deployment loses part of its persistent state, report the loss and require explicit recovery or reset. A destructive application reset clears the database, its credentials and signing key volumes together; ingress TLS need not be reset.

Fresh initialization must either be safely repeatable after an interruption or fail with a diagnosis and a documented explicit reset path. Automatic recovery from arbitrary partial loss or corruption is not an MVP requirement. The backend is admitted to service only after the database and required key material are ready. Keep the existing key-init security properties: read-only root filesystem, only necessary capabilities, no ServiceAccount token and no network access. Application workloads do not need Kubernetes API credentials.

#### Disposable smoke and benchmark deployments

The local smoke and the [P9.1a benchmark](../p9.1a-modulith-reference/specification.md) gain a k3d deployment origin. Each execution owns a fresh namespace, database, credentials, signing keys and image tags. Neither can mutate the developer stack or reuse another run's data. Smoke and benchmark share the dedicated disposable host port pair sequentially. A concurrent run or a retained deployment occupying that ingress must cause a clear refusal rather than being overwritten or deleted. Cleanup is scoped to the run that created the resources and removes its persistent volumes. Retention for diagnosis or explicit inspection is permitted; a subsequent run must not mistake retained resources for a fresh stack.

Preserve the existing smoke's application assertions and the benchmark's scenario, accounting, failure and report contracts. Adapt deployment and HTTPS transport rather than duplicating the workload logic. The smoke exercises the application via the published ingress; the authorization fixture uses a separate private HTTPS path and is never reachable through the shared application ingress. A manual browser fixture, if retained, requires an explicit isolated local access path. The automated fixture and benchmark clients have no application secrets, data volumes, Docker socket or Kubernetes API credentials. Keep the test clients confined to the intended HTTP interface, including preventing direct database access. Namespace separation alone is insufficient to provide this property. Prefer a simple isolated client arrangement; add narrowly scoped network policy if it is needed. General cluster-wide network isolation is outside this task.

The benchmark harness owns scenario execution, reports and teardown. It continues to support selecting a compatible system-under-test checkout: images and workload configuration come from that checkout, and the report records its actual revision, dirty state, launcher, parameters and results. The k3d origin requires a revision with compatible cluster manifests and application/session contracts; earlier Compose-only revisions need not be supported after cutover. The harness must diagnose incompatible revisions rather than silently benchmarking its own tree or an existing deployment.

#### Cutover

Local Compose deploy, smoke and benchmark remain supported until the k3d paths pass the corresponding acceptance gates. Bring the old local stack down without automatically deleting retained development data, then retire its developer entry points and reconcile the documentation. The university host remains on its current Compose deployment, including its scripts, release tooling and rehearsal. This task does not migrate that host or change application behavior.

### D7 - One Kustomize tree, applied two ways

Keep the application workload topology in a shared Kustomize base under `deploy/cluster/`. The base expresses the backend, static frontend, PostgreSQL, key provisioning, Services, persistence and ingress routing relationships. Reference Secrets by name; keep actual Secret material and kubeconfig out of Git. The local overlay supplies local images, public origin settings, TLS references and other runtime configuration. The production overlay supplies placeholder digest references, the production-shaped hostname `prod.invalid` and a cert-manager Certificate for the ingress TLS Secret, without registry credentials. It is a render-only fixture; its dependencies, credentials and actual deployment on host K3s are deferred.

Both overlays must preserve the same application topology and resource ownership: workload roles, Service targets, API and frontend routing, persistent data and signing key responsibilities, and Secret references appropriate to those roles. Compare the rendered topology and these contracts, allowing explicit differences in image references and pull policy, environment-specific configuration, hostnames, issuers, ports and certificate provisioning. Byte-for-byte manifest equivalence is neither necessary nor sufficient. Do not ignore arbitrary differences that would change the application topology. Probes and disposable deployment machinery live outside this shared tree.

When the infrastructure repository is created, move the workload tree there rather than maintaining copies in both repositories. The local launcher will then apply the local overlay from a sibling checkout; Flux will reconcile the production overlay from the infrastructure repository's approved revision. This move and the production controllers are outside P9.1c.

## Acceptance requirements

The following rows establish the local MVP. Live evidence comes from Docker Desktop with the required daemon permissions; daemon-free checks join the existing deployment-contract tests under `deploy/tests`. Record the tested revision, commands and observed outcomes. A mock, skipped command or render alone is not evidence that a workload ran.

| ID | Scenario and setup | Expected outcome and evidence |
| --- | --- | --- |
| P91C-T01 | No development cluster; run `up`. | The locally built probes become ready, and the client observes the server's marker via Service DNS. Live. |
| P91C-T02 | Change the server image's build identity and repeat `up`. | The server reports the new build identity and the same persistent marker. Live. |
| P91C-T03 | Delete the server pod. | A different pod serves the same marker. Live. |
| P91C-T04 | Run `down`, then `up`. | Cluster and persistent marker survive. Live. |
| P91C-T05 | Run `destroy` without confirmation, then `destroy --yes` and `up`. | The first command makes no changes. The confirmed command removes the cluster and its volume; the fresh deployment has a different marker. Live. |
| P91C-T06 | Repeat `up` against a healthy cluster without changing sources. | Success; no persistent data is replaced. Live. |
| P91C-T07 | Inspect launcher and deployed probes; exercise a failed expected image build. | The chosen image delivery mechanism uses the intended local builds; a failed build refuses deployment, even if an old tag exists. Workloads do not mount the Docker socket. Actual host bindings comply with D2. Daemon-free checks and live inspection. |
| P91C-T08 | Run `status` and `logs` without exporting a kubeconfig. | Both work with the dedicated kubeconfig. The default kubeconfig is unchanged through create, stop and destroy. Live. |
| P91C-T09 | Run the launcher with a missing socket and fake Docker, k3d and kubectl executables. | Non-zero exit and an actionable diagnostic; no fake was executed. Daemon-free. |
| P91C-T10 | Exercise invalid launch decisions. | Foreign cluster names, unconfirmed destruction, invalid image-list entries and conflicting host ports are refused before mutation. Compose cleanup preserves the cluster state directory. Daemon-free. |
| P91C-T11 | Keep local Compose running while deploying the probes. | Compose containers and volumes remain unchanged and neither origin's ports conflict. Live. |
| P91C-T12 | Deploy the modulith, repeat `up` and exercise a failed startup. | All intended workloads become ready; the developer origin serves the app and API with verified TLS, correct redirects, host and forwarding-origin protection, body limit and cache behavior. Confirm normal browser access. An ordinary redeploy applies changed workload configuration and preserves credentials, signing keys and data. Failed readiness returns non-zero. On disposable state, demonstrate interrupted initialization recovery or the documented reset path, and refusal to regenerate missing material for existing state. Use daemon-free negative cases and representative live checks. Compose smoke still passes. |
| P91C-T13 | Run the same named P9.1a scenario on fresh k3d and Compose deployments. | Both meet the scenario's existing success rule; the reports identify the actual launcher, SUT revision and parameters. Verify alternate compatible checkout selection and report/cleanup ownership. Each default run removes its own resources. Live plus daemon-free contract checks. |
| P91C-T14 | After T12, T13, T15 and T16 pass, retire the local Compose path. | The developer k3d deploy, smoke and benchmark work; old local smoke and benchmark entry points no longer start Compose. The existing university deployment and rehearsal remain supported. Live. |
| P91C-T15 | Render both shared overlays. | Verify D7's common workload and routing contracts and explicit environment-specific differences, including the production hostname, image references and Certificate-to-ingress Secret reference. The render-only production fixture is not applied. Daemon-free. |
| P91C-T16 | Run the full k3d smoke on a fresh disposable deployment alongside the developer deployment. | Existing application assertions pass through the intended real ingress with verified TLS; the private HTTPS fixture is exercised separately. Verify client isolation, refusal of overlapping disposable runs, and scoped teardown without changing the developer stack's images, volumes or route. Compose smoke still passes. Live plus daemon-free contract checks. |

## Documentation reconciliation

After implementation, update the [deployment guide](../../../../deploy/README.md) and developer workflow to explain the supported local deploy, smoke and benchmark commands, prerequisites, local browser access, diagnosis, reset and the compatible SUT boundary. During the transition both local origins are documented; after cutover only k3d is the supported developer deployment. Keep host and rehearsal instructions on Compose.

Reconcile the P9.1c backlog, the Phase 9 foundation and P9.1a specification with the separate local and production feasibility gates, the supported local transport and the benchmark origin and checkout compatibility. Retain the deferred production requirements and identify their outstanding gate. These shared-contract edits follow approval of this specification and are delivered with the documentation reconciliation.

## Explicitly deferred

Host K3s and university VM feasibility, Flux and the infrastructure repository, GitLab registry promotion and credentials, cert-manager and production transport security, native Linux Docker host support, public ingress, general workload network isolation, full-system resource budgeting, RabbitMQ, and changes to application behavior. Parent-domain cookie trust for `hoeft.foo` is accepted at P9.0 in the [production specification](../p9.1c-production/specification.md#d2---public-routing-and-optional-cloudflare-access). The university Compose deployment remains supported.
