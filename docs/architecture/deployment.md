# Deployment topology

ShareWise's supported application runtime is Kubernetes. One workload graph packages a static frontend, the Spring Boot modular monolith and a single PostgreSQL instance behind packaged Traefik. A parallel monitoring plane in namespace `monitoring` scrapes those workloads and serves Grafana on its own origin; application Ready does not wait on Prometheus, Grafana or the PostgreSQL exporter. Developer, staging and intended production profiles share that graph and differ by image source, reconciler, credentials and access path. Disposable smoke and benchmark share the developer cluster as a separate namespace. Deployment packaging does not change bounded-context ownership or introduce a distributed business-service boundary.

Operator commands, ports, certificates and recovery procedures live in the [deployment guide](../../deploy/README.md). Cluster manifests, overlay composition, SOPS creation rules and Flux objects live in the [infrastructure repository](https://gitlab.gwdg.de/min-favs/infrastructure). Local tooling consumes a gitignored nested checkout named by `SHAREWISE_INFRA_CHECKOUT` and does not twin-maintain those manifests. Native university K3s bootstrap and production cutover remain a [separate rollout task](../internal/tasks/p9.1c-production/plan.md#deferred-task---p91c-university-rollout-original-c1).

## Workload graph

Traefik is the only HTTP edge. It terminates TLS. On the application origin it routes `/api/*` to the modulith and other Host-matched paths to the frontend Service. Staging and intended production also serve Grafana on a dedicated Host with its own Transport-CA leaf. Frontend Nginx serves the Next.js static export on port 80. The backend is the only application client of PostgreSQL. A dedicated postgres-exporter in the same namespace opens a `pg_monitor` login for operational scrape; it does not run business SQL. Prometheus scrapes the backend management listener on container port 9091 (`GET /actuator/prometheus` only), Traefik metrics on 9100 and the exporter on 9187. The browser does not connect to PostgreSQL, Prometheus or the management port, and does not require a Next.js runtime server. Application workloads consume ordinary configuration, DNS, URLs and mounted PEM files; they do not call the Kubernetes API, mount a Docker socket or use a Kubernetes ServiceAccount as an application identity. The diagram below is the staging and production-shaped graph, including Flux and the monitoring plane. Developer k3d applies the local overlay from the working tree and does not run Flux; it installs the same chart with Helm and publishes Grafana on a loopback HTTP entrypoint instead of a Host-matched HTTPS origin.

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
        exporter["postgres-exporter"]
        ca["cert-manager"]
        flux["Flux on staging; intended on production"]
        subgraph monitoringNs["namespace monitoring"]
            prom["Prometheus"]
            grafana["Grafana"]
        end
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
    traefik -->|Grafana Host| grafana
    api --> db
    exporter --> db
    prom -->|9091 /actuator/prometheus| api
    prom -->|9187| exporter
    prom -->|9100| traefik
    grafana --> prom
    ca -->|Signing leaves| api
    ca -->|Origin TLS on staging and production| traefik
    ca -->|Grafana TLS on staging and production| traefik
    git -->|Approved state| flux
    flux --> cluster
    reg -->|Pull by digest| cluster
```

The Cloudflare connector is an additive Deployment. It does not change the application origin, issuers or ingress certificate. Flux healthChecks omit it, so a missing or failed connector does not hold application readiness. Cloudflare Access, when enabled, authenticates the public hostname; it does not mint application credentials. The staging overlay comments the connector Component out by default so two local staging clusters do not share one tunnel; a reviewed commit uncomments it after coordinating the public hostname. The production overlay omits the Component until native rollout selects it. Overlay composition is documented in the [infrastructure repository](https://gitlab.gwdg.de/min-favs/infrastructure). Disposable smoke and the named benchmark run on `sharewise-local-k3d`, not on staging.

Default-deny NetworkPolicy keeps PostgreSQL, the backend and the PostgreSQL exporter private. Traefik in `kube-system` may reach frontend port 80, backend port 8080 and Grafana port 3000. The backend and postgres-exporter may reach PostgreSQL port 5432. Prometheus in `monitoring` may reach backend port 9091, exporter port 9187 and Traefik metrics port 9100. Grafana is a separate browser origin: developers reach it at `http://127.0.0.1:18183` through Traefik on the Docker-host loopback; staging uses `https://sharewise-staging-grafana.hoeft.foo` and intended production uses `https://sharewise-grafana.hoeft.foo` with a Transport-CA leaf `sharewise-grafana-tls` that is not a SAN on `sharewise-tls`. Staging Flux reconciles that Grafana Host independently of application image rollout. The `127.0.0.1` Host keeps Grafana cookies out of the application `localhost` jar. Disposable smoke adds a private fixture listener that has no host port and must not appear on the public origin.

## Monitoring plane

Each cluster runs one kube-prometheus-stack in namespace `monitoring`. Developer `k3d.sh up` installs the pinned chart with Helm; a monitoring install failure is printed and does not fail application Ready. Disposable smoke and benchmark reuse that installation and must not reinstall or wipe it. Staging Flux reconciles NetworkPolicies, the chart and scrape/dashboard ConfigMaps through `sharewise-monitoring-policies`, `sharewise-monitoring-stack` and `sharewise-monitoring-config`, independently of `sharewise-staging`. There is no public Prometheus, Operator, Alertmanager, exporter or actuator route.

Grafana folder **ShareWise** holds Cluster and workload, GitOps and rollout, Application and ingress, and Database dashboards. Empty series mean missing scrape. Developer k3d has no Flux, so GitOps panels are not applicable. Grafana image rendering is enabled on developer k3d and staging with a chart-generated internal token; production leaves it disabled until the staging sizing check in the infrastructure runbook passes.

Released overlays may opt in Grafana unified alerting and a Discord contact point. That bundle is `cluster/monitoring/alerting` plus Secret `monitoring/grafana-alerting`. Staging lists both; production comments them until native rollout selects them. Local k3d never loads the bundle. Grafana's built-in Alertmanager evaluates the rules; the kube-prometheus-stack Alertmanager Deployment stays disabled. Opt-in adds Grafana egress on TCP 443 to the public Internet, excluding private and special-use ranges. A Grafana outage cannot send those notifications. To retire alerting, delete provisioned rule UIDs, reset the notification policy and delete the Discord contact point while the overlay still lists the bundle, then unlist the resources and revoke the webhook. Unlisting alone prunes the Secret and extra egress and leaves Grafana's PVC holding the old rules and contact point. P8 still owns a full paging, logging and tracing platform. Operator steps live in the infrastructure checkout `docs/gitops-bootstrap.md`.

## Profiles

The profiles share domain behavior. Staging is a separate cluster from the developer cluster. Developer workloads and disposable smoke/benchmark share that developer cluster, its kubeconfig, host bindings, loopback registry and generated origin TLS files; they isolate workload namespaces, database volumes and signing CA material. Production is a separate native host when the university rollout installs it.

| Profile | Cluster | Images | Desired state | Origin |
| --- | --- | --- | --- | --- |
| Developer | `sharewise-local-k3d` | Working-tree images through the loopback registry | Working-tree apply of the local overlay | `https://localhost:28443` |
| Disposable smoke/benchmark | `sharewise-local-k3d` | Working-tree images through the loopback registry | Application `deploy/k3d/origin` composed on the infra workload base in `sharewise-smoke` | `https://localhost:28445` |
| Local staging | `sharewise-staging-k3d` | Complete CI-validated GitLab digest pair | Flux reconciles the staging overlay from the infrastructure repository | `https://sharewise-staging.hoeft.foo` |
| University production (pending native rollout) | Native single-node K3s | The same digest pair promoted from staging | Intended Flux on protected `main` at the production overlay | `https://sharewise.hoeft.foo` |

Developer mode does not require GitLab, Flux or a published release. Staging rehearses the production-shaped graph with released images; it is a developer-operated acceptance cluster, not a permanently hosted second production service. Production uses the same overlay contract. Native host installation, Secrets encryption at rest and public cutover are pending the university rollout; the production overlay exists so that promotion can be reviewed, not because a native cluster is already running from this tree.

IAM cookies are host-only. Distinct hostnames have distinct cookie jars. Developer `:28443` and disposable `:28445` share one localhost jar, so each needs its own browser profile. Staging Grafana uses a different Host from the application origin, so it has its own jar. Staging and production never share the developer localhost jar.

## Ownership

Three sources of truth stay separate.

The **application repository** owns Dockerfiles, Kaniko `--target` selection, the release descriptor schema and the local launchers (`k3d.sh`, `staging-k3d.sh`, `test-k3d.sh`, `bench-k3d.sh`). CI publishes one validated image set per source revision: backend `production` and frontend `static`, each with a `ref` and `target`. Extra roles, a `runtime` frontend target or a missing target fail closed. The paired digest-qualified references in the GitLab job artifact `image-release/release.json` are the CI release identity. Operators copy that pair into reviewed overlay image pins in the infrastructure repository; Flux deploys those pins. Mutable `latest` aliases are convenience labels, not an authoritative rollback handle.

The **infrastructure repository** owns Namespace, workload base, one-time `postgres-data` bootstrap, cert-manager Issuers and Certificates, NetworkPolicy, environment overlays, optional cloudflared, the monitoring chart and dashboards, Flux GitRepository/Kustomization objects and SOPS creation rules. Application CI has no write access to that repository. Ordinary Flux reconciliation uses a read-only Git deploy token. Overlay topology tests run in infrastructure CI.

The **cluster** owns runtime state: PersistentVolumeClaims, CA private material, decrypted Secrets, leaf certificates issued by cert-manager and observed readiness. Flux applies desired state; it does not recreate a missing `postgres-data` claim as an empty database. Prune is disabled on Namespace, CA Issuers, every cert-manager `Certificate` in the workload graph (signing leaves, origin TLS and Grafana TLS) and environment Secrets.

Local tooling never fetches or rebases the nested infrastructure checkout. Commands that render or bootstrap desired state require `SHAREWISE_INFRA_CHECKOUT` to name a worktree that contains `cluster/base/kustomization.yaml`. The Dev Container Compose service sets it to `/workspace/deploy/.infra/infrastructure`; outside that container the caller sets it, including to a legacy path. Staging `encrypt` also needs that checkout and is first-time only. `status`, `logs`, `down` and `destroy` do not need it.

## Origins, trust and forwarded identity

Each installation has one canonical HTTPS application origin. Three declarations must name that origin together: Traefik Host match and the ingress certificate SAN, Traefik Middleware forwarded Host/scheme/port, and the `sharewise-origin` ConfigMap issuer literals. On developer, staging and production overlays that ConfigMap is content-hashed, so an issuer change rolls the backend; it does not retarget Traefik Host or forwarded headers. Wrong Host is rejected at Traefik. Spring's `production` profile trusts forwarded headers only behind that private ingress. Grafana is a second Host on staging and intended production; it does not share the application issuer ConfigMap.

Developer and disposable namespaces use `localhost` with the published HTTPS ports. Their origin certificate is a generated Secret from `deploy/.k3d/assets/tls/fullchain.pem`, not a cert-manager Certificate. Staging and the production overlay use cert-manager `certificate/sharewise-tls` issued by the Transport CA; the SAN is the environment hostname. Local staging keeps Host and SNI as `sharewise-staging.hoeft.foo` even when the TCP connection targets a Docker-host port. The canonical origin stays that hostname on port 443. Staging Grafana is `https://sharewise-staging-grafana.hoeft.foo` on the same listener; intended production Grafana is `https://sharewise-grafana.hoeft.foo`. Direct access trusts the cluster Transport CA and preserves those Hosts on port 443; the optional Cloudflare path presents Cloudflare's public certificate and Access in front of the same Traefik origins. Browser procedures live in [Browser access for local and staging clusters](../development/browser-access.md). Curl and Flux waits stay in the [deployment guide](../../deploy/README.md#direct-access-and-local-trust). Disposable smoke uses an unhashed `sharewise-origin` ConfigMap because those namespaces are created fresh.

Bootstrap generates two long-lived roots per namespace as Secrets and public ConfigMaps: a Credential Signing CA for IAM, Group and Service JWTs, and a Transport CA. cert-manager CA Issuers issue and renew leaves from those roots. IAM and Groups share the Credential Signing CA and use distinct purpose-specific leaves mounted into the backend as PEM directories. Traefik consumes the origin TLS Secret (`tls.crt` / `tls.key`); it does not mount signing leaves. Ordinary reconciliation renews leaves under those roots; it does not replace the roots. Workloads never mount CA private keys. P9.2b5 still owns complete internal HTTPS, AMQPS and PostgreSQL TLS.

## Persistence, secrets and recovery

PostgreSQL is a one-replica StatefulSet named `postgres` that retains a standalone `postgres-data` claim (`claimName`, not `volumeClaimTemplates`). Official `postgres:18-trixie` is pinned by digest. Init runs `10-create-roles.sh` from a ConfigMap only on an empty volume and creates distinct runtime and Flyway-migration roles. The same ConfigMap includes `20-monitor-role.sh`, which creates a dedicated `sharewise_monitor` login with `pg_monitor` and `CONNECT` for the PostgreSQL exporter. Initdb never receives the monitor password, because that Secret is never mounted into PostgreSQL. A populated volume does not re-run initdb. Local k3d and disposable smoke apply the script as the postgres superuser after PostgreSQL is Ready. Staging Flux runs the same script as Job `postgres-monitor-role` after Kustomization `sharewise-staging-secrets` has applied this Git revision's ciphertext; the Job waits for PostgreSQL with `pg_isready` and does not wait for application Ready. A missing or invalid monitor credential fails the exporter and that Job, not PostgreSQL or application Ready. Password rotation is a Git ciphertext change plus a hash that recreates the Job and rolls the exporter; recovery of volumes, roots or environment Secrets remains an explicit operator action. Flyway migrations stay forward-only. Git revert of desired state does not undo committed business writes.

Staging and production Secrets (registry pull access, database passwords, optional tunnel token) are SOPS/age ciphertext in the environment overlay. Staging applies that ciphertext through Flux Kustomization `sharewise-staging-secrets`, independently of backend, frontend and origin-TLS healthChecks, so the monitor-role Job can wait on Secrets without waiting on application Ready. Grafana login is a separate Secret `monitoring/grafana-admin` from the monitoring overlay, not a document in overlay `secrets.enc.yaml`. Optional Discord alerting uses a third Secret `monitoring/grafana-alerting` (`discord-webhook-url`); it is independent of `grafana-admin` and is pruned when the overlay stops listing it. Creation rules may name a shared environment recipient; local staging encrypt can supply a developer key instead. The ciphertext carries the recipient that encrypted it; Flux decrypts with the cluster age key and does not re-read the creation-rule file. Staging and production must not share a key. Populate a production recipient only when an authorized environment key exists. Encrypting a local staging file and promoting digest pins are operator and infrastructure-repository procedures; see the [deployment guide](../../deploy/README.md#sops-creation-and-flux-decryption) and the [infrastructure README](https://gitlab.gwdg.de/min-favs/infrastructure).

Compatible rollback restores a previously accepted image set by reverting desired state. It is not a data rollback, a CA replacement or a Flyway downgrade. A destructive reset of volumes, roots or environment Secrets is a separately authorized operator action. Interrupted bootstrap that leaves database Secrets or `sharewise-ready` without CA roots, or CA material without `postgres-data`, fails closed rather than minting replacement trust against retained data.

## GitOps lifecycle

Flux owns staging desired state after bootstrap. Operators apply `cluster/flux/staging` once; Flux then reconciles overlay paths from Git and does not reconcile those Flux CRs from Git. That lets a trusted remote feature branch pin the live GitRepository without Git resetting it to `main`. A fresh staging source follows protected `main`. Production, when native Flux exists, stays on `main`. A staging-only fault-injection revision must not merge to `main`.

Independent Kustomizations keep Grafana Host, the monitor-role Job and the monitoring stack from blocking application Ready. `sharewise-staging` still depends on applied Secrets. `sharewise-staging` healthChecks cover backend, frontend, postgres and `sharewise-tls` only. `sharewise-postgres-monitor-role` depends on `sharewise-staging-secrets`, not on application Ready. `sharewise-grafana-edge` depends on the Namespace, Transport CA Issuer and Traefik metrics values (`allowExternalNameServices` for the Grafana ExternalName Service), not on backend Ready. The diagram below is that staging `dependsOn` graph. Every Kustomization reads GitRepository `sharewise-infra`; `sharewise-monitoring-policies` and `sharewise-traefik-metrics` have no Kustomization dependency.

```mermaid
flowchart TB
    prereqs["sharewise-prereqs"]
    secrets["sharewise-staging-secrets"]
    app["sharewise-staging"]
    monitorRole["sharewise-postgres-monitor-role"]
    policies["sharewise-monitoring-policies"]
    stack["sharewise-monitoring-stack"]
    config["sharewise-monitoring-config"]
    annotations["sharewise-grafana-annotations"]
    traefikMetrics["sharewise-traefik-metrics"]
    grafanaEdge["sharewise-grafana-edge"]
    prereqs --> secrets
    prereqs --> app
    prereqs --> grafanaEdge
    secrets --> app
    secrets --> monitorRole
    policies --> stack
    stack --> config
    stack --> annotations
    traefikMetrics --> grafanaEdge
```

Production Flux objects are not in this tree. When they ship, a root Kustomization is intended to reconcile `cluster/flux/production` from protected `main` so new Flux CRs apply from Git after the first bootstrap. The production overlay is reviewed desired state for native K3s; this tree does not install that cluster. Cluster create and bootstrap commands live in the [deployment guide](../../deploy/README.md#local-staging-k3d). Overlay promotion and Flux diagnosis live in the [infrastructure README](https://gitlab.gwdg.de/min-favs/infrastructure).

P9.4a and P9.4b extend this release set, overlay model and Flux contract to independently deployable services, gateways and shard-owned databases. They do not replace it. Native university acceptance remains a separate gate.

The Dev Container's Compose file provisions the development workspace and its PostgreSQL test/codegen database. That environment is not an application deployment target. The frozen university installation is playground data operated only through the [university access guide](../../deploy/university.md) until the authorized native cutover.

Back to [architecture topics](README.md).
