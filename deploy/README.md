# Deployment

ShareWise has two supported deployments. Local development uses a k3d cluster with Traefik as the public ingress. The university course host still uses Compose, with Nginx in the frontend image terminating TLS and proxying `/api`. Neither has public DNS, a publicly trusted certificate or automatic rollout on every `main` push. Host operators follow the [university runbook](host/README.md). The [university Compose stack](../docs/development/production-compose.md) describes that topology.

## Local k3d cluster

You need Docker Desktop and this repository opened in the Dev Container, which already has pinned k3d and kubectl on `PATH`. The launcher talks to the host Docker daemon; it does not run a nested daemon.

From the repository root:

```sh
./deploy/scripts/k3d.sh up
./deploy/scripts/k3d.sh status
./deploy/scripts/k3d.sh logs
./deploy/scripts/k3d.sh down
./deploy/scripts/k3d.sh destroy --yes
```

`up` creates or starts `sharewise-local-k3d` and the loopback image registry, builds working-tree images, and waits until the probes and modulith are Ready. After a successful rollout it removes the previous unique image tags (not `:dev`). `down` stops the cluster and the registry and keeps their volumes. `destroy --yes` deletes the cluster, the registry, recorded unique developer and disposable tags, and local database credential files under `deploy/.k3d/assets/secrets`; it keeps ingress TLS. The dedicated kubeconfig is `deploy/.k3d/kubeconfig`; the launcher does not change `~/.kube/config`. `cleanup.sh local` does not delete `deploy/.k3d/`.

Open **https://localhost:28443/** in a browser on the **Docker daemon host**. HTTP on `127.0.0.1:18180` redirects to that origin. IAM cookies are hostname-scoped, not port-scoped: use a separate browser profile if a leftover Compose stack on `localhost:8443` is still running.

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

Smoke and benchmark share the same cluster as extra namespaces, not a second k3d cluster. Each run gets its own Postgres volume, secrets and keys, and the `18181`/`28445` host pair. Occupied namespaces are refused.

```sh
./deploy/scripts/test-k3d.sh
./deploy/scripts/bench-k3d.sh --scenario hot-spread
```

`--keep` retains the disposable namespaces for diagnosis. `test-compose.sh`, `bench-compose.sh` and `bootstrap.sh` exit non-zero and point here.

To reset developer data, `./deploy/scripts/k3d.sh destroy --yes` then `up`. That deletes cluster volumes. It does not delete leftover Compose named volumes; `./deploy/scripts/cleanup.sh local --yes` still removes those, and still leaves `deploy/.k3d/` alone.

The developer PostgreSQL instance is reachable only inside the cluster. From the Dev Container:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise deploy/postgres -- psql -U postgres -d sharewise
```

Prefer the `sharewise_app` role for inspection once you have its password from `secret/sharewise-db-backend`. Disposable smoke never publishes PostgreSQL on the host.

## Production image base updates

The backend image packages the executable modulith from the Maven reactor (`src/backend/sharewise/hosts/modulith/target/sharewise-0.0.1-SNAPSHOT.jar`); the authority and client libraries are dependencies of that host, not separately deployed images. The smoke-only fixture is packaged separately and the production image excludes test support. Standalone Dockerfiles also exist for `hosts/finance-routing-gateway` (ports `8080` public, `8443` internal, `8081` management) and `hosts/finance-messaging-gateway` (port `8081`); they are not yet part of the default k3d/Compose topology or the paired CI release descriptor. See [application composition](../docs/architecture.md#physical-artifacts-and-composition).

The current Dockerfiles use release-tagged (not digest-pinned) upstream images for Maven/Temurin, Debian, Node, Nginx and PostgreSQL. These tags are **mutable**: rebuilding the same commit later can resolve different base layers. Debian `apt-get` and npm dependency download behavior can also change over time. Kaniko's `--reproducible` flag removes build timestamps but does not freeze all build inputs. The validated output digests in the CI release descriptor are the references for deployment and rollback, not proof of bit-for-bit rebuild reproducibility.

For stronger reproducibility, a reviewed follow-up should resolve **current, verified multi-platform index digests** for each base (for example, using `docker buildx imagetools inspect <image:tag>` on a Docker-capable machine), replace the relevant `FROM` references with `image:tag@sha256:<verified-index-digest>`, and pin the deployment's PostgreSQL base consistently. Rebuild both application images and run the local image tests and a protected preview pipeline. Keep a regular security-update workflow: refreshing a pin is an explicit, tested change, not something an immutable digest receives automatically. The external Debian package repositories still need a separately reviewed snapshot/pinning policy if exact rebuild equivalence is required.

## Ingress request-body limits

The public ingress is the request-body size enforcement point. Local Traefik and university Nginx both reject bodies larger than **1 MiB** with HTTP `413` before they reach Spring. The backend has no independently configured request-body limit. Keep the Spring Boot service private behind the ingress.

## IAM JWT signing-key provisioning and distribution

Local k3d and the university Compose host both provision IAM with the reusable **`iam-key-init` one-shot image**. It creates an ES256/NIST P-256 pair using OpenSSL. The backend starts only after that job completes successfully. Keys are **not** in the application image, repository, `.env`, or host fixtures.

The signing identity has a stable `kid` (default `iam-local-1` on the local overlay, set by `SHAREWISE_IAM_ACTIVE_KEY_ID` on Compose). Two independent stores isolate private material from public verification material:

| Store | Contents | Access |
| --- | --- | --- |
| IAM signing private | `active.pem` (unencrypted PKCS#8 private key), `key-id` | Key-init writes; backend UID/GID `10001` reads through a read-only mount; no other service mounts it |
| IAM verification public | `active.pem` (SPKI PEM public key), `key-id` | Key-init writes; backend and public-key export read; future verifiers may mount read-only |

On k3d those stores are PersistentVolumeClaims in the workload namespace. On Compose they are named Docker volumes. The job runs with no network access, a read-only container filesystem, and temporary work within the private store. Its private key never passes through image layers, environment variables, logs, or host paths. **Cluster or Docker administrators who can read the private store can still extract the key**; a volume is not an HSM. Back up and protect the private store accordingly.

The initializer and Compose fallback default to `require-existing`. The local k3d overlay uses `generate-if-absent` for the first `up` of a namespace. Once the launcher has recorded `sharewise-ready`, later `up` runs switch the job to `require-existing` so a missing or incomplete pair fails instead of minting a replacement signer. Copying a local template into a durable installation also opts into implicit regeneration if both stores are lost; set `SHAREWISE_IAM_KEY_MODE=require-existing` after the single authorized provisioning run. The key-init container drops all Linux capabilities except `CHOWN` (needed to grant backend GID `10001` read access).

On subsequent runs, the job **verifies** the stored key ID, P-256 algorithm and public/private match without replacing the pair. A partial fixture, changed `kid`, invalid key, symlink, or concurrent/interrupted initializer causes failure instead of an implicit rotation. The store-local `.iam-lock` prevents two provisioning jobs from both creating a new identity; an orphaned lock or staging directory requires operator investigation before removal. The backend uses `sharewise.iam.auth.enabled=true` and key paths `/run/iam/{private,public}/active.pem`. Externally provisioned private keys must contain exactly one unencrypted PKCS#8 PEM block with **LF line endings**; this initializer rejects CRLF-formatted PEMs even though the Java key loader accepts them. Convert line endings before placing such keys in the store.

The local overlay sets the IAM issuer to `https://localhost:28443`. When changing the public host or HTTPS port, set the issuer to that exact origin. Disposable k3d smoke uses `https://localhost:28445` so tests do not inherit the developer origin.

To export a **public key only** from the local cluster:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise deploy/backend -- cat /run/iam/public/active.pem
```

On the university Compose host, `./scripts/iam-keys.sh export` mounts **only** the public volume. The PEM may be distributed through configuration management to future extracted microservices; each verifier must explicitly bind the trusted public key to the approved `kid`, issuer, audience, algorithm and token profile. There is no public JWKS endpoint or automated cross-host trust distribution yet. A future container can mount the public store read-only, but must never mount the private store.

**Production reuse.** Orchestrators can build/publish `deploy/iam-key-init/Dockerfile` and run its entrypoint as a one-shot job using persistent, independent private/public stores, supplying `IAM_KEY_ID`, `IAM_KEY_MODE`, and the two mount paths (`/keys/private` and `/keys/public`). Gate signer startup on successful job completion, mount both keys read-only into the IAM signer and **only the public key** into other services. The provisioning interface is the same as the local container, so no key-generation shell script needs to be copied into the Spring image.

For a Compose-shaped installation, the essential service wiring is:

```yaml
services:
  iam-key-init:
    image: registry.example.invalid/sharewise/iam-key-init:<approved-version>
    restart: "no"
    network_mode: none
    read_only: true
    environment:
      IAM_KEY_ID: ${SHAREWISE_IAM_ACTIVE_KEY_ID:?}
      IAM_KEY_MODE: ${SHAREWISE_IAM_KEY_MODE:?}
    volumes:
      - iam_signing_private:/keys/private
      - iam_verification_public:/keys/public
    tmpfs: [/tmp]
  backend:
    depends_on:
      iam-key-init:
        condition: service_completed_successfully
    volumes:
      - iam_signing_private:/run/iam/private:ro
      - iam_verification_public:/run/iam/public:ro
    # Configure IAM issuer, audience, active kid and trusted key paths explicitly.
  # A separate public-only export job or read-only verifier mount provides distribution.
volumes:
  iam_signing_private: {}
  iam_verification_public: {}
```

This is the **key-lifecycle portion**, not a standalone production stack: connect it to the existing backend, network, secrets and ingress definitions, pin a reviewed image digest, and supply real issuer/trust settings. The source image and entrypoint are reusable. Apart from the single-host tooling in [`host/`](host/README.md), which runs the shipped `compose.yaml` itself, the project ships no other orchestration and no automated signing-key rotation.

For a durable installation, keep **`SHAREWISE_IAM_KEY_MODE=require-existing`** after provisioning. This refuses startup if the signing stores disappear, rather than silently creating a different identity. On the *first* approved provisioning only, set `generate-if-absent` and run the key job. Then switch to `require-existing` and rerun the idempotent check. The [host bootstrap](host/README.md#the-bootstrap) applies this sequence to both signing authorities. Alternatively pre-provision the exact files and matching `key-id` metadata in the designated stores under an independently controlled secret-management procedure. Do not use the local sample issuer or `kid` for public deployments; configure a stable, explicit issuer and audience, and independently manage TLS, backups, access controls and service images.

Changing `SHAREWISE_IAM_ACTIVE_KEY_ID` is **not rotation**: the job rejects it against a populated store. Rotation requires provisioning a new identity separately, distributing its public key to all verifiers **before cutover**, retaining the old public key during token-lifetime overlap, and updating the active signer plus `sharewise.iam.auth.keys[]` trust entries together. Back up the original private store and its `kid` alongside recoverable authentication state. **Do not destroy the private-key store while PostgreSQL/session data survives**; losing the signer can invalidate outstanding access tokens. Emergency revocation and staged rotation are separate operational procedures, not implemented by this bootstrapper.

## Group attestation signing keys

Group Management uses an independent ES256 key pair, provisioned by the `groups-key-init` job using the same key-init image and mechanics as IAM. The backend mounts the Group private and public stores read-only. The configured Group issuer, audience and accepted primary IAM issuer must match the intended trust configuration. Local k3d uses issuer `https://localhost:28443/api/groups/v1/domain-principal` and trusted primary issuer `https://localhost:28443`. The default audience for both authorities is `sw-api-v1`; deployments using an older custom audience must coordinate issuer and verifier configuration rather than accepting both implicitly.

Independent signing material is a provisioning requirement for every credential authority, including verification-only keys retained during rotation. Never reuse an IAM key pair for Group or another authority, even under a different issuer, profile or `kid`: possession of the shared private key would permit signing credentials for every authority that trusts it. The default stack provisions separate key pairs; custom deployments must establish and audit that separation when provisioning trust material, including after service extraction. The application validates configured keys within their respective profiles, not deployment-wide key ownership.

On k3d, the first `up` of a namespace generates Group keys the same way as IAM, then later runs require the existing pair. On Compose, authorize initial provisioning explicitly, then switch to `require-existing`:

```dotenv
SHAREWISE_GROUPS_KEY_MODE=generate-if-absent
SHAREWISE_GROUPS_ACTIVE_KEY_ID=groups-local-1
```

Run `./scripts/jwt-keys.sh groups init` after building the key-init image, or follow the [host bootstrap](host/README.md#the-bootstrap). Missing or mismatched key material fails the provisioning job rather than generating a replacement identity. Export only the public key for independent consumers. On k3d:

```sh
export KUBECONFIG="$PWD/deploy/.k3d/kubeconfig"
kubectl exec -n sharewise deploy/backend -- cat /run/groups/public/active.pem
```

On Compose:

```bash
./scripts/jwt-keys.sh groups export > ../groups-local-1-public.pem
```

The rotation constraints above apply separately to each authority. A verifier may be configured with overlapping trusted public keys; changing a key ID against an existing store is not rotation. See [distributed authorization](../docs/architecture/distributed-authorization.md#authority-and-trust) for the trust and binding rules.

## Cluster configuration and secrets

Launch decisions for the local cluster live in [`deploy/k3d/launch.py`](k3d/launch.py). The profile fixes the cluster name, host ports, IAM issuer and kubeconfig path. Generated TLS material is `deploy/.k3d/assets/tls/`. Database passwords and application secrets are Kubernetes Secrets in the workload namespace. The Docker socket is mounted only on the local registry proxy so the node can pull images built on the host daemon; application workloads do not mount it.

The university Compose host loads `deploy/.env` from the host bootstrap. That file contains public hostname, bind addresses, host ports, project name, IAM and Group issuer/audience/key-ID/mode and image digests; **no passwords or signing-key bytes**. See the [university Compose stack](../docs/development/production-compose.md) and [host runbook](host/README.md).

The Docker socket confers extensive control of the host and is appropriate only for trusted local development and acceptance. A Dev Container and the Docker host share the daemon, **not** a network namespace: open the published HTTPS URL from the daemon-host browser.

## Upgrading existing account profiles

The required-display-name migration preserves valid existing names, replaces NULL names and creates missing profiles using `User ` followed by the last eight UUID hexadecimal characters. It does not derive names from email or require uniqueness. All accounts, including disabled accounts, receive profiles; credentials and sessions are unchanged.

Upgrade the database and application as a coordinated release. Stop application writers, back up persistent state, and deploy matching backend/frontend versions with the Flyway migration. The old registration path does not create profiles and the old Account form can clear names, so do not run the old application against the migrated schema or the new backend with the old registration form. Verify the migration on a copy of existing data and exercise registration, own-name update and profile lookup after deployment. Reverting only the image does not revert the schema; use the tested backup/recovery procedure if a rollback is required.

## Disposable end-to-end acceptance

Local smoke is `./deploy/scripts/test-k3d.sh`, described under [Local k3d cluster](#local-k3d-cluster). It exercises IAM, Groups and Finance through `https://localhost:28445`, then the private in-cluster authorization fixture. On success it removes the disposable namespaces and that run's unique image tags; on failure it keeps the namespaces. `--keep` retains them for inspection. `--browser` is not supported on k3d.

University-host smoke stays with the host deploy script; see the [host runbook](host/README.md).

For independent production-image smoke checks, use `./scripts/test-images.sh`. Focused static/integration tests run with `python3 -m unittest discover -s tests -p 'test_*.py' -v` (Nginx, OpenSSL and `envsubst` are needed for the Nginx tests; kubectl is needed for overlay renders). Major implementation phases must satisfy the [local smoke gate](../docs/development/ai-development-workflow.md#6-perform-local-deployment-smoke-and-manual-acceptance) before merge.

## Modulith performance benchmark

`./deploy/scripts/bench-k3d.sh` measures public HTTPS Finance load on a fresh disposable namespace. It is outside CI. Reports stay in ignored `deploy/.local/bench/<scenario>.result.json`. See the [modulith performance benchmark](../docs/development/benchmark.md) for scenarios, `--sut` and teardown.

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
