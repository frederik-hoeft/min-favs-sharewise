# P2.6c/d: Deployment host and scripted deployment implementation plan

**Status:** Draft, not approved. The maintainer actions are recorded in detail, starting with Phase A, which precedes specification approval. Agent implementation phases are outlined only; they are detailed and approved after the [specification](specification.md) is approved. **Scope:** [P2.6c and P2.6d](../backlog.md#p26---production-packaging-deployment-and-cicd). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Working conventions

Items marked **Maintainer** are manual actions by the human on GitLab, the eduDScloud VM or their own machine. Items marked **Agent** are repository changes delivered as reviewable patches. A checked box means verified and human-approved, as elsewhere in the workflow.

Record the evidence of each maintainer action below its phase: the date, what was run and the observed result. Command output may be summarized, and host facts such as addresses, versions and sizes are not secret. **Never record or paste** tokens, passwords, private keys, certificate private material or a complete `.env` into this plan, a commit, an issue or a chat.

Some results contradict a specification decision, for example no egress to GitLab, no usable hostname or no project access tokens. Record such a result here, and revise the specification before continuing with dependent phases. Facts that only fill in a *to verify* value are entered into the specification directly.

## Baseline and sequencing

- [x] **Agent:** merge `main` (`27aa1a38`) into `task/p2.6cd-deployment` and push (December 6, 2026). Revise the draft specification against current `main` and add the local rehearsal (D12).
- [x] **Maintainer:** complete Phase A, then review and approve the specification. Commit and push the approved specification (approved December 6, 2026).
- [ ] **Agent:** detail Phases B–D after specification approval; **Maintainer:** approve this plan, then commit and push it before dependent implementation.

Phases B and C build the tooling, and Phase D rehearses it locally. Only then does Phase E touch the VM. Each phase ends with a human-reviewed gate. The VM phases deliberately follow a successful rehearsal of the same tooling revision, so that a VM failure can be localized (see [localizing VM failures](#localizing-vm-failures-with-the-rehearsal)).

## Phase A - Host discovery and GitLab prerequisites (maintainer)

**Purpose:** settle the facts marked *to verify* in the specification before host-specific tooling is written. Nothing in this phase depends on new repository code. Collect the outputs and send them for review; the agent folds them into the specification.

### A.1 Access to the VM

- [ ] Find your group's eduDScloud network details in the course material (Exercise 6): the VM's private address, how SSH reaches it through `ssh.inform.hs-hannover.de` and the pfSense gateway, and the initial `student` credentials.
- [x] Log in from your machine, typically with `ssh -J <hsh-user>@ssh.inform.hs-hannover.de student@<vm-address>`, adjusted to what the guide prescribes. Record the working command without credentials.
- [x] Ask the course staff whether SSH password authentication may be disabled on the VM once personal key-based accounts work, given that the `student` password must stay unchanged (Q10).
- [x] Ask every team member whether their HsH account can log in to `ssh.inform.hs-hannover.de` with a key (Q7). The course prescribes this access path for every student: their own HsH user name and SSH key on both hops. The maintainer's config uses their own HsH user name for both. Two members logging in independently is verified in Phase E (C-06).

**Evidence (December 6, 2026).** `ssh -J edudscloud_lab student@192.168.180.2` logs in to the VM directly from the maintainer's machine; `192.168.180.2` is the VM's private address. The maintainer's SSH config defines the two hops. `edudscloud_hsh` is `ssh.inform.hs-hannover.de`. `edudscloud_lab` is the lab hop `10.0.30.180`, presumably the group's pfSense gateway, reached with `ProxyJump edudscloud_hsh`. The lab entry opens no shell. It only forwards: a SOCKS proxy on local port 1080 and the gateway's OpenVPN port 1194 to local port 1194.

The lab hop's forwards exist only while `ssh edudscloud_lab` runs as its own session. Used as a jump host with `-J`, the lab entry passes the SSH connection through and opens no SOCKS proxy. Browser access to the eduDScloud network therefore needs that session. This includes the Proxmox web interface, which shows the gateway and the `docker-01` VM and offers a console on the VM, a way in if SSH access breaks. The `edudscloud_hsh` entry forwards local port 1080 as well, so two such sessions compete for the browser's proxy port.

**Contradiction:** the course does not permit changing the default `student` password, and SSH password authentication stays enabled (Q10). The team accepts the resulting risk because the course is the first project to use the eduDScloud setup. D2, D5 and C-04 assumed the opposite and are revised accordingly.

### A.2 Host facts

- [x] Run the following on the VM and record the output:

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

These outputs establish the OS release that the rehearsal container must match (D12) and the resources (Q6). They also show the Compose version, the existing firewall tooling and any preconfigured proxy (Q3).

**Evidence (December 6, 2026)**, confirmed by a second identical run:

- **OS and resources:** Ubuntu 26.04.1 LTS (`resolute`), `x86_64`, 2 vCPUs, 3.3 GiB RAM, 2.9 GiB swap. The root logical volume `ubuntu--vg-ubuntu--lv` has 15 GB, of which 7.2 GB are used and 6.8 GB are free. `/var/lib/docker` is on the root filesystem.
- **Docker:** Docker Engine - Community 29.9.0 (API 1.56), containerd 2.4.2, runc 1.5.2, Docker Compose v5.6.0. The `docker` and `ssh` services are active.
- **Accounts:** `student` (uid 1001) belongs to `sudo` and `docker`; `sudo` asks for a password. The account `favsadmin` belongs to both groups as well.
- **Listening sockets:** only SSH on `0.0.0.0:22` and `[::]:22`, held by `sshd` and by systemd (socket activation), plus the `systemd-resolved` stub on loopback port 53. Ports 80 and 443 are free.
- **Network:** hostname `docker-01`; `hostname -f` returns the same single-label name. `ens19` has `192.168.180.2/25` from DHCP (lease about 100 minutes); the default route goes to `192.168.180.1`. A WireGuard interface `wg0` has `10.200.202.10/32` with a route to `10.200.202.0/24`. `docker0` uses `172.17.0.0/16`. DNS goes through the `systemd-resolved` stub with no search domain.
- **Firewall:** `ufw`, `nft` and `iptables` are installed. UFW is inactive, and the ruleset contains only Docker's `iptables-nft` tables, so incoming traffic to the host is not filtered.
- **Proxy:** no proxy variables in the shell, no `Environment` on the Docker service and no proxy file in `/etc/apt/apt.conf.d/`.

**Contradiction:** the VM runs Ubuntu 26.04 LTS, not Debian as the specification assumed. The specification's context, D12 and Q9 are revised accordingly; the rehearsal container uses `ubuntu:26.04` with Docker Engine 29.9 and Compose 5.6 from Docker's repository.

**Follow-up checks** that refine Q6, D5 and D6 (`wg show` prints no private key):

```bash
sudo ufw status verbose; sudo nft list ruleset | tail -n +41
sudo vgs; sudo lvs; lsblk
docker system df; cat /etc/docker/daemon.json 2>/dev/null
sudo wg show; systemctl list-units --all | grep -i -e wg -e wireguard
getent passwd favsadmin; sudo test -s /home/favsadmin/.ssh/authorized_keys && echo favsadmin-has-keys
ls /etc/ssh/sshd_config.d/; sudo sshd -T | grep -E -i '^(passwordauthentication|pubkeyauthentication|kbdinteractiveauthentication|permitrootlogin) '
```

**Evidence (December 6, 2026):**

- **Disk:** the volume group `ubuntu-vg` has 30 GB on `sda3`, of which only 15 GB are allocated to the root volume; **15 GB are unallocated** (Q6).
- **Docker:** no `/etc/docker/daemon.json`. Existing data is small and not ShareWise's: 2 images (506 MB), 1 stopped container and 1 empty volume.
- **WireGuard:** `wg-quick@wg0` is active and listens on UDP port 50097. Its single peer is at an external public address with allowed IPs `10.200.202.0/24`; the last handshake was six days ago.
- **`favsadmin`:** uid 1000, the VM's first account, with authorized SSH keys.
- **SSH:** the only drop-in is `50-cloud-init.conf`; effective settings are `passwordauthentication yes`, `pubkeyauthentication yes`, `kbdinteractiveauthentication no` and `permitrootlogin prohibit-password`.

- [x] Find out what `favsadmin` and `wg0` are for. The maintainer does not know; `favsadmin` looks like an account of the course operators, and the tooling leaves it untouched (D5). The team later disabled `wg0` (A.3).
- [x] Find out whether `192.168.180.2` is fixed. The maintainer confirmed that the address stays the same (D6).

### A.3 Network egress (Q3)

- [x] Find the registry hostname: in GitLab, open **Deploy → Container Registry**. The `docker login <host>` command shown there names it: `docker.gitlab.gwdg.de`.
- [x] Run these checks on the VM. An HTTP `401` from a `/v2/` endpoint means the registry is reachable and only asks for authentication:

    ```bash
    curl -sSI https://gitlab.gwdg.de/ | head -1
    curl -sS -o /dev/null -w '%{http_code}\n' https://docker.gitlab.gwdg.de/v2/
    curl -sS -o /dev/null -w '%{http_code}\n' https://registry-1.docker.io/v2/
    curl -sSI https://dl-cdn.alpinelinux.org/alpine/ | head -1
    GIT_TERMINAL_PROMPT=0 git ls-remote https://gitlab.gwdg.de/min-favs/sharewise.git 2>&1 | head -3
    sudo docker pull alpine:3.24 && sudo docker image rm alpine:3.24
    ```

The last line checks that the Docker daemon itself has egress to Docker Hub. The `curl` lines only test the shell's network path. If anything works only through an HTTP proxy, record the proxy host and port. The host's Git client, Docker daemon and Docker builds each need it configured.

**Evidence (December 6, 2026).** Every check failed at name resolution: `curl` and `git` reported `Could not resolve host` for `gitlab.gwdg.de`, `registry-1.docker.io` and `dl-cdn.alpinelinux.org`. The Docker daemon's lookup of `registry-1.docker.io` timed out at the local `systemd-resolved` stub (`127.0.0.53`), which means no upstream DNS server answered. The registry check did not run, because the command still held the `<registry-host>` placeholder. The run does not yet show whether the VM has outbound HTTPS at all.

**Diagnosis** separates DNS from routing. It shows which DNS server the VM uses and whether the gateway and a public address answer by IP. The last two lines resolve names over HTTPS (DoH) through `1.1.1.1` and so bypass the VM's DNS:

```bash
resolvectl status | head -40
resolvectl query gitlab.gwdg.de
ping -c 2 -W 2 192.168.180.1; ping -c 2 -W 2 1.1.1.1
curl -sS -o /dev/null -w '%{http_code}\n' --connect-timeout 5 https://1.1.1.1/
curl -sS -o /dev/null -w '%{http_code}\n' --connect-timeout 5 --doh-url https://1.1.1.1/dns-query https://gitlab.gwdg.de/
curl -sS -o /dev/null -w '%{http_code}\n' --connect-timeout 5 --doh-url https://1.1.1.1/dns-query https://docker.gitlab.gwdg.de/v2/
```

**Evidence (December 6, 2026).** The VM has **direct outbound access**, and the gateway `192.168.180.1` and `1.1.1.1` answer ping. With names resolved over DoH, `https://1.1.1.1/` returns `301`, `https://gitlab.gwdg.de/` returns `302` and `https://docker.gitlab.gwdg.de/v2/` returns `401`, so the registry is reachable and only asks for authentication. No proxy is needed.

**Name resolution is broken by `wg0`.** `systemd-resolved` lists `192.168.180.1` as the DNS server of `ens19`. It also lists `10.200.202.1` as the DNS server of `wg0`, with the routing domain `~.`. That domain sends **every** lookup to `10.200.202.1` through the tunnel, whose peer last answered six days ago (A.2). `resolvectl query gitlab.gwdg.de` therefore times out. `wg-quick` presumably applies this DNS setting from the tunnel's configuration, which the team does not own.

- [x] Confirm that the gateway resolves names: `resolvectl query -i ens19 gitlab.gwdg.de` returns `134.76.8.53` through `ens19` in 7 ms, so only the `wg0` setting is at fault.
- [x] Remove the `wg0` DNS setting. The team decided to disable the tunnel, which ShareWise does not use: `sudo systemctl stop wg-quick@wg0` and `sudo systemctl disable wg-quick@wg0` (December 6, 2026). Inform the course staff, in case they rely on it.
- [x] Confirm that the tunnel stays down and names resolve, then rerun the A.3 checks:

    ```bash
    systemctl is-enabled wg-quick@wg0; systemctl is-active wg-quick@wg0; ip -br link show wg0
    resolvectl status | head -20; resolvectl query gitlab.gwdg.de
    ```

**Evidence after disabling `wg0` (December 6, 2026).** `wg-quick@wg0` is `disabled` and `inactive`, and the `wg0` device no longer exists. `systemd-resolved` uses only `192.168.180.1` on `ens19`, and `gitlab.gwdg.de` resolves to `134.76.8.53`. All A.3 checks pass without a proxy:

| Check | Result |
| --- | --- |
| `https://gitlab.gwdg.de/` | `HTTP/1.1 302 Found` |
| `https://docker.gitlab.gwdg.de/v2/` | `401`: reachable, asks for authentication |
| `https://registry-1.docker.io/v2/` | `401`: reachable, asks for authentication |
| `https://dl-cdn.alpinelinux.org/alpine/` | `HTTP/2 200` |
| `git ls-remote` of the project | asks for credentials (`terminal prompts disabled`): reachable, private |
| `docker pull alpine:3.24` by the daemon | pulled and removed |

Whether the tunnel stays down after a reboot is confirmed with `systemctl is-active wg-quick@wg0` after the VM's next restart.

### A.4 Hostname and browser access (D6, Q2)

- [x] Open the SOCKS proxy with `ssh edudscloud_lab` alone, without an `edudscloud_hsh` session holding the same port, and point the browser at `localhost:1080` as in the course's Chrome SOCKS guide. With remote DNS, the proxy resolves hostnames at the lab hop, where the session opens no shell; the browser test below shows what resolves there.
- [x] Serve a temporary page on the VM, for example `sudo python3 -m http.server 80`, and stop it afterwards. In the proxied browser, try `http://192.168.180.2/` and `http://docker-01/`. Record which works. If only the address works, record which browser you use; the hostname mapping then comes from a browser host-resolver rule or a local hosts entry (D6).

**Evidence (December 6, 2026).** With only the `ssh edudscloud_lab` session open on the maintainer's machine, the server ran on the VM from the Proxmox console. In the browser behind the SOCKS proxy, `http://192.168.180.2/` loads, and `http://docker-01/` does not. The lab hop, which resolves names for the proxy, does not know the VM's name, so the hostname mapping has to come from the browser's machine (D6).

- [x] Test the hostname mapping with the proposed name `sharewise.internal` (Q2), with the temporary server running again, and record the browser, the operating system and which method works. Each method maps the name locally, so the browser sends the proxy an address instead of a name:
    - **Chrome host-resolver rule**, which needs no administrator rights: start a separate Chrome instance with its own profile directory, so that the flags take effect even while Chrome is already open, for example `chrome --user-data-dir=<temporary directory> --proxy-server="socks5://localhost:1080" --host-resolver-rules="MAP sharewise.internal 192.168.180.2"`. Open `http://sharewise.internal/`.
    - **Hosts entry** `192.168.180.2 sharewise.internal` on the local machine, which needs administrator rights. The browser must resolve names itself: in Chrome use `socks4://localhost:1080` as the proxy, and in Firefox clear **Proxy DNS when using SOCKS v5**.

**Evidence (December 6, 2026).** On Windows with Firefox Developer Edition, the hosts entry `192.168.180.2 sharewise.internal` with **Proxy DNS when using SOCKS v5** cleared loads `http://sharewise.internal/` through the SOCKS proxy. The Chrome host-resolver rule was not tested.

### A.5 GitLab prerequisites

- [x] Confirm that you hold the **Maintainer** role in `min-favs/sharewise`; project access tokens and protected tags require it.
- [x] Open **Settings → Access tokens** and check that project access tokens can be created (Q8). Do not create one yet: Phases D and E each create their own.
- [x] Check under **Settings → Repository → Protected tags** that the `dev-*` rule still exists and that you may create such tags. Preview releases for the rehearsal depend on it.
- [x] Check the container registry cleanup policy under **Settings → Packages and registries**. Record whether it is enabled and which tags it keeps. Rollback pulls older releases by digest, so the policy must not delete the version tags of recent releases.
- [x] Open the latest successful `main` pipeline and download the `image-release/release.json` artifact from its `release-images` job. Record the version and both image references; they are not secret. This also contributes to the open P2.6b evidence (B-04).

**Evidence (December 6, 2026).**

- **Roles:** the maintainer is the project **Owner**; all other team members are Maintainers. Either role may create project access tokens and protected tags.
- **Project access tokens** can be created (Q8).
- **Protected tags:** the `dev-*` rule exists, and Maintainers may create such tags.
- **Registry cleanup policy:** available but not enabled, so no tags are deleted and rollback targets stay available. Enabling it later must keep the version tags of recent releases (D8).
- **Release descriptor** of `main` pipeline IID 859 (pipeline `912832`), version `0.1.859`, commit `7a0cc522` (the merge of `task/p5.3a-lifecycle` into `main`). Its references are digest-qualified paths on `docker.gitlab.gwdg.de`, as D3 expects:
    - `backend`: `docker.gitlab.gwdg.de/min-favs/sharewise/backend@sha256:aa32480ffd2071121dc3424a7b4d756ef7019df039bb8e8348256e54cf23ff0d`
    - `frontend`: `docker.gitlab.gwdg.de/min-favs/sharewise/frontend@sha256:218465b5c5cac8c1b9c17bf81141d9a43e0535cac663429bab23bef7d6000ec0`

    The download covers the first half of B-04; pulling and starting these digests from a separate host follows in Phases D and F.

### A.6 Decisions and approval

- [x] Discuss the open questions of the specification with the team and record the answers. Decided on December 6, 2026:
    - **Q1:** no staging VM. The network contains a second VM, `docker-02` (`192.168.180.3`), which the team does not plan to use.
    - **Q4:** the script; Doco-CD may be added later but is not required.
    - **Q5:** CI does not publish the auxiliary images.
    - **Q7:** all members share the `student` account. The team assumes that creating accounts on the VM is not permitted, so the bootstrap creates none; the deployment directory and credential file belong to `root`.
    - **Q9:** the rehearsal runs in a privileged `ubuntu:26.04` container.
- [x] Review the revised specification; once its decisions reflect the recorded facts, approve it. The maintainer approved it on December 6, 2026.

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
- [ ] Extend the root volume into the volume group's unallocated 15 GB (Q6) with `sudo lvextend --resizefs -l +100%FREE ubuntu-vg/ubuntu-lv`, and check the result with `df -h /`.
- [ ] Confirm that two team members can log in independently, each from their own machine through their own HsH account (C-06).
- [ ] Clone the repository at the rehearsed tooling revision and run `bootstrap-host.sh` with both stages, twice (C-01).
- [ ] From another machine in the eduDScloud network, for example the gateway, check that only ports 22, 80 and 443 answer (`nc -zv <vm-address> 22 80 443 8080 5432`). (C-04).
- [ ] Record the certificate fingerprint printed by the bootstrap, and trust the certificate in the proxied browser (D6).

**Gate E:** C-01, C-04 and C-06 pass; the host configuration matches the rehearsed revision.

## Phase F - Production deployment acceptance (maintainer)

- [ ] Deploy the rehearsed preview release and open the front page and health endpoint through the SOCKS proxy (C-02, C-03).
- [ ] Run the upgrade, automatic rollback, manual rollback and restore scenarios with the same releases as in Phase D (D-01 to D-04).
- [ ] Register and log in with a team acceptance account in the browser (D-05).
- [ ] Inspect the repository, `.env`, script output and deployment log for secrets (C-05).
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
| SSH access, accounts | Not rehearsed | The bootstrap OS stage and manual host changes |
