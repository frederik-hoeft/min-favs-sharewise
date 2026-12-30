# Deployment

This guide is the operator runbook for ShareWise's Kubernetes deployments. The [deployment topology](../docs/architecture/deployment.md) explains the shared workload graph, the developer, staging and production profiles and repository ownership. Cluster manifests, overlay composition, SOPS creation rules and Flux objects live in the [infrastructure repository](https://gitlab.gwdg.de/min-favs/infrastructure). Local launchers that render or bootstrap desired state require `SHAREWISE_INFRA_CHECKOUT` to name that worktree; the Dev Container Compose service sets it to `/workspace/deploy/.infra/infrastructure`. Clone the GitLab repository to that path, or point the variable at an existing checkout. Tooling never fetches or rebases the nested checkout.

Supported operator paths from this tree are the developer k3d cluster, disposable smoke and benchmark on that cluster, and Flux-managed local staging. The production overlay names `https://sharewise.hoeft.foo`; native university K3s bootstrap and cutover are a [separate rollout task](../docs/internal/tasks/p9.1c-production/plan.md#deferred-task---p91c-university-rollout-original-c1). Frozen-host SSH and last-known Compose operations live in the [university access guide](university.md).

## Prerequisites

You need Docker Desktop and this repository opened in the Dev Container. After a rebuild that includes the pins in `deploy/k3d/versions.env`, the container has k3d, kubectl, sops, age, flux, helm and cmctl on `PATH`. The launchers talk to the host Docker daemon; they do not run a nested daemon. `k3d.sh up`, `test-k3d.sh`, `bench-k3d.sh`, and staging `up`, `encrypt`, `flux` and `bootstrap` need `SHAREWISE_INFRA_CHECKOUT` pointing at a worktree that contains `cluster/base/kustomization.yaml`. Outside the Dev Container, export that variable yourself. `status`, `logs`, `down` and `destroy` do not need it.

## Local k3d cluster

From the repository root:

```sh
./deploy/scripts/k3d.sh up
./deploy/scripts/k3d.sh status
./deploy/scripts/k3d.sh logs
./deploy/scripts/k3d.sh down
./deploy/scripts/k3d.sh destroy --yes
```

`up` creates or starts `sharewise-local-k3d` and the loopback image registry, builds working-tree images, and waits until the probes and modulith are Ready. It also applies packaged Traefik metrics configuration and installs the pinned kube-prometheus-stack chart into namespace `monitoring`. A monitoring install failure is printed and does not fail application readiness. After a successful rollout it removes the previous unique image tags (not `:dev`). `down` stops the cluster and the registry and keeps their volumes. `destroy --yes` deletes the cluster, the registry, recorded unique developer and disposable tags, and local database credential files under `deploy/.k3d/assets/secrets`; it keeps ingress TLS. The dedicated kubeconfig is `deploy/.k3d/kubeconfig`; the launcher does not change `~/.kube/config`. Grafana is a separate origin on the Docker-host loopback at `http://127.0.0.1:18183` (Traefik entrypoint `grafanaweb`, Host `127.0.0.1`). There is no Grafana Host on `https://localhost:28443`. From the Dev Container, keep Host `127.0.0.1` and connect through the Docker host:

```sh
curl -sS --connect-to 127.0.0.1:18183:host.docker.internal:18183 \
  http://127.0.0.1:18183/api/health
```

Open `http://127.0.0.1:18183` in a browser on the Docker daemon host. Anonymous access is disabled. Print the generated admin login with `./deploy/scripts/k3d.sh grafana` (Secret `kube-prometheus-stack-grafana` keys `admin-user` and `admin-password`). Folder **ShareWise** has Cluster and workload, GitOps and rollout, Application and ingress, and Database dashboards. Empty panels are missing scrape, not a successful zero. Developer k3d has no Flux, so GitOps panels stay empty (not applicable). Staging Grafana is `https://sharewise-staging-grafana.hoeft.foo` with a separate Transport-CA leaf and Grafana authentication. Cloudflare Access is an extra control on the public hostnames when the connector is selected.

The cluster is one K3s node. A loopback registry proxy (`127.0.0.1:15000`) makes `dev.sharewise.local` images built on the host visible to the node. Packaged Traefik is the only HTTP edge: it terminates TLS, routes `/api` to the modulith and other `Host(localhost)` paths to the frontend Service. Frontend Nginx serves the static export on port 80. PostgreSQL and the backend have no host ports. Bootstrap writes a Credential Signing CA and a Transport CA per namespace; cert-manager issues leaves. The application mounts PEM files and does not call the Kubernetes API.

```mermaid
flowchart TB
  subgraph host["Docker daemon host"]
    browser["Browser<br/>https://localhost:28443"]
    grafanaBrowser["Browser<br/>http://127.0.0.1:18183"]
    daemon["Docker daemon"]
    registry["k3d-sharewise-local-registry<br/>127.0.0.1:15000"]
  end
  curlClient["Dev Container curl<br/>Host localhost via host.docker.internal"]

  subgraph cluster["k3d sharewise-local-k3d"]
    lb["serverlb"]
    kapi["K3s API :6443"]
    traefik["Traefik<br/>web 80 / websecure 443<br/>grafanaweb 18183<br/>smokeweb 9101 / smokewebsecure 9443<br/>fixturewebsecure 9444 in-cluster"]
    cm["cert-manager"]

    subgraph probes["namespace sharewise-probes"]
      pserver["probe-server + PVC"]
      pclient["probe-client"]
    end

    subgraph dev["namespace sharewise"]
      fe["frontend static :80"]
      be["backend :8080 / metrics :9091"]
      pg["postgres PVC"]
      exporter["postgres-exporter :9187"]
      pki["Credential Signing CA<br/>Transport CA"]
    end

    subgraph monitoringNs["namespace monitoring"]
      grafana["Grafana :3000"]
      prom["Prometheus"]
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
  grafanaBrowser --> lb
  curlClient --> lb
  registry -->|reads host images| daemon
  lb -->|18180 to 80, 28443 to 443<br/>18183 to 18183<br/>18181 to 9101, 28445 to 9443| traefik
  lb -->|16443 to 6443| kapi
  traefik -->|Host localhost and /api| be
  traefik -->|Host localhost| fe
  traefik -->|Host 127.0.0.1 grafanaweb| grafana
  traefik -->|smokewebsecure Host localhost /api| sbe
  traefik -->|smokewebsecure Host localhost| sfe
  traefik -.->|fixturewebsecure unpublished| fixture
  jobs -->|in-cluster 9443 and 9444| traefik
  pclient --> pserver
  be --> pg
  exporter --> pg
  prom -->|9091| be
  prom -->|9187| exporter
  prom -->|9100| traefik
  grafana --> prom
  sbe --> spg
  cm --> pki
  cm --> spki
  registry -.->|node pulls| cluster
```

Developer workloads live in `sharewise`. Disposable smoke and benchmark share this cluster as `sharewise-smoke`, with their own Postgres volume, secrets, keys and the `18181`/`28445` host pair. Occupied disposable namespaces are refused. Probe workloads in `sharewise-probes` confirm that a unique image tag actually rolled. HTTP smoke from the Dev Container uses `--connect-to` on the host ports; the e2e and bench Jobs run in unpublished `sharewise-smoke-client` and talk to Traefik in-cluster. The private fixture listens on Traefik `fixturewebsecure` (`9444`) with no host port; the public origin must not serve it. The Kubernetes API is `127.0.0.1:16443` on the load balancer, mapped to kube-apiserver `:6443`, not to Traefik.

Open **https://localhost:28443/** in a browser on the **Docker daemon host**. HTTP on `127.0.0.1:18180` redirects to that origin. IAM cookies are hostname-scoped, not port-scoped: developer `:28443` and disposable smoke `:28445` share one localhost cookie jar, so use a separate browser profile for each.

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

`--keep` retains the disposable namespaces for diagnosis.

To reset developer data, `./deploy/scripts/k3d.sh destroy --yes` then `up`. That deletes cluster volumes.

The developer PostgreSQL instance is reachable only inside the cluster. From the Dev Container:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise statefulset/postgres -- psql -U postgres -d sharewise
```

Prefer the `sharewise_app` role for inspection once you have its password from `secret/sharewise-db-backend`. The PostgreSQL exporter uses `sharewise_monitor` from `secret/sharewise-db-monitor`; that Secret is not mounted into PostgreSQL. Local `k3d.sh up` and disposable smoke generate the monitor password, apply `sharewise-db-monitor` from that file, and run `cluster/base/initdb/20-monitor-role.sh` as the postgres superuser after the database is Ready. A failed monitor-role apply leaves PostgreSQL and the application Ready; the exporter stays down. Disposable smoke never publishes PostgreSQL on the host.

## Local staging k3d

Staging rehearses the production-shaped workload graph with a **CI-released** backend `production` and frontend `static` image pair. It is a second k3d cluster, not a namespace on the developer cluster. Working-tree `k3d.sh up`, disposable smoke and the named benchmark stay on `sharewise-local-k3d`.

The canonical origin is always `https://sharewise-staging.hoeft.foo`. IAM/Group issuers, Traefik Host match, the ingress certificate SAN and forwarded Host/proto/port agree with that name whether or not a Cloudflare connector is running. Grafana is a second origin on the same Traefik HTTPS listener, `https://sharewise-staging-grafana.hoeft.foo`, with leaf `sharewise-grafana-tls`. ShareWise cookies are host-only, so the application origin has a distinct cookie jar from developer `localhost:28443` and from Grafana.

The diagram below is the local staging cluster. Direct access hits Traefik on the published host ports. The optional Cloudflare connector is an outbound tunnel to the same Traefik Service; it does not replace the origin.

```mermaid
flowchart TB
  subgraph host["Docker daemon host"]
    chromeDirect["Dedicated Chrome profile<br/>MAP both Hosts to 127.0.0.1<br/>host 443 to 28447"]
    chromePublic["Ordinary browser<br/>public DNS and Access"]
  end
  cfEdge["Optional Cloudflare HTTPS and Access"]
  subgraph cluster["k3d sharewise-staging-k3d"]
    lb["serverlb<br/>18182 HTTP / 28447 HTTPS"]
    traefik["Traefik"]
    cf["Optional cloudflared"]
    flux["Flux"]
    subgraph sharewiseNs["namespace sharewise"]
      fe["frontend"]
      be["backend"]
      pg["postgres PVC"]
      exporter["postgres-exporter"]
    end
    subgraph monitoringNs["namespace monitoring"]
      grafana["Grafana"]
      prom["Prometheus"]
    end
  end
  git["Infrastructure GitLab repository"]
  chromeDirect -->|Host and SNI staging Hosts| lb
  chromePublic --> cfEdge
  cf <-->|Outbound tunnel| cfEdge
  lb --> traefik
  cf -->|Verified HTTPS| traefik
  traefik -->|application Host /api| be
  traefik -->|application Host| fe
  traefik -->|Grafana Host| grafana
  be --> pg
  exporter --> pg
  prom --> be
  prom --> exporter
  grafana --> prom
  git --> flux
  flux --> cluster
```

From the repository root:

```sh
./deploy/scripts/staging-k3d.sh up
./deploy/scripts/staging-k3d.sh flux
./deploy/scripts/staging-k3d.sh bootstrap
./deploy/scripts/staging-k3d.sh status
./deploy/scripts/staging-k3d.sh logs
./deploy/scripts/staging-k3d.sh down
./deploy/scripts/staging-k3d.sh destroy --yes
```

`encrypt` is first-time only: it encrypts a new plaintext `secrets.enc.yaml`. Tracked staging ciphertext is already encrypted; edit it with `sops` as below.

`up` creates or starts `sharewise-staging-k3d` and installs pinned cert-manager and pinned Flux controllers. It does not create the application namespace, mint CAs, or apply workloads. `flux` ensures those Flux controllers are present and Ready; if `flux-system/source-controller` already exists it only waits. `bootstrap` applies the `sharewise` Namespace and, on a first install, the one-time `postgres-data` claim from `cluster/bootstrap/postgres-data.yaml`, mints namespace CAs, writes the GitLab read credential and age key into `flux-system`, and applies `cluster/flux/staging` so Flux reconciles `cluster/overlays/staging` from Git with SOPS decryption. Manual overlay, Secret and connector apply (`apply`, `secrets`, `connector`, `restart`) is refused; those objects belong in reviewed infrastructure commits.

A fresh bootstrap follows protected `main`. To rehearse a trusted remote feature branch instead, pass it on that same bootstrap: `./deploy/scripts/staging-k3d.sh bootstrap --infra-branch task/example`. The GitRepository apply already names that branch; Flux does not reconcile `main` first. The flag also switches an existing cluster. Re-bootstrap without the flag keeps the live selection; `--infra-branch main` returns to the default. The nested checkout is not fetched or switched. Production remains on protected `main`. Observe Ready conditions and revisions with `kubectl --kubeconfig deploy/.k3d/staging/kubeconfig -n flux-system get gitrepository,kustomization`; an older artifact revision is not acceptance of a newly selected branch. Staging and production overlays omit the claim so Flux cannot recreate a missing volume as an empty database. If signing CAs, `sharewise-ready`, or database Secrets exist without `postgres-data`, bootstrap refuses. If the claim and database Secrets or `sharewise-ready` remain but CA roots are gone, bootstrap refuses implicit root replacement; restore the CA Secrets or run `destroy --yes`. `down` stops the cluster and **keeps** `postgres-data`, CAs and Secrets. `destroy --yes` deletes the cluster and those volumes. The overlay declares the reviewed GitLab digest pair; operators replace those image refs in a reviewed infrastructure commit when promoting a release. The node pulls the images using the `gitlab-registry` pull secret. Staging commands never write `deploy/.k3d/kubeconfig` or `~/.kube/config`, and they do not start or stop `sharewise-local-k3d` or its registry. The dedicated kubeconfig is `deploy/.k3d/staging/kubeconfig`.

Write a GitLab deploy-token username and password to gitignored `deploy/.k3d/flux-git` (mode 0600). Use a read-only `read_repository` token, not the registry deploy token and not cluster-admin credentials. Flux pulls `https://gitlab.gwdg.de/min-favs/infrastructure.git`. Staging already tracks `secrets/secrets.enc.yaml` for Flux `sharewise-staging-secrets`; edit that ciphertext with `sops` as below. The staging overlay comments the cloudflared Component out by default; uncomment it in a reviewed infrastructure commit after coordinating the public hostname. Flux healthChecks omit it so a missing token does not hold application Ready. Prune removes a previously reconciled connector when the Component is omitted. Do not `destroy` unless the database should be wiped. Overlay image pins, Flux diagnosis and the standalone GitOps bootstrap runbook (`docs/gitops-bootstrap.md` in the infrastructure checkout) live in the infrastructure repository.

After bootstrap, inspect Flux objects, then wait for each origin on its owning Kustomization. Skip the application fence when you only need Grafana during an application failure.

```sh
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n flux-system get gitrepository,kustomization
```

Application origin TLS (`sharewise-staging` healthChecks backend, frontend, postgres and `sharewise-tls`):

```sh
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  wait --for=condition=Ready kustomization/sharewise-staging -n flux-system --timeout=10m
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  wait --for=condition=Ready certificate/sharewise-tls -n sharewise --timeout=180s
```

Grafana Host TLS (`sharewise-grafana-edge`; does not wait on `sharewise-staging`):

```sh
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  wait --for=condition=Ready kustomization/sharewise-grafana-edge -n flux-system --timeout=10m
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  wait --for=condition=Ready certificate/sharewise-grafana-tls -n sharewise --timeout=180s
```

A Ready Grafana leaf is origin TLS, not the Grafana process. For `/login` and ShareWise dashboards, reconcile monitoring in `dependsOn` order (independent of `sharewise-staging`) and wait until Deployment `kube-prometheus-stack-grafana` is Ready and Secret `monitoring/grafana-admin` exists; otherwise the Host can return 502. Empty ShareWise panels before `sharewise-monitoring-config` is Ready mean missing dashboards or PodMonitors, not a scrape failure.

```sh
flux --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n flux-system reconcile kustomization sharewise-monitoring-policies --timeout=10m
flux --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n flux-system reconcile kustomization sharewise-monitoring-stack --timeout=10m
flux --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n flux-system reconcile kustomization sharewise-monitoring-config --timeout=10m
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n monitoring rollout status deploy/kube-prometheus-stack-grafana --timeout=180s
```

Confirm the GitRepository artifact revision, the relevant Kustomization Ready conditions, and the backend/frontend image digests. Promotion, compatible revert and Flux diagnosis are documented in the [infrastructure README](https://gitlab.gwdg.de/min-favs/infrastructure). Git revert does not undo Flyway or business writes. The `postgres-data` claim is provisioned once at bootstrap and is not part of the Flux overlay.

### SOPS creation and Flux decryption

Environment Secrets (GitLab pull access, database passwords and the optional tunnel token) use SOPS with age. Staging and production each have their own age key and ciphertext. The Dev Container image installs pinned `sops` and `age` from `deploy/k3d/versions.env`; rebuild the container after that pin lands. `.gitignore` only hides an **untracked** `secrets.enc.yaml`; a tracked ciphertext file is ordinary Git content. Never copy `secrets.example.yaml` over a file that already exists.

First-time provisioning of an environment that has no `secrets.enc.yaml` yet: copy the example to that path, replace placeholders, then encrypt. Do not add a dockerconfigjson `auth` field; Kubernetes prefers it over username/password. Replace the GitLab username and password and the tunnel token. Replace each database password with `openssl rand -hex 32` (64 lowercase hex characters, no newline). Application and migrator passwords must differ from each other. The `sharewise-db-backend` app and migrator values must be the same bytes as the matching keys on `sharewise-db-postgres`; PostgreSQL init reads the postgres Secret and the backend mounts the backend Secret. `sharewise-db-monitor` holds only the exporter login password; do not copy it onto the postgres or backend Secrets. `10-create-roles.sh` rejects invalid hex and a failed first start leaves a non-empty PVC that will not re-init. Released environments apply `20-monitor-role.sh` as Job `postgres-monitor-role` after PostgreSQL is Ready, on both empty and retained volumes, because initdb never receives the monitor password; the procedure is in the infrastructure [GitOps bootstrap runbook](https://gitlab.gwdg.de/min-favs/infrastructure/-/blob/main/docs/gitops-bootstrap.md). For an established `postgres-data` volume, reuse the passwords already in the cluster instead of minting new ones.

Ciphertext lives in the infrastructure Git repository (`$SHAREWISE_INFRA_CHECKOUT/cluster/overlays/<env>/secrets.enc.yaml`, staging under `overlays/staging/secrets/`). Staging already tracks that file; edit it with `sops`. First-time provisioning is only for an overlay whose ciphertext is **absent** (production in this tree). Use the guarded copy, placeholder-edit, encrypt and stage sequence in `docs/gitops-bootstrap.md` in the infrastructure checkout. Do not `git add` until encryption has succeeded.

Local staging's first encrypt of a new plaintext file, if you ever recreate it, is `./deploy/scripts/staging-k3d.sh encrypt` from the application root.

`encrypt` uses a local staging key as the `--age` recipient and does not require a populated `age:` field in git. It refuses a file that already contains `sops:` metadata. Put a recipient in the infrastructure repository's `cluster/.sops.yaml` only when it is the shared environment key that belongs in git. Encrypted manifests carry their own recipient metadata. Staging and production must not share a key. Do not use age 1.4.0 default post-quantum `age1pq` recipients until Flux supports them. Creation rules versus Flux decryption are documented in the [infrastructure README](https://gitlab.gwdg.de/min-favs/infrastructure).

Routine edits of tracked ciphertext use the established age key and keep the file encrypted on disk. Scope the key to the `sops` command so a later production encrypt in the same shell cannot inherit it:

```sh
SOPS_AGE_KEY_FILE="$PWD/deploy/.k3d/sops-age-staging.key" \
  sops "$SHAREWISE_INFRA_CHECKOUT/cluster/overlays/staging/secrets/secrets.enc.yaml"
sha256sum "$SHAREWISE_INFRA_CHECKOUT/cluster/overlays/staging/secrets/secrets.enc.yaml" \
  | awk '{print $1}' > "$SHAREWISE_INFRA_CHECKOUT/cluster/overlays/staging/postgres-monitor-role/sops.sha256"
git -C "$SHAREWISE_INFRA_CHECKOUT" add \
  cluster/overlays/staging/secrets/secrets.enc.yaml \
  cluster/overlays/staging/postgres-monitor-role/sops.sha256
git -C "$SHAREWISE_INFRA_CHECKOUT" diff --cached -- \
  cluster/overlays/staging/secrets/secrets.enc.yaml \
  cluster/overlays/staging/postgres-monitor-role/sops.sha256
```

The hash recreates Job `postgres-monitor-role` and rolls `postgres-exporter` so GitOps password rotation updates both the database role and the running exporter environment. The canonical procedure is the infrastructure [GitOps bootstrap runbook](https://gitlab.gwdg.de/min-favs/infrastructure/-/blob/main/docs/gitops-bootstrap.md). Verify the staged ciphertext still contains `sops:` and `ENC[` values before committing in the infrastructure repository. Do not generate a new age key for those edits. Flux `sharewise-staging-secrets` lists `secrets.enc.yaml`. `bootstrap` installs the age key into `flux-system` as `sops-age`.

`SOPS_AGE_KEY_FILE` overrides the default key path `deploy/.k3d/sops-age-staging.key`. Do not commit plaintext Secrets or the age private keys. A production age key and recipient belong to native rollout; `staging-k3d.sh encrypt` only encrypts a new staging plaintext file. `sharewise-origin` is a content-hashed ConfigMap, so changing the issuer literals rolls the backend. Traefik Host match and forwarded headers are separate overlay fields and must be updated with those issuers.

### Direct access and local trust

Reach both origins on the Docker daemon host without changing the URL. Traefik matches Host `sharewise-staging.hoeft.foo` and `sharewise-staging-grafana.hoeft.foo`. HTTP on host port `18182` redirects both Hosts to HTTPS on port 443. k3d publishes that HTTPS listener as `127.0.0.1:28447`. The Kubernetes API is `127.0.0.1:16444`. Those ports are reserved so the developer cluster cannot bind them.

Use the independent application and Grafana waits above before curling. Grafana TLS does not wait on `sharewise-staging`.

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
curl -fsS --cacert deploy/.k3d/staging/tls/ca.pem \
  --connect-to sharewise-staging-grafana.hoeft.foo:443:host.docker.internal:28447 \
  -o /dev/null -w '%{http_code} %{ssl_verify_result}\n' \
  https://sharewise-staging-grafana.hoeft.foo/login
```

Diagnose with ordinary `kubectl --kubeconfig deploy/.k3d/staging/kubeconfig` commands. Disposable `test-k3d.sh` still owns working-tree application smoke.

K3s Secrets encryption at rest is a native production concern. This local k3d rehearsal keeps cluster state on the Docker volume k3d already isolates; it does not pass `--secrets-encryption`.

#### Browser access without Cloudflare

The application origin stays `https://sharewise-staging.hoeft.foo` and Grafana stays `https://sharewise-staging-grafana.hoeft.foo`. Opening those URLs with `:28447` as the origin port would change the origin, so the browser must resolve both names to `127.0.0.1` on the Docker daemon host and send HTTPS to host port 443, which you forward to `28447`. Run the browser on the Docker daemon host, not inside the Dev Container. Open the `https://` URLs directly; host port `18182` is the HTTP redirect listener, not host port 80.

Forward host 443 to the published HTTPS port. `socat` is one way on a Unix Docker daemon host (the machine that publishes `127.0.0.1:28447`). Run it in a second **host** terminal, not a Dev Container terminal, and leave it running until you are done with the browser:

```sh
sudo socat TCP-LISTEN:443,fork,reuseaddr,bind=127.0.0.1 TCP:127.0.0.1:28447
```

Start a dedicated Chrome profile so the resolver rules apply even when another Chrome window is already open, and so the Transport CA lives only in that profile. On Linux:

```sh
google-chrome \
  --user-data-dir="${HOME}/.config/sharewise/chrome-staging" \
  --host-resolver-rules="MAP sharewise-staging.hoeft.foo 127.0.0.1,MAP sharewise-staging-grafana.hoeft.foo 127.0.0.1"
```

The Chrome flags also work with `chrome.exe` and a profile directory such as `%LOCALAPPDATA%\sharewise\chrome-staging` when host 443 already forwards to `28447`. This guide documents that forward with Unix `socat`. Prefer `--host-resolver-rules` over a hosts file: these names can have public AAAA records, and a `127.0.0.1` hosts entry does not stop Chrome from using IPv6.

In that Chrome profile, open `chrome://settings/certificates`, choose **Authorities**, import `deploy/.k3d/staging/tls/ca.pem` from the repository on the Docker host, and enable trust for identifying websites. That file is the cluster Transport CA, the same trust curl uses with `--cacert`. Bootstrap writes it; a replaced Transport CA needs a fresh import. Do not disable certificate verification.

Then open `https://sharewise-staging.hoeft.foo/` and `https://sharewise-staging-grafana.hoeft.foo/login`. Anonymous Grafana access is off. Print the Grafana admin login (do not paste it into tickets or transcripts):

```sh
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n monitoring get secret grafana-admin \
  -o jsonpath='{.data.admin-user}' | base64 -d; echo
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n monitoring get secret grafana-admin \
  -o jsonpath='{.data.admin-password}' | base64 -d; echo
```

Folder **ShareWise** has the same four dashboards as developer k3d. Empty panels are missing scrape.

Keep this MAP profile off the public Cloudflare hostnames. It sends those names to `127.0.0.1`, so it never exercises Access or Cloudflare's certificate.

#### Browser access with Cloudflare

When the cloudflared Component is uncommented and the dashboard hostnames are live, use an ordinary browser profile. Public DNS already maps both Hosts; Cloudflare presents a publicly trusted certificate and Access in front of Traefik. Trust the public edge, complete the Access login, and do not import the Transport CA into that profile. Configure the tunnel and Access applications as in [Optional Cloudflare Tunnel](#optional-cloudflare-tunnel).

The MAP profile remains the way to reach the origin while Access or the connector is down. Successful Access login does not prove the Transport CA path, and a healthy direct origin does not prove the tunnel.

### Optional Cloudflare Tunnel

Cloudflare Tunnel is an additive Deployment. It does not change the application origin, issuers or ingress certificate. Flux healthChecks omit it, so a missing or failed connector does not hold application Ready. The staging overlay comments the cloudflared Component out by default and decrypts `cloudflared-tunnel` from `secrets.enc.yaml` when that document is present. Uncomment the Component in a reviewed commit after coordinating the hostname. The production overlay omits the Component. `cluster/overlays/cloudflared` selects the same Component without copying the application overlay.

If generated `cloudflared-config` or `cloudflared-credentials` objects remain from an earlier staging install, delete them before Flux creates the replacement Deployment that uses Secret `cloudflared-tunnel`:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/staging/kubeconfig"
kubectl delete deploy cloudflared -n sharewise --ignore-not-found
kubectl delete configmap cloudflared-config -n sharewise --ignore-not-found
kubectl delete secret cloudflared-credentials -n sharewise --ignore-not-found
```

The connector reads `TUNNEL_TOKEN` from Secret `cloudflared-tunnel` and verifies Traefik with `TUNNEL_ORIGIN_CA_POOL=/run/origin-ca/ca.pem`. Routes live in the Cloudflare dashboard, not in generated YAML. Each dashboard public hostname for this connector must send HTTPS to Traefik inside the cluster, not to a Docker-host port:

| Dashboard field | Application origin | Grafana origin |
| --- | --- | --- |
| Service URL | `https://traefik.kube-system.svc.cluster.local:443` | same |
| Origin Server Name | `sharewise-staging.hoeft.foo` | `sharewise-staging-grafana.hoeft.foo` |
| HTTP Host Header | same as Origin Server Name | same as Origin Server Name |
| Certificate Authority Pool | `/run/origin-ca/ca.pem` | same |

Origin Server Name selects the Traefik leaf: `sharewise-tls` for the application Host and `sharewise-grafana-tls` for Grafana. If it is empty, Traefik serves its default certificate and Cloudflare returns 502. Certificate Authority Pool is the in-container Transport CA path on the connector pod; leave TLS verification enabled. The Deployment also sets `TUNNEL_ORIGIN_CA_POOL` to that same path. Enable connector-side Access JWT validation and a separate Access application for each hostname, with distinct audiences. Cloudflare's public certificate is independent of the cluster origin certificate. Do not put production tunnel credentials in the staging Secret. Removing the connector leaves the direct host path and application config unchanged. The GitOps bootstrap runbook in the infrastructure checkout is the complete hostname and Access sequence.

## Promotion, rollback and recovery

CI publishes a complete backend `production` plus frontend `static` digest pair in `image-release/release.json`. Copying those pins into overlays, compatible Git revert and Flux diagnosis are documented in the [infrastructure README](https://gitlab.gwdg.de/min-favs/infrastructure). Application CI does not write the infrastructure repository. Git revert does not undo Flyway, business rows, CA roots or the `postgres-data` claim.

Failed first PostgreSQL init with placeholder passwords dirties the PVC. Destroy that cluster rather than retrying init against the leftover volume. Recreating hashed `sharewise-origin` or image digests rolls backend and frontend; postgres PVC is kept and init does not rerun.

Rotating compromised staging tokens: revoke the old GitLab deploy and Cloudflare connector credentials first. Edit the tracked ciphertext with the routine `sops` plus `sops.sha256` procedure above (any ciphertext change, including registry or tunnel tokens, must refresh that hash). `staging-k3d.sh encrypt` is first-time only and writes the hash after encryption; it refuses an already-encrypted file. Merge the ciphertext and hash so Flux replaces `gitlab-registry` and `cloudflared-tunnel` and rolls the monitor-role Job and postgres-exporter. Replace `deploy/.k3d/flux-git` and run `bootstrap` so the `flux-git` Secret in `flux-system` is rewritten. Restart `deployment/cloudflared` after a tunnel-token change. `destroy --yes` wipes Postgres, CAs and database passwords and is unrelated to token rotation. If the tunnel UUID changes, retarget DNS/cfargotunnel.com; origin TLS stays `sharewise-staging.hoeft.foo` with CA pool `/run/origin-ca/ca.pem`.

## State reset and root replacement

Developer data reset is `k3d.sh destroy --yes` then `up`. Staging data reset is `staging-k3d.sh destroy --yes` then `up` and `bootstrap`, with new `openssl rand -hex 32` database passwords if the volume is gone. Those commands delete cluster volumes. `down` keeps them.

Leaf renewal under the same CA is ordinary: cert-manager reissues leaves and `ReloadingJwtSigner` reloads mounted PEM. Namespace CA replacement on the developer cluster is the disposable smoke procedure (`./deploy/scripts/test-k3d.sh`, which calls `replace_namespace_cas`, waits for reissued leaves, and restarts the disposable backend), not an operator `k3d.sh` command. Staging bootstrap refuses implicit root replacement when database Secrets or `sharewise-ready` remain. Restore the CA Secrets from backup or accept a full `destroy --yes`. Withdrawing the public Credential Signing CA from verifiers invalidates issued JWTs; session rows remain and users sign in again after replacement trust is in place.

## Production overlay

The production overlay in the infrastructure repository pins origin `https://sharewise.hoeft.foo`, the released Component (ingress, certificate, pull secret, hashed origin) and placeholder registry refs until an accepted digest pair is promoted. It is the intended native-host desired state. This tree does not install K3s on the university VM, mint production age recipients, or attach the production Cloudflare tunnel. Those steps belong to the university rollout task after host preflight.

## University host

SSH, browser SOCKS access and last-known frozen Compose layout are documented in [university.md](university.md). Do not run retired in-tree host scripts against that VM. Native cutover remains separately authorized.

## Production image base updates

The backend image packages the executable modulith from the Maven reactor (`src/backend/sharewise/hosts/modulith/target/sharewise-0.0.1-SNAPSHOT.jar`); the authority and client libraries are dependencies of that host, not separately deployed images. The smoke-only fixture is packaged separately and the production image excludes test support. See [application composition](../docs/architecture.md#physical-artifacts-and-composition).

The current Dockerfiles use release-tagged (not digest-pinned) upstream images for Maven/Temurin, Debian, Node, Nginx and PostgreSQL. These tags are **mutable**: rebuilding the same commit later can resolve different base layers. Debian `apt-get` and npm dependency download behavior can also change over time. Kaniko's `--reproducible` flag removes build timestamps but does not freeze all build inputs. The validated output digests in the CI release descriptor are the references for deployment and rollback, not proof of bit-for-bit rebuild reproducibility.

For stronger reproducibility, a reviewed follow-up should resolve **current, verified multi-platform index digests** for each base (for example, using `docker buildx imagetools inspect <image:tag>` on a Docker-capable machine), replace the relevant `FROM` references with `image:tag@sha256:<verified-index-digest>`, and pin the deployment's PostgreSQL base consistently. Rebuild both application images and run the local image tests and a protected preview pipeline. Keep a regular security-update workflow: refreshing a pin is an explicit, tested change, not something an immutable digest receives automatically. The external Debian package repositories still need a separately reviewed snapshot/pinning policy if exact rebuild equivalence is required.

## Ingress request-body limits

The public ingress is the request-body size enforcement point. Traefik rejects bodies larger than **1 MiB** with HTTP `413` before they reach Spring. The backend has no independently configured request-body limit. Keep the Spring Boot service private behind the ingress.

<a id="iam-jwt-signing-key-provisioning-and-distribution"></a>

## Credential PKI and JWT signing material

The application consumes ordinary PEM files: a Credential Signing CA trust anchor (`ca.pem`), a signing leaf (`leaf.pem`) and an unencrypted PKCS#8 private key (`active.pem`). Those paths are `/run/iam/public/ca.pem`, `/run/iam/private/leaf.pem` and `/run/iam/private/active.pem` (and the matching `/run/groups/...` mounts). IAM and Groups share one Credential Signing CA and use distinct purpose-specific leaves. Keys are **not** in the application image, repository, `.env`, or host fixtures.

**Local k3d** installs pinned cert-manager (`CERT_MANAGER_VERSION` in `deploy/k3d/versions.env`) and bootstraps two long-lived roots per namespace: the Credential Signing CA and the Transport CA. Ordinary `k3d.sh up` does not replace those roots. cert-manager `Certificate` objects issue seven-day IAM and Group signing leaves (`rotationPolicy: Always`, renew 48 hours before expiry) plus representative service and Transport leaves. The backend mounts the leaf Secrets and the public CA ConfigMap as directories; it does not mount CA private keys and does not call the Kubernetes API. Developer (`sharewise`) and disposable (`sharewise-smoke`) namespaces have independent CAs.

| Store | Contents | Access |
| --- | --- | --- |
| Credential Signing CA private | Kubernetes Secret used by the cert-manager CA Issuer | Ordinary workloads never mount it |
| Credential Signing CA public | `ca.pem` ConfigMap | Backend verifiers; IAM and Groups share this anchor |
| IAM / Group signing private | `active.pem`, `leaf.pem` from the leaf Secret | Authority signer only; backend UID/GID `10001` reads through a read-only mount |

**Cluster administrators who can read a private store can still extract the key**; a Secret is not an HSM. Back up and protect private material. A partial fixture, invalid key, symlink, or concurrent/interrupted initializer causes failure instead of an implicit rotation. JWTs do not use a `kid` header as a trust input. Externally provisioned private keys must contain exactly one unencrypted PKCS#8 PEM block with **LF line endings**.

The backend uses `sharewise.iam.auth.enabled=true` with `trust-anchor-file=/run/iam/public/ca.pem`, `signing-certificate-file=/run/iam/private/leaf.pem` and `signing-key-file=/run/iam/private/active.pem`. Groups uses the matching `sharewise.groups.attestation.*` files against the same CA.

The local overlay sets the IAM issuer to `https://localhost:28443`. When changing the public host or HTTPS port, set the issuer to that exact origin. Disposable k3d smoke uses `https://localhost:28445` so tests do not inherit the developer origin.

To export the **public Credential Signing CA** from the local cluster:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise deploy/backend -- cat /run/iam/public/ca.pem
```

The PEM may be distributed through configuration management to future extracted microservices; each verifier must bind that Credential Signing CA to the approved issuer, audience, algorithm, token profile and certified signer purpose/identity. There is no public JWKS endpoint or automated cross-host trust distribution yet. A future container can mount the public CA read-only, but must never mount a private store.

Kubernetes deployments follow the cert-manager Issuers and Certificates in the infrastructure checkout's `cluster/base/pki/`. Mount leaf material read-only into the signer and **only the public CA** into other services. cert-manager `Certificate` objects use `rotationPolicy: Always`. Native university bootstrap is a separate rollout task.

Leaf renewal under the same CA is the ordinary rotation. Verifiers trust the CA and signer purpose/identity, so a new leaf does not require distributing a replacement public key. `ReloadingJwtSigner` reloads mounted PEM on a bounded interval. Back up the CA private material, the public trust anchor and the signing leaves. Losing a signing private key stops new issuance with that key; losing the CA private key stops new certificate issuance under that CA. Compact JWTs already issued remain verifiable until their token and path expiry while consumers still trust the public CA. Withdrawing that public CA from verifiers invalidates those paths. Session rows remain; users can sign in again after replacement trust is in place.

## Group attestation signing keys

Group Management uses an independent purpose-specific signing leaf under the same Credential Signing CA as IAM. cert-manager issues that leaf. The backend mounts the Group private leaf and the shared public CA read-only. The configured Group issuer, audience and accepted primary IAM issuer must match the intended trust configuration. Local k3d uses issuer `https://localhost:28443/api/groups/v1/domain-principal` and trusted primary issuer `https://localhost:28443`. The default audience for both authorities is `sw-api-v1`; deployments using an older custom audience must coordinate issuer and verifier configuration rather than accepting both implicitly.

Independent signing leaves are a provisioning requirement for every credential authority. Never reuse an IAM leaf or private key for Group or another authority, even under a different issuer or profile: possession of the shared private key would permit signing credentials for every authority that trusts that certified identity. The default stack issues separate leaves; custom deployments must establish and audit that separation when provisioning trust material, including after service extraction. The application validates each profile's CA, purpose and identity, not a deployment-wide key list.

On k3d, cert-manager issues the Group leaf under the namespace Credential Signing CA. Missing or mismatched material fails admission rather than generating a replacement identity. Export only the public CA for independent consumers:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise deploy/backend -- cat /run/groups/public/ca.pem
```

The rotation constraints above apply separately to each authority. See [distributed authorization](../docs/architecture/distributed-authorization.md#authority-and-trust) for the trust and binding rules.

## Cluster configuration and secrets

Launch decisions for the local cluster live in [`deploy/k3d/launch.py`](k3d/launch.py). The profile fixes the cluster name, host ports, IAM issuer and kubeconfig path. Generated TLS material is `deploy/.k3d/assets/tls/`. Database passwords and application secrets are Kubernetes Secrets in the workload namespace. The Docker socket is mounted only on the local registry proxy so the node can pull images built on the host daemon; application workloads do not mount it.

The Docker socket confers extensive control of the host and is appropriate only for trusted local development and acceptance. A Dev Container and the Docker host share the daemon, **not** a network namespace: open the published HTTPS URL from the daemon-host browser.

## Upgrading existing account profiles

The required-display-name migration preserves valid existing names, replaces NULL names and creates missing profiles using `User ` followed by the last eight UUID hexadecimal characters. It does not derive names from email or require uniqueness. All accounts, including disabled accounts, receive profiles; credentials and sessions are unchanged.

Upgrade the database and application as a coordinated release. Stop application writers, back up persistent state, and deploy matching backend/frontend versions with the Flyway migration. The old registration path does not create profiles and the old Account form can clear names, so do not run the old application against the migrated schema or the new backend with the old registration form. Verify the migration on a copy of existing data and exercise registration, own-name update and profile lookup after deployment. Reverting only the image does not revert the schema; use the tested backup/recovery procedure if a rollback is required.

## Disposable end-to-end acceptance

Local smoke is `./deploy/scripts/test-k3d.sh`, described under [Local k3d cluster](#local-k3d-cluster). It exercises IAM, Groups and Finance through `https://localhost:28445`, then the private in-cluster authorization fixture. On success it removes the disposable namespaces and that run's unique image tags; on failure it keeps the namespaces. `--keep` retains them for inspection. `--browser` is not supported on k3d.

For independent production-image composition and static-route smoke checks, use `./scripts/test-images.sh`. Focused static/integration tests run with `python3 -m unittest discover -s tests -p 'test_*.py' -v` (Nginx is needed for the static Nginx tests; kubectl is needed for overlay renders). Overlay topology contracts live in infrastructure CI. Major implementation phases must satisfy the [local smoke gate](../docs/development/ai-development-workflow.md#6-perform-local-deployment-smoke-and-manual-acceptance) before merge.

## Modulith performance benchmark

`./deploy/scripts/bench-k3d.sh` measures public HTTPS Finance load on a fresh disposable namespace. It is outside CI. Reports stay in ignored `deploy/.local/bench/<scenario>.result.json`. See the [modulith performance benchmark](../docs/development/benchmark.md) for scenarios, report provenance and teardown. The client, manifests and application images all come from this checkout.

## Cleanup

Ordinary local shutdown is `./deploy/scripts/k3d.sh down`. A full local reset is `destroy --yes`.

If `k3d.sh up` fails, inspect `k3d.sh status` and `k3d.sh logs`. Database role initialization happens **only on an empty database volume**; do not destroy the cluster to retry a persistent installation unless you intend to lose data. A backend readiness failure may indicate unavailable PostgreSQL, migration failure or missing keys.
