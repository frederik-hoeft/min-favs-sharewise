# P2.6c/d: Deployment host and scripted deployment implementation plan

**Status:** Draft, not approved. The maintainer actions are recorded in detail, starting with Phase A, which precedes specification approval. Agent implementation phases are outlined only; they are detailed and approved after the [specification](specification.md) is approved. **Scope:** [P2.6c and P2.6d](../backlog.md#p26---production-packaging-deployment-and-cicd). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Working conventions

Items marked **Maintainer** are manual actions by the human on GitLab, the eduDScloud VM or their own machine. Items marked **Agent** are repository changes delivered as reviewable patches. A checked box means verified and human-approved, as elsewhere in the workflow.

Record the evidence of each maintainer action below its phase: the date, what was run and the observed result. Command output may be summarized, and host facts such as addresses, versions and sizes are not secret. **Never record or paste** tokens, passwords, private keys, certificate private material or a complete `.env` into this plan, a commit, an issue or a chat.

Some results contradict a specification decision, for example no egress to GitLab, no usable hostname or no project access tokens. Record such a result here, and revise the specification before continuing with dependent phases. Facts that only fill in a *to verify* value are entered into the specification directly.

## Baseline and sequencing

- [x] **Agent:** merge `main` (`27aa1a38`) into `task/p2.6cd-deployment` and push (December 6, 2026). Revise the draft specification against current `main` and add the local rehearsal (D12).
- [ ] **Maintainer:** complete Phase A, then review and approve the specification. Commit and push the approved specification.
- [ ] **Agent:** detail Phases B–D after specification approval; **Maintainer:** approve this plan, then commit and push it before dependent implementation.

Phases B and C build the tooling, and Phase D rehearses it locally. Only then does Phase E touch the VM. Each phase ends with a human-reviewed gate. The VM phases deliberately follow a successful rehearsal of the same tooling revision, so that a VM failure can be localized (see [localizing VM failures](#localizing-vm-failures-with-the-rehearsal)).

## Phase A - Host discovery and GitLab prerequisites (maintainer)

**Purpose:** settle the facts marked *to verify* in the specification before host-specific tooling is written. Nothing in this phase depends on new repository code. Collect the outputs and send them for review; the agent folds them into the specification.

### A.1 Access to the VM

- [ ] Find your group's eduDScloud network details in the course material (Exercise 6): the VM's private address, how SSH reaches it through `ssh.inform.hs-hannover.de` and the pfSense gateway, and the initial `student` credentials.
- [ ] Log in from your machine, typically with `ssh -J <hsh-user>@ssh.inform.hs-hannover.de student@<vm-address>`, adjusted to what the guide prescribes. Record the working command without credentials.
- [ ] Immediately replace the default `student` password with `passwd`. Keep password authentication enabled for now: it is disabled by the bootstrap only after at least two members' keys work (C-06).
- [ ] Ask every team member whether their HsH account can log in to `ssh.inform.hs-hannover.de` with a key (Q7).

### A.2 Host facts

- [ ] Run the following on the VM and record the output:

    ```bash
    cat /etc/os-release; uname -m
    nproc; free -h; df -h / /var/lib/docker
    docker version; docker compose version
    id; getent group docker sudo
    systemctl is-active docker ssh
    sudo ss -tlnp
    hostname; hostname -f; ip -4 addr; ip route; cat /etc/resolv.conf
    command -v ufw nft iptables; sudo nft list ruleset | head -40
    env | grep -i proxy; systemctl show docker --property=Environment
    ls /etc/apt/apt.conf.d/ | grep -i proxy
    ```

These outputs establish the Debian release that the rehearsal container must match (D12) and the resources (Q6). They also show the Compose version, the existing firewall tooling and any preconfigured proxy (Q3).

### A.3 Network egress (Q3)

- [ ] Find the registry hostname: in GitLab, open **Deploy → Container Registry**. The `docker login <host>` command shown there names it.
- [ ] Run these checks on the VM. An HTTP `401` from a `/v2/` endpoint means the registry is reachable and only asks for authentication:

    ```bash
    curl -sSI https://gitlab.gwdg.de/ | head -1
    curl -sS -o /dev/null -w '%{http_code}\n' https://<registry-host>/v2/
    curl -sS -o /dev/null -w '%{http_code}\n' https://registry-1.docker.io/v2/
    curl -sSI https://dl-cdn.alpinelinux.org/alpine/ | head -1
    git ls-remote https://gitlab.gwdg.de/min-favs/sharewise.git 2>&1 | head -3
    sudo docker pull alpine:3.24 && sudo docker image rm alpine:3.24
    ```

The last line checks that the Docker daemon itself has egress to Docker Hub. The `curl` lines only test the shell's network path. If anything works only through an HTTP proxy, record the proxy host and port. The host's Git client, Docker daemon and Docker builds each need it configured.

### A.4 Hostname and browser access (D6, Q2)

- [ ] Open the SOCKS proxy as described in the course's Chrome SOCKS guide, and record the command. A SOCKS proxy opened with `ssh -D` normally resolves hostnames on the jump host, so check what the jump host can resolve: on `ssh.inform.hs-hannover.de`, run `getent hosts <vm-hostname>` with the name from A.2.
- [ ] Serve a temporary page on the VM, for example `sudo python3 -m http.server 80`, and stop it afterwards. In the proxied browser, try `http://<vm-address>/` and `http://<vm-hostname>/`. Record which works. If only the address works, record which browser you use; the hostname mapping then comes from a browser host-resolver rule or a local hosts entry (D6).

### A.5 GitLab prerequisites

- [ ] Confirm that you hold the **Maintainer** role in `min-favs/sharewise`; project access tokens and protected tags require it.
- [ ] Open **Settings → Access tokens** and check that project access tokens can be created (Q8). Do not create one yet: Phases D and E each create their own.
- [ ] Check under **Settings → Repository → Protected tags** that the `dev-*` rule still exists and that you may create such tags. Preview releases for the rehearsal depend on it.
- [ ] Check the container registry cleanup policy under **Settings → Packages and registries**. Record whether it is enabled and which tags it keeps. Rollback pulls older releases by digest, so the policy must not delete the version tags of recent releases.
- [ ] Open the latest successful `main` pipeline and download the `image-release/release.json` artifact from its `release-images` job. Record the version and both image references; they are not secret. This also contributes to the open P2.6b evidence (B-04).

### A.6 Decisions and approval

- [ ] Discuss Q1–Q9 of the specification with the team and record the answers. Decide whether Doco-CD gets a closer look (D10, Q4) given the A.3 egress results.
- [ ] Review the revised specification; once its decisions reflect the recorded facts, approve it.

**Gate A:** Facts recorded, contradictions resolved in the specification, specification approved and pushed.

## Phase B - Host bootstrap and production configuration (agent, outline)

**Agent:** `deploy/host/bootstrap-host.sh` with separately selectable OS and application stages (D5). It also needs a reviewed production `.env` template, TLS certificate generation for the chosen hostname (D6) and one-time provisioning of both signing authorities (D9). A `~/.ssh/config` template completes the phase (D2). Offline contract tests follow the existing `deploy/tests/` style. Details and the gate are added after specification approval.

## Phase C - Deployment, rollback and backup (agent, outline)

**Agent:** `deploy/scripts/deploy.sh` with `deploy`, `rollback` and backup/restore support (D7, D8), the deployment log (D11) and the failure-injection method for D-02. Offline contract tests cover descriptor validation, digest handling, rollback selection and failure paths. Details and the gate are added after specification approval.

## Phase D - Local rehearsal (agent tooling, maintainer run)

**Agent:** the rehearsal launcher and its documentation (D12), outlined here and detailed after specification approval.

**Maintainer:**

- [ ] Create a **rehearsal** project access token: Reporter role, scopes `read_api`, `read_registry`, `read_repository`, a short expiry. Keep it in your password manager. It is never used on the VM.
- [ ] Create a preview release from the task branch. Push the reviewed tooling commit, then run `git tag dev-p26cd-1 <commit>` and `git push origin dev-p26cd-1`. Wait until the tag pipeline passes, including `release-images`, and record the version (`0.1.<IID>-p26cd-1`).
- [ ] Start the rehearsal host, clone the repository inside it with the rehearsal token, and run the bootstrap application stage twice (R-01).
- [ ] Deploy the preview release (R-02), then repeat the pull step with the token revoked or without it and confirm that it fails clearly. Run the smoke probe and open the front page in a browser (R-03).
- [ ] Create a second preview release, then run the upgrade, broken-release, manual-rollback and restore scenarios (R-04).
- [ ] Record each result. A rehearsal failure points to the repository tooling, the release or GitLab settings; report it with the script output, and do not change anything by hand inside the rehearsal host to work around it.

**Gate D:** R-01 to R-04 pass for one tooling revision, which then becomes the revision used on the VM.

## Phase E - Production host provisioning (maintainer, with agent support)

**Maintainer:**

- [ ] Create the **production** project access token, with the same scopes and an expiry covering the course. Enter it only at the bootstrap's interactive prompt on the VM.
- [ ] Create personal VM accounts for the team members and install their public SSH keys (D2). Confirm that two members can log in independently before password authentication is disabled (C-06).
- [ ] Clone the repository at the rehearsed tooling revision and run `bootstrap-host.sh` with both stages, twice (C-01).
- [ ] From another machine in the eduDScloud network, for example the gateway, check that only ports 22, 80 and 443 answer (`nc -zv <vm-address> 22 80 443 8080 5432`). Confirm that a password SSH login is rejected (C-04).
- [ ] Record the certificate fingerprint printed by the bootstrap, and trust the certificate in the proxied browser (D6).

**Gate E:** C-01, C-04 and C-06 pass; the host configuration matches the rehearsed revision.

## Phase F - Production deployment acceptance (maintainer)

- [ ] Deploy the rehearsed preview release and open the front page and health endpoint through the SOCKS proxy (C-02, C-03).
- [ ] Run the upgrade, automatic rollback, manual rollback and restore scenarios with the same releases as in Phase D (D-01 to D-04).
- [ ] Register and log in with a team acceptance account in the browser (D-05).
- [ ] Inspect the repository, `.env`, script output and deployment log for secrets (C-05).
- [ ] Record the Doco-CD evaluation result (D10).
- [ ] After merge, deploy the first stable `main` release to confirm the production path.

**Gate F:** All C and D cases pass on the VM, or a deviation is recorded and accepted.

## Phase G - Documentation, review and merge

- [ ] **Agent:** reconcile the [deployment README](../../../../deploy/README.md), [production Compose guide](../../../development/production-compose.md) and affected architecture and stack documents. The README currently describes the stack as local-only and defers host provisioning and rollout to P2.6c/d.
- [ ] **Maintainer:** obtain the independent review, authorize the merge, and mark P2.6c/P2.6d complete in the backlog.

## Localizing VM failures with the rehearsal

The rehearsal and the VM run the same tooling revision against the same releases and GitLab project. A failure on the VM is therefore attributed by asking whether the same step passed in the rehearsal:

| Failing step on the VM | Passed in rehearsal? | Look at |
| --- | --- | --- |
| Clone, descriptor download, image pull | Yes | VM egress or proxy (A.3), the production token's scopes or expiry, a typo in the token entry |
| Clone, descriptor download, image pull | No | Token scopes or GitLab settings, release descriptor, registry cleanup policy |
| Auxiliary image build | Yes | Docker Hub or Alpine mirror egress from the VM, anonymous pull limits |
| Stack start or smoke check | Yes | Ports already in use, VM resources, edits to `.env` or files under the deployment directory |
| Browser access, TLS errors | Yes | Hostname mapping and SOCKS resolution (A.4), certificate trust, the configured `SHAREWISE_PUBLIC_HOST` |
| SSH, firewall, accounts | Not rehearsed | The bootstrap OS stage and manual host changes |
