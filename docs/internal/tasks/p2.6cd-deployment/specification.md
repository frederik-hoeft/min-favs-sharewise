# P2.6c/d: Deployment host and scripted deployment specification

**Status:** Draft for review; not yet approved. Revised on December 6, 2026 against `main` at `27aa1a38`. Host facts marked *to verify* are collected by the maintainer actions in [plan Phase A](plan.md#phase-a---host-discovery-and-gitlab-prerequisites-maintainer); a fact that contradicts a decision returns to this specification before dependent work continues. **Scope:** [P2.6c and P2.6d](../backlog.md#p26---production-packaging-deployment-and-cicd). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md). **Plan:** [draft implementation plan](plan.md), completed after this specification is approved.

## Starting point and objective

P2.6a/b deliver two published application images (`backend`, `frontend`) and a production-style Compose stack in [`deploy/`](../../../../deploy/README.md). The stack consists of Nginx TLS ingress serving the static frontend, the Spring backend and PostgreSQL 18 with secret-based role bootstrap. Two independent ES256 signing authorities, **IAM** and **Group attestation**, are provisioned by one-shot key-init services into separate private and public Docker volumes. Idempotent local bootstrap and cleanup scripts complete the local workflow. Secrets and TLS material are streamed into Docker volumes by `import-assets.sh` rather than bind-mounted. For every protected `main` pipeline and every protected `dev-<slug>` preview tag, CI writes a release descriptor (`image-release/release.json`, a job artifact kept for one year). The descriptor records the version, commit, pipeline identity and validated digest-qualified references for the image pair. CI publishes only backend and frontend; the PostgreSQL image and the JWT key-init image are **built locally** from the repository. The key-init image serves both the `iam-key-init` and `groups-key-init` services. These local builds pull `postgres:18-trixie` and `alpine:3.24` from Docker Hub and Alpine packages during the build.

The checked-in Compose defaults describe the local acceptance stack: loopback port bindings on `18080`/`8443`, the project name `sharewise-p26ab-local`, a `localhost` public host and issuer, and sample key IDs. A production host supplies its own values through `deploy/.env` and exported image references, without changing these defaults.

P2.6b left part of its release acceptance open: downloading a real release descriptor, pulling and starting the recorded digests from a separate host, and retaining an older digest after a later release. The rehearsal and host deployment specified here produce that evidence as a by-product.

The course provides each group with an **eduDScloud** network on Proxmox, described in the course material (Exercise 6). The network contains a pfSense gateway VM and a Debian `docker-host` VM with Docker preinstalled. It is private: SSH reaches it only through the HsH Informatik SSH server (`ssh.inform.hs-hannover.de`, key-based), and browsers reach it only through an SSH SOCKS proxy.

**Objective:** The group's `docker-host` VM runs the ShareWise stack as the **production host**. A new release can be deployed with **one documented command**, verified by a health/smoke check, and rolled back to the previous release. Secrets stay out of the repository, and host setup is reproducible and does not depend on one team member's workstation. The same host workflow can be **rehearsed on a maintainer's machine** against the real GitLab project. A failure that appears only on the VM can then be attributed to VM-specific state rather than to repository files or GitLab configuration.

## Out of scope

- A staging VM (optional per backlog; proposed to skip, Q1). The local rehearsal (D12) is a disposable verification aid, not a staging environment.
- Public DNS, publicly trusted certificates and Internet exposure: the eduDScloud network is private.
- Automatic deployment on every `main` push, because CI runners cannot reach the private network (Q4). Doco-CD is also out of scope unless the evaluation in plan Phase A shows that it works without extra infrastructure.
- Full backup/restore strategy (including signing-key volume backup), monitoring and alerting, signing-key rotation and multi-instance operation: P8.

## Architecture

The deployment tooling runs on the VM itself. It fetches the release descriptor and the release commit from GitLab, pulls the image pair by digest from the registry and drives Docker Compose. Operators reach the VM only through the HsH jump host; browsers reach Nginx through the SOCKS proxy.

```mermaid
flowchart LR
    dev[Team member: laptop or devcontainer] -->|SSH| jump[ssh.inform.hs-hannover.de]
    jump -->|SSH ProxyJump| gw[pfSense gateway]
    gw --> tooling
    browser[Browser via SOCKS proxy] -->|HTTPS 443, SNI = public host| nginx
    subgraph vm [docker-host VM]
        tooling[Deployment tooling checkout] -->|docker compose| nginx[Nginx + static frontend]
        nginx --> backend[Spring backend] --> pg[(PostgreSQL 18)]
    end
    tooling -->|release descriptor, release commit| gitlab[(GitLab repository and CI artifacts)]
    tooling -->|pull by digest| registry[(GitLab Container Registry)]
    tooling -->|auxiliary base images| hub[(Docker Hub, Alpine packages)]
```

### Decisions

| ID | Decision | Rationale and consequences |
| --- | --- | --- |
| **D1** | **One production host:** the group's eduDScloud `docker-host` VM. No staging VM (Q1). | The backlog makes staging optional. Pre-deployment verification is covered by the disposable local acceptance (`test-compose.sh`) for source changes and by the local rehearsal (D12) for the host workflow. |
| **D2** | **Administrative access:** every team member logs in through `ssh.inform.hs-hannover.de` as `ProxyJump`, with their own HsH account and their own SSH key on the VM. The proposal is a personal VM account per member with `sudo` (Q7). The default `student` password is replaced, and SSH password authentication is disabled once at least two members' keys work. A documented `~/.ssh/config` template ships in the repo. | Satisfies "no individual's VPN or workstation as a mandatory dependency": any member with an HsH account and an authorized key can operate the host. Personal accounts let the deployment log name the operator (D11). `sudo` and Docker access are root-equivalent; this is the accepted administrator model for a single course host. |
| **D3** | **Release input:** a deployment names one **release descriptor** by version. Protected `main` releases are the default. A preview release from a protected `dev-<slug>` tag requires an explicit opt-in flag. The host pulls `backend` and `frontend` **by digest** from the descriptor. It exports the release commit's `deploy/` tree (for example with `git archive`) into a per-release directory, which supplies that release's Compose definition and the build contexts of the two auxiliary images (PostgreSQL, JWT key-init). The deployment tooling runs from a separate tooling checkout and never rewrites itself during a deployment. | Digest references are the authoritative, rollback-safe identity (P2.6b D11). Per-release exports keep a rollback on the previous release's own definitions. Building the auxiliary images on the host avoids changing the accepted CI publishing scope (Q5). A release is deployable only if its commit contains production-capable Compose support. Before P2.6c/d merges, rehearsal and VM trials therefore use **preview releases from the task branch**. |
| **D4** | **Registry, repository and artifact credentials:** one read-only GitLab credential per installation. The VM and each rehearsal use separate credentials, so each can be revoked independently. The credential is stored only in a root-owned file under a dedicated `sharewise` service account, never in the repository, `.env` or command history. A GitLab **deploy token cannot use the REST API**, so it cannot download the release descriptor job artifact. The proposal is therefore a **project access token** with the Reporter role and the scopes `read_api`, `read_registry` and `read_repository`, with a documented expiry and renewal (Q8). | Least privilege, revocable independently of personal tokens. The token must be renewed before its GitLab-enforced expiry. The VM needs outbound HTTPS to `gitlab.gwdg.de` and to the registry host (*to verify*, Q3). |
| **D5** | **Host bootstrap script** (`deploy/host/bootstrap-host.sh`), idempotent and run over SSH, in two separately selectable stages. The **OS stage** covers OS security updates and unattended upgrades, the `sharewise` service account and deployment directory, a host firewall allowing only SSH and HTTP/HTTPS, and SSH hardening. The **application stage** covers a Docker/Compose capability check (`docker compose config` with the production configuration), credential installation (interactive, not logged), production `.env` from a reviewed template, TLS certificate generation, the existing secret/TLS volume import, and one-time key provisioning for both signing authorities (D9). | Reproducible host setup documented as code. It reuses the P2.6a secret and volume model instead of a second mechanism. Separating the stages lets the rehearsal (D12) run the application stage unchanged while the OS stage stays specific to the VM. |
| **D6** | **Exposure and TLS:** Nginx publishes 80 (redirect) and 443 on the VM's private address; backend and PostgreSQL stay unpublished. `.env` sets the bind addresses, ports `80`/`443`, a production `COMPOSE_PROJECT_NAME` and `SHAREWISE_PUBLIC_HOST`. `SHAREWISE_PUBLIC_HOST` must be a **hostname**, because Nginx rejects TLS handshakes whose SNI does not match it. Browsers send no SNI for IP addresses, so access by IP is refused. Browser access must map the chosen name to the VM's private address. One way is remote DNS through the SOCKS proxy, if the name resolves there. Otherwise a browser host-resolver rule or a local hosts entry with local proxy DNS resolution works (*to verify*, Q2). TLS uses a **self-signed certificate** for that name, generated by the bootstrap, whose fingerprint is documented for browser trust. The IAM issuer is the same HTTPS origin; the Group issuer and trusted primary issuer derive from it. | No public DNS exists, so a publicly trusted certificate is impossible. HTTPS still protects cookies and tokens and keeps the P2.6a same-origin model. Cookies, CSRF and issuers all assume the browser uses exactly the configured origin. |
| **D7** | **Deployment script** (`deploy/scripts/deploy.sh`, run on the host): `deploy <version>` downloads and validates the release descriptor, records the currently running release, takes a `pg_dump` backup and pulls both images by digest. It then exports the release commit, rebuilds the auxiliary images and runs `docker compose up -d` with the digest references exported over `.env`. Finally it waits for the **smoke check**: Nginx HTTPS → `/api/system/v1/health` returning `UP` with database readiness. Success records the new release as current; failure triggers automatic rollback (D8). Deploying the current release again is a no-op apart from the check. | One low-friction command with guarantees equivalent to GitOps for this course setting. Exported image variables take precedence over `.env`, so the descriptor, not a hand-edited file, determines the running images. |
| **D8** | **Rollback:** `rollback`, and automatic rollback on a failed smoke check, redeploys the previously recorded release by digest from its own release export. Flyway migrations are **forward-only**. A rollback across a migration is safe only if the previous release tolerates the newer schema. Otherwise the documented procedure is to restore the pre-deploy `pg_dump` backup. Only the last N backups are kept (initial proposal: 5). | Images can roll back instantly. Data cannot be silently rolled back, so the script makes the backup explicit instead of pretending otherwise. |
| **D9** | **Signing keys:** the first host bootstrap provisions independent key pairs for **both** authorities once, with `SHAREWISE_IAM_KEY_MODE` and `SHAREWISE_GROUPS_KEY_MODE` set to `generate-if-absent`. It then switches both to `require-existing` and reruns the idempotent check. Issuers, audience and key IDs (`SHAREWISE_IAM_ACTIVE_KEY_ID`, `SHAREWISE_GROUPS_ACTIVE_KEY_ID`) are production values, not the local samples. Bootstrap and deployment never recreate the key volumes. | Follows the [P2.6a key-lifecycle guidance](../../../../deploy/README.md#iam-jwt-signing-key-provisioning-and-distribution) for each authority. Losing a key volume fails closed instead of silently rotating identities. Key-volume backup is a P8 concern. |
| **D10** | **Doco-CD evaluation (P2.6d):** evaluated in plan Phase A against the actual network. Doco-CD needs the Docker socket on the host, polling of a Git repository from the VM, and a separate desired-state commit after each image publication. Adopt it only if VM egress to GitLab works and it adds no further infrastructure; otherwise the script (D7) is the accepted delivery. The evaluation result is recorded either way. | The backlog allows the script alternative. A GitOps controller that needs extra commits or tunnels would add friction without benefit for a single private host. |
| **D11** | **Failure visibility:** the script exits non-zero with a clear message on every failed step and prints the last service logs on a failed smoke check. It keeps a deployment log on the host with time, operator (`SUDO_USER`), version, digests and result. | "Failure visibility" without introducing monitoring infrastructure before P8. |
| **D12** | **Local rehearsal host:** a launcher script starts a disposable *simulated docker-host* on a maintainer's machine. It is a privileged container on the same Debian release as the VM, running its **own Docker Engine**. It starts with an empty image cache, no registry credentials, no volumes and no access to the workspace. Inside it, the operator follows the VM procedure: clone the repository with a rehearsal credential (D4), run the bootstrap **application stage**, then `deploy`, `rollback` and the restore rehearsal. These steps run against the real GitLab repository, registry and release descriptors. The rehearsal publishes HTTPS on the maintainer's loopback interface under a rehearsal hostname for browser checks, and it can run the automated `api-http-smoke.py` probe. | Proves credential scopes, descriptor download, digest pulls, release-commit export, auxiliary builds, configuration templates, key provisioning, start, smoke, upgrade, rollback and backup/restore before the VM is touched. It cannot cover the VM's egress or proxy, firewall, SSH hardening, resources, hostname resolution or multi-user access. When the same release and tooling revision pass the rehearsal but fail on the VM, the cause is therefore VM-specific state. The privileged container is acceptable only on a maintainer's own machine, never on university runners or the production host. A full local Debian VM that also runs the OS stage is an optional, heavier alternative (Q9). |

### Rejected alternatives

- **CI-triggered deployment job:** the university runners cannot reach the private eduDScloud network without exposing SSH credentials and a tunnel in CI.
- **Deploying by mutable tag (`latest`):** not reproducible and not safely rollbackable.
- **Copying images from a laptop (`docker save`/`load`):** makes one workstation a production dependency.
- **Rehearsing against the maintainer's ordinary Docker daemon:** its cached images and existing `docker login` credentials can mask a missing image or an insufficient token scope, which is exactly what the rehearsal must expose.

## Requirements and acceptance cases

The **R** cases run on the local rehearsal host before the VM is touched. The **C** and **D** cases run on the VM. Before merge, D-01 to D-03 use two preview releases from the task branch; after merge, deploying the first stable `main` release confirms the production path.

| ID | Requirement / scenario | Verification |
| --- | --- | --- |
| R-01 | On a fresh rehearsal host, the bootstrap application stage completes; rerunning it changes nothing and preserves secrets, keys and data. | Run twice, compare state |
| R-02 | `deploy <preview version>` downloads the descriptor and pulls both images by digest using only the rehearsal credential; with a revoked or insufficiently scoped credential, the step fails with a clear message. | Script output, token revocation |
| R-03 | The deployed stack passes the smoke check and the automated `api-http-smoke.py` probe; the front page loads in a browser through the rehearsal hostname. | Probe, browser |
| R-04 | Upgrade, automatic rollback of a broken release, manual rollback and backup restore behave as in D-01 to D-04. | Same procedure as D-01 to D-04 |
| C-01 | Clean host: `bootstrap-host.sh` (both stages) completes; rerunning it changes nothing and preserves secrets, keys and data. | Run twice on the VM, compare state |
| C-02 | The host pulls both application images by digest with its credential; pulling without the credential fails. | Manual + script output |
| C-03 | Stack starts; the HTTPS front page and `/api/system/v1/health` (`UP`, database ready) work through the SOCKS proxy from a team member's browser using the configured hostname. | Browser + `curl` on the host |
| C-04 | Only SSH, 80 and 443 are reachable on the VM; backend 8080 and PostgreSQL 5432 are not. Password SSH login is rejected. | Port scan from the gateway network, SSH attempt |
| C-05 | No secret, token or private key in the repository, image layers, `.env`, script output or deployment log. | Inspection, `git grep`, log review |
| C-06 | At least two team members can administer the host with their own accounts and keys. | Two independent logins |
| D-01 | `deploy <new version>` upgrades a running release; smoke check passes; deployment log records both digests. | Two consecutive releases |
| D-02 | A deliberately broken release (failing health check) is rolled back automatically to the previous release; the script exits non-zero and shows logs. | Injected failure (e.g. invalid backend configuration) |
| D-03 | `rollback` restores the previous release; data written before the deploy is still present. | Manual rollback after D-01 |
| D-04 | A pre-deploy `pg_dump` backup exists and can be restored into a disposable PostgreSQL container. | Restore rehearsal |
| D-05 | Registration and login work end to end on the deployed host. | Browser with a team acceptance account |

The automated `api-http-smoke.py` probe belongs to the rehearsal (R-03) rather than to the production host. It creates permanent accounts and groups and writes `groups.users` rows directly, which is acceptable only on a disposable database.

## Open questions

| ID | Question | Proposal |
| --- | --- | --- |
| **Q1** | Staging VM? | Skip for the MVP (backlog: optional); the local rehearsal covers the host workflow. |
| **Q2** | TLS without public DNS: is a self-signed certificate plus SOCKS access acceptable for the course demonstration? Which hostname does the browser use, and how does it resolve to the VM's private address? | Self-signed certificate with documented fingerprint and trust steps. Choose the hostname after the Phase A resolution test (D6). |
| **Q3** | Can the VM reach `gitlab.gwdg.de`, the registry host, Docker Hub and the Alpine package mirror directly, or only through an HTTP proxy? | Verify in plan Phase A; configure Docker daemon, Docker build and Git proxy settings if required. |
| **Q4** | Deployment trigger: manual `deploy.sh` after a green `main` pipeline, or Doco-CD? | Script first (D7); Doco-CD only if D10's evaluation is positive. |
| **Q5** | Should CI also publish the PostgreSQL and key-init images, so the host needs no source export or Docker Hub access? | Not for the MVP (D3). Revisit if host builds prove fragile, Docker Hub is unreachable, or anonymous pull limits on the shared university address interfere. |
| **Q6** | VM resources (CPU, RAM, disk) sufficient for backend, Nginx, PostgreSQL, auxiliary builds and backups? | Verify in plan Phase A; document minimums. |
| **Q7** | Who receives administrative access, and with personal VM accounts or one shared account with several keys (D2)? | All four team members, each with a personal VM account. |
| **Q8** | Is a project access token available on `gitlab.gwdg.de`, and is its `read_api` scope acceptable on the host? Alternatives are copying `release.json` to the host by hand (deploy token for registry and repository only) or publishing the descriptor to the generic package registry (readable by a deploy token, but a CI change). | Project access token (D4); fall back to manual descriptor transfer if unavailable. |
| **Q9** | Rehearsal vehicle: privileged Debian container with its own Docker Engine, or a full local Debian VM? | Container (D12): fast, scriptable and sufficient for repository and GitLab failures. A VM only if the OS stage itself needs rehearsal. |

## References

- [P2.6a/b specification](../p2.6-production-packaging/specification.md), [P2.6a/b plan and outstanding acceptance](../p2.6-production-packaging/plan.md#final-evidence-and-outstanding-acceptance), [deployment README](../../../../deploy/README.md) and [CI diagnostics](../../../development/tests.md#ci-and-diagnostics).
- eduDScloud user guide (course material, Exercise 6) and the Chrome SOCKS guide for browser access.
- [Doco-CD documentation](https://doco.cd/latest/).
