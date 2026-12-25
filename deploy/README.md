# Deployment

ShareWise has two supported deployments. Local development uses a k3d cluster with Traefik as the public ingress. The university course host still uses Compose, with Nginx in the frontend image terminating TLS and proxying `/api`. Neither has public DNS, a publicly trusted certificate or automatic rollout on every `main` push. Host operators follow the [university runbook](host/README.md). The [university Compose stack](../docs/development/production-compose.md) describes that topology.

## Local k3d cluster

You need Docker Desktop and this repository opened in the Dev Container, which already has pinned k3d, kubectl, sops and age on `PATH` after a rebuild that includes those pins. The launcher talks to the host Docker daemon; it does not run a nested daemon. Cluster manifests live in the infrastructure repository. Before `k3d.sh up`, clone `git@gitlab.gwdg.de:min-favs/infrastructure.git` to `deploy/.infra/sharewise-infra` (or another path under `deploy/.infra/`) or set `SHAREWISE_INFRA_CHECKOUT`. Tooling never fetches or rebases that checkout. `status`, `logs`, `down` and `destroy` do not need it.

From the repository root:

```sh
./deploy/scripts/k3d.sh up
./deploy/scripts/k3d.sh status
./deploy/scripts/k3d.sh logs
./deploy/scripts/k3d.sh down
./deploy/scripts/k3d.sh destroy --yes
```

`up` creates or starts `sharewise-local-k3d` and the loopback image registry, builds working-tree images, and waits until the probes and modulith are Ready. After a successful rollout it removes the previous unique image tags (not `:dev`). `down` stops the cluster and the registry and keeps their volumes. `destroy --yes` deletes the cluster, the registry, recorded unique developer and disposable tags, and local database credential files under `deploy/.k3d/assets/secrets`; it keeps ingress TLS. The dedicated kubeconfig is `deploy/.k3d/kubeconfig`; the launcher does not change `~/.kube/config`. `cleanup.sh local` does not delete `deploy/.k3d/`.

The cluster is one K3s node. A loopback registry proxy (`127.0.0.1:15000`) makes `dev.sharewise.local` images built on the host visible to the node. Packaged Traefik is the only HTTP edge: it terminates TLS, routes `/api` to the modulith and other `Host(localhost)` paths to the static frontend. PostgreSQL and the backend have no host ports. cert-manager issues a Credential Signing CA and a Transport CA per namespace; the application mounts PEM files and does not call the Kubernetes API.

```mermaid
flowchart TB
  subgraph host["Docker daemon host"]
    browser["Browser<br/>https://localhost:28443"]
    daemon["Docker daemon"]
    registry["k3d-sharewise-local-registry<br/>127.0.0.1:15000"]
  end
  curlClient["Dev Container curl<br/>Host localhost via host.docker.internal"]

  subgraph cluster["k3d sharewise-local-k3d"]
    lb["serverlb"]
    kapi["K3s API :6443"]
    traefik["Traefik<br/>web 80 / websecure 443<br/>smokeweb 9101 / smokewebsecure 9443<br/>fixturewebsecure 9444 in-cluster"]
    cm["cert-manager"]

    subgraph probes["namespace sharewise-probes"]
      pserver["probe-server + PVC"]
      pclient["probe-client"]
    end

    subgraph dev["namespace sharewise"]
      fe["frontend static :80"]
      be["backend :8080"]
      pg["postgres PVC"]
      pki["Credential Signing CA<br/>Transport CA"]
    end

    subgraph smoke["namespace sharewise-smoke"]
      sfe["frontend"]
      sbe["backend"]
      spg["own postgres PVC"]
      spki["independent CAs"]
      fixture["backend-fixture"]
    end

    subgraph smokeClient["namespace sharewise-smoke-client"]
      jobs["e2e and bench Jobs"]
    end
  end

  browser --> lb
  curlClient --> lb
  registry -->|reads host images| daemon
  lb -->|18180 to 80, 28443 to 443<br/>18181 to 9101, 28445 to 9443| traefik
  lb -->|16443 to 6443| kapi
  traefik -->|Host localhost and /api| be
  traefik -->|Host localhost| fe
  traefik -->|smokewebsecure Host localhost /api| sbe
  traefik -->|smokewebsecure Host localhost| sfe
  traefik -.->|fixturewebsecure unpublished| fixture
  jobs -->|in-cluster 9443 and 9444| traefik
  pclient --> pserver
  be --> pg
  sbe --> spg
  cm --> pki
  cm --> spki
  registry -.->|node pulls| cluster
```

Developer workloads live in `sharewise`. Disposable smoke and benchmark share this cluster as `sharewise-smoke`, with their own Postgres volume, secrets, keys and the `18181`/`28445` host pair. Occupied disposable namespaces are refused. Probe workloads in `sharewise-probes` confirm that a unique image tag actually rolled. HTTP smoke from the Dev Container uses `--connect-to` on the host ports; the e2e and bench Jobs run in unpublished `sharewise-smoke-client` and talk to Traefik in-cluster. The private fixture listens on Traefik `fixturewebsecure` (`9444`) with no host port; the public origin must not serve it. The Kubernetes API is `127.0.0.1:16443` on the load balancer, mapped to kube-apiserver `:6443`, not to Traefik.

Open **https://localhost:28443/** in a browser on the **Docker daemon host**. HTTP on `127.0.0.1:18180` redirects to that origin. IAM cookies are hostname-scoped, not port-scoped: developer `:28443`, disposable smoke `:28445` and leftover Compose `:8443` share one cookie jar, so use a separate browser profile for each.

The Dev Container cannot use `localhost` for those published ports. From there, keep Host and SNI as `localhost` and connect through the Docker host:

```sh
curl -fsS --cacert deploy/.k3d/assets/tls/fullchain.pem \
  --connect-to localhost:28443:host.docker.internal:28443 \
  https://localhost:28443/api/system/v1/health
```

Trust the generated certificate in `deploy/.k3d/assets/tls/fullchain.pem`. `k3d.sh up` writes that file and `privkey.pem`; smoke and benchmark copy them into disposable namespaces. Replacing those files by hand, or using a different localhost certificate than the one `up` applied, is unsupported. Traefik rejects an unrecognized Host.

`status` is the current-pod snapshot: node health, labeled host ports and running workloads. Kubernetes Events are a history log, not live process state; inspect them with `kubectl get events` when diagnosing a failed start. To follow application logs:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl logs -f -n sharewise -l app.kubernetes.io/part-of=sharewise --all-containers=true
```

Use `-n sharewise-probes` for the probe workloads. `kubectl describe pod -n sharewise <name>` explains a CrashLoop or Pending volume.

Run disposable smoke and the named benchmark against `sharewise-smoke` on `https://localhost:28445`:

```sh
./deploy/scripts/test-k3d.sh
./deploy/scripts/bench-k3d.sh --scenario hot-spread
```

`--keep` retains the disposable namespaces for diagnosis. `test-compose.sh`, `bench-compose.sh` and `bootstrap.sh` exit non-zero and point here.

To reset developer data, `./deploy/scripts/k3d.sh destroy --yes` then `up`. That deletes cluster volumes. It does not delete leftover Compose named volumes; `./deploy/scripts/cleanup.sh local --yes` still removes those, and still leaves `deploy/.k3d/` alone.

The developer PostgreSQL instance is reachable only inside the cluster. From the Dev Container:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise statefulset/postgres -- psql -U postgres -d sharewise
```

Prefer the `sharewise_app` role for inspection once you have its password from `secret/sharewise-db-backend`. Disposable smoke never publishes PostgreSQL on the host.

## Local staging k3d

Staging rehearses the production-shaped workload graph with a **CI-released** backend `production` and frontend `static` image pair. It is a second k3d cluster, not a namespace on the developer cluster. Working-tree `k3d.sh up`, disposable smoke and the named benchmark stay on `sharewise-local-k3d`. Cluster manifests live in the infrastructure repository; clone `git@gitlab.gwdg.de:min-favs/infrastructure.git` to `deploy/.infra/sharewise-infra` or set `SHAREWISE_INFRA_CHECKOUT`. Tooling never fetches or rebases that checkout.

The canonical origin is always `https://sharewise-staging.hoeft.foo`. IAM/Group issuers, Traefik Host match, the ingress certificate SAN and forwarded Host/proto/port agree with that name whether or not a Cloudflare connector is running. ShareWise cookies are host-only, so this origin has a distinct cookie jar from developer `localhost:28443`.

From the repository root:

```sh
./deploy/scripts/staging-k3d.sh up
./deploy/scripts/staging-k3d.sh encrypt
./deploy/scripts/staging-k3d.sh flux
./deploy/scripts/staging-k3d.sh bootstrap
./deploy/scripts/staging-k3d.sh status
./deploy/scripts/staging-k3d.sh logs
./deploy/scripts/staging-k3d.sh down
./deploy/scripts/staging-k3d.sh destroy --yes
```

`up` creates or starts `sharewise-staging-k3d` and installs pinned cert-manager and pinned Flux controllers. It does not create the application namespace, mint CAs, or apply workloads. `flux` repeats the controller install. `bootstrap` applies the `sharewise` Namespace and, on a first install, the one-time `postgres-data` claim from `cluster/bootstrap/postgres-data.yaml`, mints namespace CAs, writes the GitLab read credential and age key into `flux-system`, and applies `cluster/flux/staging` so Flux reconciles `cluster/overlays/staging` from Git with SOPS decryption. A fresh bootstrap follows protected `main`. To rehearse a trusted remote feature branch instead, pass it on that same bootstrap: `./deploy/scripts/staging-k3d.sh bootstrap --infra-branch task/example`. The GitRepository apply already names that branch; Flux does not reconcile `main` first. The flag also switches an existing cluster. Re-bootstrap without the flag keeps the live selection; `--infra-branch main` returns to the default. The nested checkout is not fetched or switched. Production remains on protected `main`. Observe Ready conditions and revisions with `kubectl -n flux-system get gitrepository,kustomization`; an older artifact revision is not acceptance of a newly selected branch. Staging and production overlays omit the claim so Flux cannot recreate a missing volume as an empty database. If signing CAs, `sharewise-ready`, or database Secrets exist without `postgres-data`, bootstrap refuses. If the claim and database Secrets or `sharewise-ready` remain but CA roots are gone, bootstrap refuses implicit root replacement; restore the CA Secrets or run `destroy --yes`. Manual `apply` is retired. `down` stops the cluster and **keeps** `postgres-data`, CAs and Secrets. `destroy --yes` deletes the cluster and those volumes. The overlay declares the reviewed GitLab digest pair; operators replace those image refs in a reviewed infrastructure commit when promoting a release. The node pulls the images using the `gitlab-registry` pull secret. Staging commands never write `deploy/.k3d/kubeconfig` or `~/.kube/config`, and they do not start or stop `sharewise-local-k3d` or its registry. The dedicated kubeconfig is `deploy/.k3d/staging/kubeconfig`.

Write a GitLab deploy-token username and password to gitignored `deploy/.k3d/flux-git` (mode 0600). Use a read-only `read_repository` token, not the registry deploy token and not cluster-admin credentials. Flux pulls `https://gitlab.gwdg.de/min-favs/infrastructure.git`. The committed GitRepository default is `main`; local staging may retarget a trusted remote feature branch with `--infra-branch`. Commit reviewed `cluster/overlays/staging/secrets.enc.yaml` to that repository and list it in the staging overlay `resources` so SOPS decryption can create environment Secrets. Enable the optional connector by adding the cloudflared Component in a reviewed infrastructure commit. Do not `destroy` unless the database should be wiped.

After bootstrap, wait for Flux and ingress TLS with ordinary tools:

```sh
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n flux-system get gitrepository,kustomization
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  wait --for=condition=Ready certificate/sharewise-tls -n sharewise
```

Confirm the GitRepository artifact revision, the Kustomization Ready condition, and the backend/frontend image digests. Repair drift with `flux reconcile kustomization sharewise-staging -n flux-system`. A compatible revert is a reviewed Git revert of desired state; it does not undo Flyway or business writes. The `sharewise` Namespace, Issuers, Certificates and environment Secrets carry `kustomize.toolkit.fluxcd.io/prune: disabled`. The `postgres-data` claim is provisioned once at bootstrap and is not part of the Flux overlay.

Environment Secrets (GitLab pull access, database passwords and the optional tunnel token) use SOPS with age. Staging and production each have their own age key and ciphertext. The Dev Container image installs pinned `sops` and `age` from `deploy/k3d/versions.env`; rebuild the container after that pin lands. Copy `cluster/overlays/staging/secrets.example.yaml` from the infrastructure checkout to gitignored `secrets.enc.yaml` in that overlay. Replace the GitLab username and password and the tunnel token. Do not add a dockerconfigjson `auth` field; Kubernetes prefers it over username/password. Replace each database password with `openssl rand -hex 32` (64 lowercase hex characters, no newline). Application and migrator passwords must differ from each other. The `sharewise-db-backend` app and migrator values must be the same bytes as the matching keys on `sharewise-db-postgres`; PostgreSQL init reads the postgres Secret and the backend mounts the backend Secret. `10-create-roles.sh` rejects invalid hex and a failed first start leaves a non-empty PVC that will not re-init. For an established `postgres-data` volume, reuse the passwords already in the cluster instead of minting new ones. Generate a local staging key once. `encrypt` uses that key as the `--age` recipient and does not require a populated `age:` field in the infrastructure checkout's `cluster/.sops.yaml`. Put a recipient in that file only when it is the shared environment key that belongs in git.

```sh
age-keygen -pq=false -o deploy/.k3d/sops-age-staging.key
# Copy secrets.example.yaml to secrets.enc.yaml, replace placeholders, then:
./deploy/scripts/staging-k3d.sh encrypt
```

Commit the ciphertext in a reviewed infrastructure change and list `secrets.enc.yaml` in the staging overlay `resources`. `bootstrap` installs the age key into `flux-system` as `sops-age` so Flux can decrypt it.

`SOPS_AGE_KEY_FILE` overrides the default key path `deploy/.k3d/sops-age-staging.key`. Do not commit plaintext Secrets or the age private keys. Production uses `deploy/.k3d/sops-age-production.key` and the production creation rule. `sharewise-origin` is a content-hashed ConfigMap, so changing the issuer literals rolls the backend.

Reach the origin on the Docker daemon host without changing the URL. Traefik matches Host `sharewise-staging.hoeft.foo`; HTTP on host port `18182` redirects that Host to HTTPS on port 443. The Kubernetes API is `127.0.0.1:16444`. Those ports are reserved so the developer cluster cannot bind them.

```sh
curl -fsS --cacert deploy/.k3d/staging/tls/ca.pem \
  --connect-to sharewise-staging.hoeft.foo:443:127.0.0.1:28447 \
  https://sharewise-staging.hoeft.foo/api/system/v1/health
```

From the Dev Container, use `host.docker.internal` as the connect-to target:

```sh
curl -fsS --cacert deploy/.k3d/staging/tls/ca.pem \
  --connect-to sharewise-staging.hoeft.foo:443:host.docker.internal:28447 \
  https://sharewise-staging.hoeft.foo/api/system/v1/health
```

A browser-compatible local path is a hosts-file or resolver override to the Docker host plus forwarding port 443; the application origin stays `https://sharewise-staging.hoeft.foo`. After Flux reports the staging Kustomization Ready, wait for ingress TLS with ordinary kubectl:

```sh
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  wait --for=condition=Ready certificate/sharewise-tls -n sharewise
```

Diagnose with ordinary `kubectl --kubeconfig deploy/.k3d/staging/kubeconfig` commands. Disposable `test-k3d.sh` still owns working-tree application smoke.

K3s Secrets encryption at rest is a native production/C1 concern. This local k3d rehearsal keeps cluster state on the Docker volume k3d already isolates; it does not pass `--secrets-encryption`.

Cloudflare Tunnel is an optional additive Deployment. It does not change the application origin, issuers or ingress certificate, and it does not gate application readiness. After the `cloudflared-tunnel` Secret exists in Git, enable the connector by adding the cloudflared Component in a reviewed infrastructure commit. That overlay only includes the cloudflared Component; it does not copy the application overlay. The staging overlay omits the Component by default so a missing token cannot hold application readiness.

If this cluster still has generated `cloudflared-config` / `cloudflared-credentials` objects, delete them before Flux creates the replacement Deployment:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/staging/kubeconfig"
kubectl delete deploy cloudflared -n sharewise --ignore-not-found
kubectl delete configmap cloudflared-config -n sharewise --ignore-not-found
kubectl delete secret cloudflared-credentials -n sharewise --ignore-not-found
```

The connector reads `TUNNEL_TOKEN` from that Secret and verifies Traefik with `TUNNEL_ORIGIN_CA_POOL=/run/origin-ca/ca.pem`. Routes live in the Cloudflare dashboard, not in generated YAML. A dashboard public hostname for this connector must send HTTPS to Traefik inside the cluster, not to a Docker-host port:

| Dashboard field | Value |
| --- | --- |
| Service URL | `https://traefik.kube-system.svc.cluster.local:443` |
| Origin Server Name | `sharewise-staging.hoeft.foo` |
| HTTP Host Header | `sharewise-staging.hoeft.foo` |
| Certificate Authority Pool | `/run/origin-ca/ca.pem` |

Origin Server Name must be that hostname so Traefik presents `sharewise-tls`. If it is empty, Traefik serves its default certificate and Cloudflare returns 502. Certificate Authority Pool is the in-container Transport CA path on the connector pod; leave TLS verification enabled. The Deployment also sets `TUNNEL_ORIGIN_CA_POOL` to that same path. Enable connector-side Access JWT validation and an edge Access policy covering the complete application origin. Cloudflare's public certificate is independent of the cluster origin certificate. Do not put production tunnel credentials in the staging Secret. Removing the connector leaves the direct host path and application config unchanged.

## Production image base updates

The backend image packages the executable modulith from the Maven reactor (`src/backend/sharewise/hosts/modulith/target/sharewise-0.0.1-SNAPSHOT.jar`); the authority and client libraries are dependencies of that host, not separately deployed images. The smoke-only fixture is packaged separately and the production image excludes test support. See [application composition](../docs/architecture.md#physical-artifacts-and-composition).

The current Dockerfiles use release-tagged (not digest-pinned) upstream images for Maven/Temurin, Debian, Node, Nginx and PostgreSQL. These tags are **mutable**: rebuilding the same commit later can resolve different base layers. Debian `apt-get` and npm dependency download behavior can also change over time. Kaniko's `--reproducible` flag removes build timestamps but does not freeze all build inputs. The validated output digests in the CI release descriptor are the references for deployment and rollback, not proof of bit-for-bit rebuild reproducibility.

For stronger reproducibility, a reviewed follow-up should resolve **current, verified multi-platform index digests** for each base (for example, using `docker buildx imagetools inspect <image:tag>` on a Docker-capable machine), replace the relevant `FROM` references with `image:tag@sha256:<verified-index-digest>`, and pin the deployment's PostgreSQL base consistently. Rebuild both application images and run the local image tests and a protected preview pipeline. Keep a regular security-update workflow: refreshing a pin is an explicit, tested change, not something an immutable digest receives automatically. The external Debian package repositories still need a separately reviewed snapshot/pinning policy if exact rebuild equivalence is required.

## Ingress request-body limits

The public ingress is the request-body size enforcement point. Local Traefik and university Nginx both reject bodies larger than **1 MiB** with HTTP `413` before they reach Spring. The backend has no independently configured request-body limit. Keep the Spring Boot service private behind the ingress.

<a id="iam-jwt-signing-key-provisioning-and-distribution"></a>

## Credential PKI and JWT signing material

The application consumes ordinary PEM files: a Credential Signing CA trust anchor (`ca.pem`), a signing leaf (`leaf.pem`) and an unencrypted PKCS#8 private key (`active.pem`). Those paths are `/run/iam/public/ca.pem`, `/run/iam/private/leaf.pem` and `/run/iam/private/active.pem` (and the matching `/run/groups/...` mounts). IAM and Groups share one Credential Signing CA and use distinct purpose-specific leaves. Keys are **not** in the application image, repository, `.env`, or host fixtures.

**Local k3d** installs pinned cert-manager (`CERT_MANAGER_VERSION` in `deploy/k3d/versions.env`) and bootstraps two long-lived roots per namespace: the Credential Signing CA and the Transport CA. Ordinary `k3d.sh up` does not replace those roots. cert-manager `Certificate` objects issue seven-day IAM and Group signing leaves (`rotationPolicy: Always`, renew 48 hours before expiry) plus representative service and Transport leaves. The backend mounts the leaf Secrets and the public CA ConfigMap as directories; it does not mount CA private keys and does not call the Kubernetes API. Developer (`sharewise`) and disposable (`sharewise-smoke`) namespaces have independent CAs.

**Compose** (university host and rehearsal) cannot run cert-manager. The same file contract is provisioned by the `iam-key-init` image: `credential-ca-init` retains the CA private key, then `iam-key-init` and `groups-key-init` issue leaves from that CA. `SHAREWISE_CREDENTIAL_CA_MODE` and `SHAREWISE_IAM_KEY_MODE` / `SHAREWISE_GROUPS_KEY_MODE` default to `require-existing`. First provisioning uses `generate-if-absent`. Privileged leaf renewal is `reissue`; privileged root replacement is `replace-ca` followed by `reissue` on every leaf. The [host bootstrap](host/README.md#the-bootstrap) runs that generate-then-require sequence once.

| Store | Contents | Access |
| --- | --- | --- |
| Credential Signing CA private | `ca.key`, `ca.pem` | Compose CA job writes; cert-manager CA Issuer reads the Kubernetes Secret; ordinary workloads never mount it |
| Credential Signing CA public | `ca.pem` | Backend and export read; IAM and Groups verifiers share this anchor |
| IAM / Group signing private | `active.pem`, `leaf.pem` (Compose also a `key-id` store-identity file) | Authority signer only; backend UID/GID `10001` reads through a read-only mount |

**Cluster or Docker administrators who can read a private store can still extract the key**; a volume or Secret is not an HSM. Back up and protect private material. A partial fixture, changed Compose store identity (`SHAREWISE_IAM_ACTIVE_KEY_ID`), invalid key, symlink, or concurrent/interrupted initializer causes failure instead of an implicit rotation. JWTs do not use a `kid` header as a trust input. Externally provisioned private keys must contain exactly one unencrypted PKCS#8 PEM block with **LF line endings**.

The backend uses `sharewise.iam.auth.enabled=true` with `trust-anchor-file=/run/iam/public/ca.pem`, `signing-certificate-file=/run/iam/private/leaf.pem` and `signing-key-file=/run/iam/private/active.pem`. Groups uses the matching `sharewise.groups.attestation.*` files against the same CA.

The local overlay sets the IAM issuer to `https://localhost:28443`. When changing the public host or HTTPS port, set the issuer to that exact origin. Disposable k3d smoke uses `https://localhost:28445` so tests do not inherit the developer origin.

To export the **public Credential Signing CA** from the local cluster:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise deploy/backend -- cat /run/iam/public/ca.pem
```

On the university Compose host, `./scripts/iam-keys.sh export` mounts **only** the public CA volume. The PEM may be distributed through configuration management to future extracted microservices; each verifier must bind that Credential Signing CA to the approved issuer, audience, algorithm, token profile and certified signer purpose/identity. There is no public JWKS endpoint or automated cross-host trust distribution yet. A future container can mount the public CA read-only, but must never mount a private store.

**Production reuse.** Kubernetes deployments follow the cert-manager Issuers and Certificates in the infrastructure checkout's `cluster/base/pki/`. Compose-shaped hosts reuse `deploy/iam-key-init/Dockerfile`: run `init-credential-ca.sh` against protected CA volumes, then `init-jwt-keys.sh` with `JWT_CA_DIR` for each authority. Gate signer startup on successful CA and leaf jobs. Mount leaf material read-only into the signer and **only the public CA** into other services.

This is the **key-lifecycle portion**, not a standalone production stack. Apart from the single-host tooling in [`host/`](host/README.md), which runs the shipped `compose.yaml` itself, the project ships no other orchestration. cert-manager renews k3d leaves; Compose leaf renewal is the explicit `reissue` mode.

For a durable Compose installation, keep **`SHAREWISE_CREDENTIAL_CA_MODE=require-existing`** and **`SHAREWISE_IAM_KEY_MODE=require-existing`** after provisioning. This refuses startup if the CA or signing stores disappear, rather than silently creating a different identity. On the *first* approved provisioning only, set `generate-if-absent` and run the CA job then the leaf jobs. The [host bootstrap](host/README.md#the-bootstrap) applies that sequence. Do not use the local sample issuer or Compose store identity for public deployments.

Changing `SHAREWISE_IAM_ACTIVE_KEY_ID` against a populated Compose store is **not rotation**: the job rejects it. That value names the Compose volume identity, not a JOSE `kid` trust input.

Leaf renewal under the same CA is the ordinary rotation. cert-manager `Certificate` objects use `rotationPolicy: Always`. On Compose, from `deploy/`:

```bash
SHAREWISE_IAM_KEY_MODE=reissue ./scripts/jwt-keys.sh iam init
SHAREWISE_GROUPS_KEY_MODE=reissue ./scripts/jwt-keys.sh groups init
```

Then return both modes to `require-existing`. Verifiers trust the CA and signer purpose/identity, so a new leaf does not require distributing a replacement public key. `ReloadingJwtSigner` reloads mounted PEM on a bounded interval. Back up the CA private material, the public trust anchor and the signing leaves. Losing a signing private key stops new issuance with that key; losing the CA private key stops new certificate issuance under that CA. Compact JWTs already issued remain verifiable until their token and path expiry while consumers still trust the public CA. Withdrawing that public CA from verifiers invalidates those paths. Session rows remain; users can sign in again after replacement trust is in place.

Emergency CA replacement on Compose, from `deploy/`:

```bash
SHAREWISE_CREDENTIAL_CA_MODE=replace-ca ./scripts/credential-ca.sh init
SHAREWISE_IAM_KEY_MODE=reissue ./scripts/jwt-keys.sh iam init
SHAREWISE_GROUPS_KEY_MODE=reissue ./scripts/jwt-keys.sh groups init
```

Then return CA and leaf modes to `require-existing` and restart the backend so verifiers load the new trust anchor. Same-CA leaf `reissue` does not require a restart: `ReloadingJwtSigner` reloads mounted leaves against the already-loaded CA. After CA replacement, a still-running process keeps the old anchor until restart, so old JWTs stay accepted and a new leaf fails PKIX against that snapshot. From the release `deploy/` directory:

```bash
docker compose restart backend
```

On the university host, run that in `/opt/sharewise/current/deploy`, or deploy the current version again as a repair. Old JWTs chained to the withdrawn root are rejected only after that restart. On k3d, ordinary `k3d.sh up` does not replace roots; cert-manager renews leaves in place. Namespace CA replacement is the disposable smoke procedure (`./deploy/scripts/test-k3d.sh`, which calls `replace_namespace_cas`, waits for reissued leaves, and restarts the disposable backend), not an operator `k3d.sh` command.

The live university Compose instance is playground data; K3s is the replacement platform, and signing keys, certificates and JWTs need not survive. There is no in-place raw-key-to-PKIX Compose cutover and no automatic rollback across that format boundary. Ordinary same-format rollback is in the [host runbook](host/README.md#rolling-back).

## Group attestation signing keys

Group Management uses an independent purpose-specific signing leaf under the same Credential Signing CA as IAM, provisioned by the `groups-key-init` job using the same key-init image and mechanics as IAM. The backend mounts the Group private leaf and the shared public CA read-only. The configured Group issuer, audience and accepted primary IAM issuer must match the intended trust configuration. Local k3d uses issuer `https://localhost:28443/api/groups/v1/domain-principal` and trusted primary issuer `https://localhost:28443`. The default audience for both authorities is `sw-api-v1`; deployments using an older custom audience must coordinate issuer and verifier configuration rather than accepting both implicitly.

Independent signing leaves are a provisioning requirement for every credential authority. Never reuse an IAM leaf or private key for Group or another authority, even under a different issuer, profile or Compose store identity: possession of the shared private key would permit signing credentials for every authority that trusts that certified identity. The default stack issues separate leaves; custom deployments must establish and audit that separation when provisioning trust material, including after service extraction. The application validates each profile's CA, purpose and identity, not a deployment-wide key list.

On k3d, cert-manager issues the Group leaf under the namespace Credential Signing CA. On Compose, authorize initial CA and leaf provisioning explicitly, then switch to `require-existing`:

```dotenv
SHAREWISE_GROUPS_KEY_MODE=generate-if-absent
SHAREWISE_GROUPS_ACTIVE_KEY_ID=groups-local-1
```

Run `./scripts/jwt-keys.sh groups init` after building the key-init image, or follow the [host bootstrap](host/README.md#the-bootstrap). Missing or mismatched material fails the provisioning job rather than generating a replacement identity. Export only the public CA for independent consumers. On k3d:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise deploy/backend -- cat /run/groups/public/ca.pem
```

On Compose:

```bash
./scripts/jwt-keys.sh groups export > ../groups-credential-ca.pem
```

The rotation constraints above apply separately to each authority. Changing `SHAREWISE_GROUPS_ACTIVE_KEY_ID` against an existing Compose store is not rotation. See [distributed authorization](../docs/architecture/distributed-authorization.md#authority-and-trust) for the trust and binding rules.

## Cluster configuration and secrets

Launch decisions for the local cluster live in [`deploy/k3d/launch.py`](k3d/launch.py). The profile fixes the cluster name, host ports, IAM issuer and kubeconfig path. Generated TLS material is `deploy/.k3d/assets/tls/`. Database passwords and application secrets are Kubernetes Secrets in the workload namespace. The Docker socket is mounted only on the local registry proxy so the node can pull images built on the host daemon; application workloads do not mount it.

The university Compose host loads `deploy/.env` from the host bootstrap. That file contains public hostname, bind addresses, host ports, project name, IAM and Group issuer/audience/store-identity/mode and image digests; **no passwords or signing-key bytes**. See the [university Compose stack](../docs/development/production-compose.md) and [host runbook](host/README.md).

The Docker socket confers extensive control of the host and is appropriate only for trusted local development and acceptance. A Dev Container and the Docker host share the daemon, **not** a network namespace: open the published HTTPS URL from the daemon-host browser.

## Upgrading existing account profiles

The required-display-name migration preserves valid existing names, replaces NULL names and creates missing profiles using `User ` followed by the last eight UUID hexadecimal characters. It does not derive names from email or require uniqueness. All accounts, including disabled accounts, receive profiles; credentials and sessions are unchanged.

Upgrade the database and application as a coordinated release. Stop application writers, back up persistent state, and deploy matching backend/frontend versions with the Flyway migration. The old registration path does not create profiles and the old Account form can clear names, so do not run the old application against the migrated schema or the new backend with the old registration form. Verify the migration on a copy of existing data and exercise registration, own-name update and profile lookup after deployment. Reverting only the image does not revert the schema; use the tested backup/recovery procedure if a rollback is required.

## Disposable end-to-end acceptance

Local smoke is `./deploy/scripts/test-k3d.sh`, described under [Local k3d cluster](#local-k3d-cluster). It exercises IAM, Groups and Finance through `https://localhost:28445`, then the private in-cluster authorization fixture. On success it removes the disposable namespaces and that run's unique image tags; on failure it keeps the namespaces. `--keep` retains them for inspection. `--browser` is not supported on k3d.

University-host smoke stays with the host deploy script; see the [host runbook](host/README.md).

For independent production-image smoke checks, use `./scripts/test-images.sh`. Focused static/integration tests run with `python3 -m unittest discover -s tests -p 'test_*.py' -v` (Nginx, OpenSSL and `envsubst` are needed for the Nginx tests; kubectl is needed for overlay renders). Major implementation phases must satisfy the [local smoke gate](../docs/development/ai-development-workflow.md#6-perform-local-deployment-smoke-and-manual-acceptance) before merge.

## Modulith performance benchmark

`./deploy/scripts/bench-k3d.sh` measures public HTTPS Finance load on a fresh disposable namespace. It is outside CI. Reports stay in ignored `deploy/.local/bench/<scenario>.result.json`. See the [modulith performance benchmark](../docs/development/benchmark.md) for scenarios and teardown. The client, manifests and application images all come from this checkout.

## Cleanup and leftover Compose state

Ordinary local shutdown is `./deploy/scripts/k3d.sh down`. A full local reset is `destroy --yes`. Cleanup of leftover Compose volumes is deliberately separate and always requires interactive confirmation or an explicit `--yes`. From `deploy/`:

```sh
./scripts/cleanup.sh test                # Destroy default leftover disposable test project + volumes
./scripts/cleanup.sh test sharewise-local-smoke2
./scripts/cleanup.sh tests               # Discover and destroy leftover disposable smoke and benchmark projects
./scripts/cleanup.sh tls                 # Replace leftover Compose TLS only; preserve database/passwords
./scripts/cleanup.sh local               # DANGER: delete leftover Compose database + local Compose configuration
```

`local` removes leftover Compose data/credential/certificate/**IAM and Group signing-key** volumes and ignored `deploy/.env`/`.local` state. It does not delete `deploy/.k3d/`. `tests` discovers projects by Docker's Compose project labels and the reserved smoke and benchmark prefixes, including orphaned test volumes. The `tls` mode stops a leftover Compose stack and removes just its TLS volume and local certificate files.

If `k3d.sh up` fails, inspect `k3d.sh status` and `k3d.sh logs`. Database role initialization happens **only on an empty database volume**; do not destroy the cluster to retry a persistent installation unless you intend to lose data. A backend readiness failure may indicate unavailable PostgreSQL, migration failure or missing keys. University-host diagnosis remains in the [host runbook](host/README.md).
