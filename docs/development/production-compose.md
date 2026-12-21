# University Compose stack

The university course host deploys the current modulith with Docker Compose. Nginx in the frontend image is the public ingress: it terminates TLS, serves the static export and proxies `/api` to Spring Boot. PostgreSQL stays on a private network. This is the course-VM topology; it is not the supported local developer environment.

Operator bootstrap, digest-pinned releases, rollback and backups are in the [host runbook](../../deploy/host/README.md). Persistence and role privileges are in the [persistence architecture](../architecture/persistence.md). The shared signing-key contract is in the [deployment guide](../../deploy/README.md#iam-jwt-signing-key-provisioning-and-distribution).

Local development, smoke and benchmark use k3d. See the [deployment guide](../../deploy/README.md). `test-compose.sh`, `bench-compose.sh` and `bootstrap.sh` refuse to start Compose and point at the k3d replacements.

## Why the Compose files remain

`deploy/compose.yaml`, host overrides, rehearsal and `deploy.sh` still consume Compose. The host runbook is the operator procedure. Do not start those files from the Dev Container as a substitute for `k3d.sh`.

Nginx is the only host-published application service. It rejects unknown hostnames, enforces the 1 MiB request-body limit and forwards `/api/*` to `backend:8080` with trusted origin headers. The backend reaches PostgreSQL on the internal `data` network. Signing keys are provisioned by the same `iam-key-init` image as local k3d, using named Docker volumes instead of PersistentVolumeClaims.

## Optional PostgreSQL host publish

The default Compose definition keeps PostgreSQL private. A rehearsal or leftover inspection environment can publish it on host loopback by setting `COMPOSE_FILE=compose.yaml:compose.postgres-host.yaml` in that installation's `.env`. The [host-access Compose override](../../deploy/compose.postgres-host.yaml) defaults to `127.0.0.1:15432`. Enabling it reduces network isolation; never enable it on the public-facing university host. Disposable k3d smoke never publishes PostgreSQL.

## Leftover local Compose volumes

Retired local Compose named volumes are not deleted by `k3d.sh destroy`. From `deploy/`, `./scripts/cleanup.sh local --yes` removes those volumes and ignored Compose `.env`/`.local` state, and leaves `deploy/.k3d/` alone.
