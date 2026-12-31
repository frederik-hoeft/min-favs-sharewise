# Deployment topology

ShareWise's supported application runtime is Kubernetes. One workload graph packages a static frontend, the Spring Boot modular monolith, a single PostgreSQL instance and a RabbitMQ broker behind packaged Traefik. The developer and disposable deployments add the [Finance Messaging Gateway](messaging.md#finance-messaging-gateway). Developer, staging and intended production profiles share that graph and differ by image source, reconciler, credentials and access path. Disposable smoke and benchmark share the developer cluster as a separate namespace. Deployment packaging does not change bounded-context ownership or introduce a distributed business-service boundary.

Operator commands, ports, certificates and recovery procedures live in the [deployment guide](../../deploy/README.md). Cluster manifests, overlay composition, SOPS creation rules and Flux objects live in the [infrastructure repository](https://gitlab.gwdg.de/min-favs/infrastructure). Local tooling consumes a gitignored nested checkout named by `SHAREWISE_INFRA_CHECKOUT` and does not twin-maintain those manifests. Native university K3s bootstrap and production cutover remain a [separate rollout task](../internal/tasks/p9.1c-production/plan.md#deferred-task---p91c-university-rollout-original-c1).

## Workload graph

Traefik is the only HTTP edge. It terminates TLS, routes `/api/*` to the modulith and other Host-matched paths to the frontend Service. Frontend Nginx serves the Next.js static export on port 80. The backend is the only client of PostgreSQL. The browser does not connect to PostgreSQL and does not require a Next.js runtime server. Application workloads consume ordinary configuration, DNS, URLs and mounted PEM files; they do not call the Kubernetes API, mount a Docker socket or use a Kubernetes ServiceAccount as an application identity. The diagram below is the staging and production-shaped graph, including Flux. Developer k3d applies the local overlay from the working tree and does not run Flux.

```mermaid
flowchart TB
    client["Browser or test client"]
    host["Restricted host ingress"]
    edge["Optional Cloudflare HTTPS and Access"]
    subgraph cluster["K3s or k3d"]
        cf["Optional cloudflared"]
        traefik["Traefik"]
        fe["Static frontend"]
        api["Modulith"]
        db[("PostgreSQL PVC")]
        mq["RabbitMQ"]
        gw["Finance Messaging Gateway, k3d on a developer's machine only"]
        ca["cert-manager"]
        flux["Flux on staging; intended on production"]
    end
    git["Infrastructure GitLab repository"]
    reg["GitLab image registry"]
    client --> host
    client --> edge
    host -->|Verified HTTPS| traefik
    cf <-->|Outbound tunnel| edge
    cf -->|Verified HTTPS| traefik
    traefik --> fe
    traefik -->|/api| api
    api --> db
    api -->|Publishes facts| mq
    mq -->|Group facts| gw
    gw -->|Verified HTTPS| api
    ca -->|Signing leaves| api
    ca -->|Origin TLS on staging and production| traefik
    git -->|Approved state| flux
    flux --> cluster
    reg -->|Pull by digest| cluster
```

The Cloudflare connector is an additive Deployment. It does not change the application origin, issuers or ingress certificate. Flux healthChecks omit it, so a missing or failed connector does not hold application readiness. Cloudflare Access, when enabled, authenticates the public hostname; it does not mint application credentials. The staging overlay includes the connector Component; the production overlay omits it until native rollout selects it. Overlay composition is documented in the [infrastructure repository](https://gitlab.gwdg.de/min-favs/infrastructure). Disposable smoke and the named benchmark run on `sharewise-local-k3d`, not on staging.

Private API routes are never public. They live below an `internal` path segment, such as the Finance projection routes under `/api/finance/v1/groups/{groupId}/internal`, and every public Traefik rule for the backend excludes that segment anywhere below `/api`. An excluded request matches the frontend rule instead, whose Nginx answers `404` for `/api/` without contacting the backend. Traefik resolves dot segments, repeated slashes and percent-encoded letters before it matches; the rule itself also covers case variants, path parameters and encoded separators. A public route therefore cannot use `internal` as a path segment. The exclusion is an exposure control on top of [application admission](../stack/security.md), not a replacement for it.

Default-deny NetworkPolicy keeps PostgreSQL and the backend private. Traefik in `kube-system` may reach frontend port 80 and backend port 8080; only the backend may reach PostgreSQL port 5432. The backend and the Finance Messaging Gateway may reach RabbitMQ port 5672, and the gateway alone may reach the backend's internal HTTPS port 8443. Disposable smoke adds a private fixture listener that has no host port and must not appear on the public origin.

### Internal HTTPS

Callers inside the namespace that authenticate with a Service JWT must verify the backend and encrypt the credential. With `sharewise.internal-https.port` the backend therefore opens a second listener that serves TLS from the Spring SSL bundle named by `sharewise.internal-https.ssl-bundle`. The infrastructure component `cluster/components/messaging-gateway` sets port 8443 and mounts the `transport-backend` leaf, which the Transport CA issues for the Service names of the backend. A renewed leaf is served without a restart. Clients verify it with the public `transport-ca` ConfigMap.

Both listeners share one application, one security chain and one [header budget](../stack/security.md#http-header-budgets); the port is no authorization. No proxy strips forwarding headers in front of 8443, so a workload that may connect to it is trusted not to send them. Traefik and the health probes use plaintext port 8080, and no IngressRoute refers to 8443. Without the property the backend listens on 8080 only, as in staging and production.

## Profiles

The profiles share domain behavior. Staging is a separate cluster from the developer cluster. Developer workloads and disposable smoke/benchmark share that developer cluster, its kubeconfig, host bindings, loopback registry and generated origin TLS files; they isolate workload namespaces, database volumes and signing CA material. Production is a separate native host when the university rollout installs it.

| Profile | Cluster | Images | Desired state | Origin |
| --- | --- | --- | --- | --- |
| Developer | `sharewise-local-k3d` | Working-tree images through the loopback registry | Working-tree apply of the local overlay | `https://localhost:28443` |
| Disposable smoke/benchmark | `sharewise-local-k3d` | Working-tree images through the loopback registry | Application `deploy/k3d/origin` composed on the infra workload base in `sharewise-smoke` | `https://localhost:28445` |
| Local staging | `sharewise-staging-k3d` | Complete CI-validated GitLab digest pair | Flux reconciles the staging overlay from the infrastructure repository | `https://sharewise-staging.hoeft.foo` |
| University production (pending native rollout) | Native single-node K3s | The same digest pair promoted from staging | Intended Flux on protected `main` at the production overlay | `https://sharewise.hoeft.foo` |

Developer mode does not require GitLab, Flux or a published release. Staging rehearses the production-shaped graph with released images; it is a developer-operated acceptance cluster, not a permanently hosted second production service. Production uses the same overlay contract. Native host installation, Secrets encryption at rest and public cutover are pending the university rollout; the production overlay exists so that promotion can be reviewed, not because a native cluster is already running from this tree.

IAM cookies are host-only. Distinct hostnames have distinct cookie jars. Developer `:28443` and disposable `:28445` share one localhost jar, so each needs its own browser profile. Staging and production never share that jar.

## Ownership

Three sources of truth stay separate.

The **application repository** owns Dockerfiles, Kaniko `--target` selection, the release descriptor schema and the local launchers (`k3d.sh`, `staging-k3d.sh`, `test-k3d.sh`, `bench-k3d.sh`). CI publishes one validated image set per source revision: backend `production` and frontend `static`, each with a `ref` and `target`. Extra roles, a `runtime` frontend target or a missing target fail closed. The paired digest-qualified references in the GitLab job artifact `image-release/release.json` are the CI release identity. Operators copy that pair into reviewed overlay image pins in the infrastructure repository; Flux deploys those pins. Mutable `latest` aliases are convenience labels, not an authoritative rollback handle.

The **infrastructure repository** owns Namespace, workload base, one-time `postgres-data` bootstrap, cert-manager Issuers and Certificates, NetworkPolicy, environment overlays, optional cloudflared, Flux GitRepository/Kustomization objects and SOPS creation rules. Application CI has no write access to that repository. Ordinary Flux reconciliation uses a read-only Git deploy token. Overlay topology tests run in infrastructure CI.

The **cluster** owns runtime state: PersistentVolumeClaims, CA private material, decrypted Secrets, leaf certificates issued by cert-manager and observed readiness. Flux applies desired state; it does not recreate a missing `postgres-data` claim as an empty database. Prune is disabled on Namespace, CA Issuers, every cert-manager `Certificate` in the workload graph (signing leaves and origin TLS) and environment Secrets.

Local tooling never fetches or rebases the nested infrastructure checkout. Commands that render or bootstrap desired state require `SHAREWISE_INFRA_CHECKOUT` to name a worktree that contains `cluster/base/kustomization.yaml`. The Dev Container Compose service sets it to `/workspace/deploy/.infra/infrastructure`; outside that container the caller sets it, including to a legacy path. Staging `encrypt` also needs that checkout and is first-time only. `status`, `logs`, `down` and `destroy` do not need it.

## Origins, trust and forwarded identity

Each installation has one canonical HTTPS origin. Three declarations must name that origin together: Traefik Host match and the ingress certificate SAN, Traefik Middleware forwarded Host/scheme/port, and the `sharewise-origin` ConfigMap issuer literals. On developer, staging and production overlays that ConfigMap is content-hashed, so an issuer change rolls the backend; it does not retarget Traefik Host or forwarded headers. Wrong Host is rejected at Traefik. Spring's `production` profile trusts forwarded headers only behind that private ingress.

Developer and disposable namespaces use `localhost` with the published HTTPS ports. Their origin certificate is a generated Secret from `deploy/.k3d/assets/tls/fullchain.pem`, not a cert-manager Certificate. Staging and the production overlay use cert-manager `certificate/sharewise-tls` issued by the Transport CA; the SAN is the environment hostname. Local staging keeps Host and SNI as `sharewise-staging.hoeft.foo` even when the TCP connection targets a Docker-host port. A browser-compatible path is a hosts-file or resolver override plus forwarding of port 443; the application origin stays the staging hostname. Trust the Transport CA in `deploy/.k3d/staging/tls/ca.pem` in that browser. Disposable smoke uses an unhashed `sharewise-origin` ConfigMap because those namespaces are created fresh.

Bootstrap generates two long-lived roots per namespace as Secrets and public ConfigMaps: a Credential Signing CA for IAM, Group and Service JWTs, and a Transport CA. cert-manager CA Issuers issue and renew leaves from those roots. IAM and Groups share the Credential Signing CA and use distinct purpose-specific leaves mounted into the backend as PEM directories. Traefik consumes the origin TLS Secret (`tls.crt` / `tls.key`); it does not mount signing leaves. Ordinary reconciliation renews leaves under those roots; it does not replace the roots. Workloads never mount CA private keys. P9.2b5 still owns the remaining internal TLS: Traefik to the backend, AMQPS and PostgreSQL.

## Persistence, secrets and recovery

PostgreSQL is a one-replica StatefulSet named `postgres` that retains a standalone `postgres-data` claim (`claimName`, not `volumeClaimTemplates`). Official `postgres:18-trixie` is pinned by digest. Init runs `10-create-roles.sh` from a ConfigMap only on an empty volume and creates distinct runtime and Flyway-migration roles. A populated volume does not re-init; password rotation and recovery are explicit operator actions. Flyway migrations stay forward-only. Git revert of desired state does not undo committed business writes.

Staging and production Secrets (registry pull access, database passwords, optional tunnel token) are SOPS/age ciphertext in the environment overlay. Creation rules may name a shared environment recipient; local staging encrypt can supply a developer key instead. The ciphertext carries the recipient that encrypted it; Flux decrypts with the cluster age key and does not re-read the creation-rule file. Staging and production must not share a key. Populate a production recipient only when an authorized environment key exists. Encrypting a local staging file and promoting digest pins are operator and infrastructure-repository procedures; see the [deployment guide](../../deploy/README.md#sops-creation-and-flux-decryption) and the [infrastructure README](https://gitlab.gwdg.de/min-favs/infrastructure).

Compatible rollback restores a previously accepted image set by reverting desired state. It is not a data rollback, a CA replacement or a Flyway downgrade. A destructive reset of volumes, roots or environment Secrets is a separately authorized operator action. Interrupted bootstrap that leaves database Secrets or `sharewise-ready` without CA roots, or CA material without `postgres-data`, fails closed rather than minting replacement trust against retained data.

## GitOps lifecycle

Flux owns staging desired state after bootstrap. A fresh staging source follows protected `main`; a trusted remote feature branch may be selected for local rehearsal so production, which stays on `main`, does not pull untested revisions. A staging-only fault-injection revision must not merge to `main`. The production overlay is reviewed desired state for native K3s; this tree does not install that cluster. Cluster create and bootstrap commands live in the [deployment guide](../../deploy/README.md#local-staging-k3d). Overlay promotion and Flux diagnosis live in the [infrastructure README](https://gitlab.gwdg.de/min-favs/infrastructure).

P9.4a and P9.4b extend this release set, overlay model and Flux contract to independently deployable services, gateways and shard-owned databases. They do not replace it. Native university acceptance remains a separate gate.

The Dev Container's Compose file provisions the development workspace and its PostgreSQL test/codegen database. That environment is not an application deployment target. The frozen university installation is playground data operated only through the [university access guide](../../deploy/university.md) until the authorized native cutover.

Back to [architecture topics](README.md).
