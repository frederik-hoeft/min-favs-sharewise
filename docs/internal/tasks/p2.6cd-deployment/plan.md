# P2.6c/d: Deployment host and scripted deployment implementation plan

**Status:** Approved by the maintainer on December 6, 2026, with Phases B to D detailed; Phase A is complete. The [specification](specification.md) was approved on December 6, 2026. Phases E to G stay as maintainer and documentation steps; they are refined only when the rehearsal or the VM gives reason to. **Scope:** [P2.6c and P2.6d](../backlog.md#p26---production-packaging-deployment-and-cicd). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Working conventions

Items marked **Maintainer** are manual actions by the human on GitLab, the eduDScloud VM or their own machine. Items marked **Agent** are repository changes delivered as reviewable patches. A checked box means verified and human-approved, as elsewhere in the workflow.

Record the evidence of each maintainer action below its phase: the date, what was run and the observed result. Command output may be summarized, and host facts such as addresses, versions and sizes are not secret. **Never record or paste** tokens, passwords, private keys, certificate private material or a complete `.env` into this plan, a commit, an issue or a chat.

Some results contradict a specification decision, for example no egress to GitLab, no usable hostname or no project access tokens. Record such a result here, and revise the specification before continuing with dependent phases. Facts that only fill in a *to verify* value are entered into the specification directly.

## Baseline and sequencing

- [x] **Agent:** merge `main` (`27aa1a38`) into `task/p2.6cd-deployment` and push (December 6, 2026). Revise the draft specification against current `main` and add the local rehearsal (D12).
- [x] **Maintainer:** complete Phase A, then review and approve the specification. Commit and push the approved specification (approved December 6, 2026).
- [x] **Agent:** detail Phases B–D after specification approval; **Maintainer:** approve this plan, then commit and push it before dependent implementation (approved December 6, 2026).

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

**Evidence after a reboot (December 7, 2026).** After `sudo reboot` at the end of Phase F, `wg-quick@wg0` was `inactive`, and names resolved.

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

## Host design shared by Phases B to D

Phases B to D build one set of host tooling that the rehearsal (D12) and the VM run unchanged. This section fixes the host layout and the trust rules that all three phases rely on; the phases then add the parts in order.

**Host layout.** Everything lives under `/opt/sharewise`, owned by `root`. Team members operate it as `student` through `sudo` (D2, Q7); the bootstrap creates no accounts (D5).

| Path | Contents | Written by |
| --- | --- | --- |
| `tooling/` | Git checkout of the rehearsed tooling revision. Deployments never update it (D3). | Maintainer, with `git clone` |
| `config/production.env` | Host configuration rendered from the template: Compose project name, hostname, bind address, ports, issuers, key IDs and key modes. No secrets. | Bootstrap |
| `credentials/gitlab-token` | The installation's project access token (D4), mode `0600` | Bootstrap prompt |
| `assets/secrets/`, `assets/tls/` | Generated database passwords and the self-signed certificate, the input of the existing volume import | Bootstrap |
| `repo.git/` | Bare Git cache of fetched release commits | Deployment |
| `releases/<version>/` | The validated `release.json`, the exported `deploy/` tree and its generated `deploy/.env` | Deployment |
| `current`, `previous` | Symbolic links to release directories, switched atomically | Deployment |
| `state/` | Lock file and `deployments.log` (D11) | Deployment |
| `backups/` | `pg_dump` files in custom format, the last five kept (D8) | Deployment |

All releases share one Compose project name, so the named volumes for data, secrets, TLS and signing keys persist across releases. Each release directory carries a **generated `deploy/.env`**: the host configuration plus the two digest references from its descriptor. Operators never edit it. Plain `docker compose` commands in `/opt/sharewise/current/deploy` therefore see the same images and settings as the deployment script. This refines D7, which exported the image variables over a shared `.env`; the specification is updated with this plan.

**Trust rules.** Data from GitLab is used only after validation. The descriptor must name the requested version, its pipeline IID must match the version, the commit must be 40 lowercase hex characters, and each image reference must be `docker.gitlab.gwdg.de/min-favs/sharewise/<role>@sha256:<64 hex>`. After the pull, the images' OCI labels must carry the descriptor's version and commit, as CI checks them. Git verifies the exported commit by its hash. The token is read from its file and passed to `curl`, `git` and `docker login` only through standard input or a credential helper, never as a command argument, an environment variable or output.

**Concurrency.** Every member uses the same account, so two people could deploy at once. A lock file under `state/` admits one bootstrap or deployment at a time; a second attempt fails immediately and names the lock.

## Phase B - Host bootstrap and production configuration (agent)

**Purpose:** everything needed to prepare a host up to, but not including, the first deployment (D4, D5, D6, D9). **Prerequisites:** Gate A, this plan approved. **Affected contracts:** the local bootstrap keeps its behavior, files and messages; `lib-compose.sh` gains an optional environment-file path; Compose definitions do not change.

- [x] **Shared asset generation.** Move credential and TLS generation out of `prepare-local.sh` into `deploy/scripts/generate-assets.sh <asset-dir> <public-host>`. The hostname validation moves into the sourced `deploy/scripts/lib-hostname.sh`, because `prepare-local.sh` and the bootstrap also validate names before generating anything. `prepare-local.sh` calls the generator for `deploy/.local`, and the bootstrap for `/opt/sharewise/assets`. One implementation then owns password format, partial-fixture refusals, certificate names and validity, and the hostname and expiry checks. The local stack keeps its 365-day certificate; that also covers the course period on the VM.
- [x] **Environment file for Compose helpers.** `lib-compose.sh` accepts `SHAREWISE_ENV_FILE` and then calls Compose with `--env-file`, so `import-assets.sh` and `jwt-keys.sh` run against the host configuration from the tooling checkout without writing into it. Without the variable, the helpers keep requiring `deploy/.env`.
- [x] **Production configuration template** `deploy/host/production.env.template`. The bootstrap renders it from a few validated inputs: the installation name (`production` or `rehearsal`), the public hostname, the bind address and the HTTP and HTTPS ports. The template derives everything else:
    - the Compose project name `sharewise` or `sharewise-rehearsal`;
    - the IAM issuer `https://<host>`, with `:<port>` only when the HTTPS port is not 443;
    - the audience `sw-api-v1`, and the Group issuer derived from the IAM issuer as today;
    - the key IDs `iam-<installation>-1` and `groups-<installation>-1`;
    - both key modes set to `require-existing`.

    The VM uses `production`, `sharewise.internal`, `192.168.180.2`, `80` and `443`.
- [x] **Bootstrap script** `deploy/host/bootstrap-host.sh`, run with `sudo` and idempotent, with two separately selectable stages (D5):
    - **`os`:** checks the OS release and installs `git`, `curl`, `openssl` and `python3` if missing. It applies pending security updates once and confirms that unattended upgrades are enabled. It changes no accounts, SSH settings, firewall rules or network interfaces.
    - **`app --installation <name> --public-host <host> --bind-address <ipv4> [--http-port <n>] [--https-port <n>]`:** runs these steps in order. Each step verifies existing state instead of replacing it:
        1. **Preflight:** creates the directory layout with root ownership if missing, because the rehearsal skips the `os` stage. It then checks root, the lock, the Docker Engine and Compose versions the stack needs, at least 5 GB free for Docker, and name resolution and HTTPS access to `gitlab.gwdg.de` and `docker.gitlab.gwdg.de`. A resolution failure is reported as a DNS problem, because A.3 showed it can occur while HTTPS works.
        2. **Credential:** without a token file, the script prompts for the token without echo. It verifies the token with a GitLab API call and a registry login followed by a logout, then stores it with mode `0600`. An existing token is verified again. `--replace-token` renews it before its expiry (D4). A token that fails verification is never stored.
        3. **Configuration:** renders the template into a temporary file. It installs the file if none exists, keeps an identical one, and refuses a differing one, listing the changed keys, because a changed hostname or project would strand the certificate, issuers or volumes.
        4. **Assets:** generates the credentials and certificate with `generate-assets.sh`.
        5. **Volumes and keys:** runs `docker compose config` with the host configuration as a capability check, then imports the assets with the existing `import-assets.sh`. It builds the key-init images from the tooling checkout. Until a marker `state/keys-provisioned` exists, it runs both key-init jobs with `generate-if-absent` exported for that run only; this also completes an interrupted first provisioning. It then always verifies both authorities with `require-existing` and writes the marker. Afterwards, a lost key volume fails closed instead of creating a new identity (D9).
        6. **Report:** prints the certificate's SHA-256 fingerprint, the hosts-file line for team members and the next command to run.

    A second run with the same arguments changes nothing and preserves secrets, keys and data (R-01, C-01).
- [x] **SSH configuration template** `deploy/host/ssh-config.example` with three entries:
    - `edudscloud_hsh` for `ssh.inform.hs-hannover.de`, without its own SOCKS forward, so it no longer competes for port 1080 (A.1).
    - `edudscloud_lab` for the lab hop: SOCKS on port 1080, OpenVPN forward and no shell.
    - `sharewise-vm` for `student@192.168.180.2` through `ProxyJump edudscloud_lab`.

    Comments explain which session the browser needs and which one the administration uses. On December 7, 2026, the maintainer decided that the VM is always reached with `ssh -J edudscloud_lab student@192.168.180.2`, never through a configuration entry of its own. The `sharewise-vm` entry was removed from the template, and the runbook and D2 give the `-J` command.
- [x] **Tests** in `deploy/tests/test_host_bootstrap.py`, in the existing style with fake `docker`, `curl`, `git` and `apt-get` commands on `PATH` and a temporary host root:
    - template rendering for both installations, with and without a port in the issuer;
    - rejection of invalid hostnames, addresses, ports and installation names;
    - an identical configuration kept and a differing one refused;
    - the token prompt without echo, the token absent from every recorded argument and from all output, mode `0600`, and no file after a failed verification;
    - stage separation: `os` never calls Docker, and `app` never calls `apt-get`;
    - key provisioning: `generate-if-absent` only when no key volume exists, and always ending with `require-existing`;
    - a second run issuing no changing commands;
    - a lock held by another process causing an immediate failure;
    - a resolution failure producing the DNS message.

    The existing tests for the local bootstrap, asset import and key initialization keep passing; they only copy the two new helper scripts into their temporary trees.
- [x] **Validation:** `python3 scripts/ci/check-script-modes.py`, `bash -n` on the changed scripts, and the affected test classes with `python3 -m unittest`. ShellCheck is not installed in the agent environment. Running the local Compose acceptance (`deploy/scripts/test-compose.sh`) after the `prepare-local.sh` refactor is left to the maintainer or CI.

**Gate B:** the phase patch is reviewed and accepted by the maintainer, its offline tests pass, and the self-review record is in this plan.

**Phase B record (December 6, 2026), approved by the maintainer.** Implemented in `deploy/host/bootstrap-host.sh`, `deploy/host/lib-host.sh` (layout, lock, preflight and token handling, shared with Phase C), `deploy/host/production.env.template`, `deploy/host/ssh-config.example`, `deploy/scripts/generate-assets.sh` and `deploy/scripts/lib-hostname.sh`. The patch also changes `prepare-local.sh`, `lib-compose.sh` and the success message of `import-assets.sh`, which no longer calls host assets local.

Validation:

- `python3 scripts/ci/check-script-modes.py`: passed (29 shebang scripts).
- `bash -n` on all changed scripts: passed.
- `python3 -m unittest test_host_bootstrap test_asset_import test_production_compose test_iam_keys test_compose_lifecycle test_cleanup` in `deploy/tests`: 61 tests. All new tests pass. Two `test_iam_keys` tests fail with `PermissionError` in this environment; they failed identically before any Phase B change and are unrelated.
- Real Compose check: the rendered production configuration resolves to project `sharewise`, Nginx as the only service publishing ports, on `192.168.180.2:80` and `:443`, issuer `https://sharewise.internal`, and key IDs `iam-production-1` and `groups-production-1`. An exported key mode overrides the file's `require-existing`, as the first provisioning requires.
- Real Docker run of the application stage with the `rehearsal` installation, with GitLab, DNS and registry login faked: the first run imported the assets and generated both signing identities, and the second run verified everything without regenerating anything, with the same certificate. The test volumes were removed afterwards.
- Not run: ShellCheck (not installed) and the local Compose acceptance `deploy/scripts/test-compose.sh`, which is left to the maintainer.

Self-review:

| Severity | Finding | Disposition |
| --- | --- | --- |
| Medium | The `os` stage refreshed the package lists only when a tool was missing, so `unattended-upgrade` could work from stale lists. | Fixed: the stage always runs `apt-get update` first; the test expects it. |
| Low | The disk check failed with a bare `df` error when the Docker daemon runs on another machine, as in this devcontainer. | Fixed: the preflight names the cause and says to run the tooling on the Docker host. |
| Low | The shared hostname check accepted a label ending in a hyphen (`a-.b`), because a pattern lacked its trailing wildcard. | Fixed in `lib-hostname.sh`, with a test; the local bootstrap gains the same stricter check. |
| Low | Key provisioning keyed on missing key volumes, which would silently create a new identity after a lost volume. | Changed to a provisioning marker, as described above. |
| Note | Messages point to `deploy/host/README.md`, which Phase D writes. | Accepted for the phase sequence. |

## Phase C - Deployment, rollback and backup (agent)

**Purpose:** the single deployment command with smoke check, automatic and manual rollback, backups and the deployment log (D3, D7, D8, D11). **Prerequisites:** Gate B. **Affected contracts:** none outside the new files; the release descriptor format from P2.6b is consumed as is.

- [x] **Release descriptor resolution** in `deploy/scripts/release-descriptor.py`, using only the Python standard library. The version determines the release:
    - `0.1.<iid>` is a `main` release;
    - `0.1.<iid>-<slug>` is a preview from the protected tag `dev-<slug>`, accepted only with `--preview` (D3).

    The helper looks up the successful pipeline with that IID on the matching ref through the GitLab API, including pagination. It finds that pipeline's `release-images` job and downloads `image-release/release.json`. It validates the descriptor by the trust rules above and writes it to a given path. HTTP 401 and 403 are reported as an invalid, expired or insufficiently scoped token, and 404 or a missing job as an unknown release. The token never appears in messages. The GitLab URL is configurable only so that tests can use a local fake server.
- [x] **Deployment script** `deploy/scripts/deploy.sh`, run with `sudo` from the tooling checkout, with these subcommands:
    - `deploy <version> [--preview] [--operator <name>]`
    - `rollback [--operator <name>]`
    - `status`
    - `backup`
    - `verify-backup <file>`

    Without `--operator`, the script asks for a name, because the shared account cannot identify the operator (D11).

    `deploy` runs in two parts. **The first part changes nothing that is running**, so a failure there leaves the current release untouched:
    1. Preflight: the same checks as the bootstrap, plus a warning when the certificate expires within 30 days.
    2. Resolve and validate the descriptor. If the version is already current and the smoke check passes, the run is logged as a no-op and ends (D7).
    3. Fetch the commit into `repo.git` with the token through a credential helper, and export its `deploy/` tree into a temporary release directory, which is renamed when complete.
    4. Generate the release's `deploy/.env` and run `docker compose config` as the capability check. The images must equal the digest references, and only Nginx may publish ports, on the configured address and ports. A release without production-capable Compose support fails here (D3).
    5. Log in to the registry with the token on standard input, pull both digests, and always log out. Then check the images' OCI labels against the descriptor.
    6. Build the PostgreSQL and key-init images from the release tree.
    7. If a release is running, take a `pg_dump` backup through the current release directory. The script checks the backup with `pg_restore --list`, removes all but the five most recent backups, and aborts the deployment if the backup fails.

    **The second part switches the stack.** `docker compose up -d --no-build --remove-orphans --wait` starts the new release. The smoke check then follows the approach of `test-compose.sh`: from the backend container, `curl --connect-to` reaches Nginx over HTTPS with the configured hostname, so SNI and `Host` match. `/api/system/v1/health` must report `"status":"UP"`, and the front page must return `200`.
    - **On success**, `previous` and `current` are switched, the attempt is logged, and releases and application images that neither link uses are removed.
    - **On failure**, the script prints `docker compose ps` and the last 100 log lines of each service. It then redeploys the previous release and runs the smoke check again, logs both outcomes, and exits non-zero (D8, D11). On a first deployment, there is no previous release, and the script says so.

    `rollback` redeploys `previous` the same way, with a backup first, and swaps the links. When the smoke check fails after a rollback, the message points to the restore procedure, because Flyway migrations are forward-only (D8). `verify-backup` restores a backup into a disposable `postgres:18-trixie` container without network, checks the Flyway history, and removes the container (D-04). `status` shows `current`, `previous`, the running services and the last log entries.

    Each log line is tab-separated: UTC time, operator, action, version, backend digest, frontend digest, previous version and result. It never contains a secret (C-05).
- [x] **Failure injection** for R-04 and D-02: a deliberately broken preview release, tagged `dev-p26cd-broken`. It comes from a scratch commit that is never merged. That commit changes the release's own `deploy/compose.yaml` so that the backend fails at startup in a way the generated `.env` cannot override, for example a literal, nonexistent key-file path. Phase C confirms that the tag pipeline still publishes such a release, and records the exact change in the runbook (Phase D).
- [x] **Tests:**
    - `deploy/tests/test_release_descriptor.py` runs against a local fake GitLab server. It covers both release kinds, pagination, the version and IID match, wrong registry paths and malformed digests, extra or missing fields, a missing job, 401 and 403 responses, and the token's absence from all output.
    - `deploy/tests/test_deploy_script.py` uses fake `docker`, `git` and `curl` commands. It covers:
        - no switching command when any first-part step fails, including a failed backup or label check;
        - the no-op redeploy;
        - an automatic rollback after a failed smoke check, with a non-zero exit and log lines for both outcomes;
        - no rollback on a first deployment;
        - `rollback` swapping the links;
        - backup pruning to five;
        - registry logout after a failed pull;
        - the lock refusing a second run;
        - the token's absence from arguments, output and the log.
- [x] **Validation:** as in Phase B, with the new test classes.

**Gate C:** the phase patch is reviewed and accepted, its offline tests pass, the failure-injection change is recorded, and the self-review record is in this plan.

**Phase C record (December 6, 2026), approved by the maintainer.** The maintainer chose to verify the two GitLab-dependent assumptions in the rehearsal (R-02) rather than beforehand. Implemented in `deploy/scripts/release-descriptor.py` and `deploy/scripts/deploy.sh`, with tests in `deploy/tests/test_release_descriptor.py`, `deploy/tests/test_deploy_script.py` and the shared fake `deploy/tests/fake_gitlab.py`. Beyond the plan text:

- When the requested version is already current but fails the smoke check, `deploy` starts it again and logs a `repair`, instead of reporting a no-op.
- A current release whose database is not running, or whose directory is missing, blocks `deploy` and `rollback`, because the switch may run migrations on data without a backup.
- `status` requires root, because the release directories are root-only.

**Failure-injection release (R-04, D-02).** On a scratch branch from the tooling revision, change one line of the backend environment in `deploy/compose.yaml`, from `SHAREWISE_IAM_AUTH_KEYS_0_PUBLIC_KEY_FILE: /run/iam/public/active.pem` to `.../missing.pem`. Commit it, tag the commit `dev-p26cd-broken`, and push only the tag; never merge the branch. The generated `.env` cannot override this literal path. The backend loads its IAM keys when it starts, so it never becomes healthy, and the deployment takes the automatic-rollback path. With this change applied, all deployment contract tests that the tag pipeline runs still pass, and no other CI job reads `deploy/compose.yaml`, so the pipeline publishes the release.

Validation:

- `python3 -m unittest test_deploy_script test_release_descriptor test_host_bootstrap` in `deploy/tests`: 40 tests, all passing.
- `python3 scripts/ci/check-script-modes.py`: passed (31 shebang scripts). `bash -n deploy/scripts/deploy.sh`: passed.
- Mutation checks: removing the registry logout after a failed pull, or moving the backup after the switch, each makes the corresponding test fail.
- Real Docker check of `verify-backup`: a dump with a Flyway history table restores into the disposable container (`exit 0`, three migrations reported), an invalid file fails, and no container remains.
- The failure-injection change was applied temporarily: the full `deploy/tests` suite (125 tests) shows only the two known, unrelated `test_iam_keys` failures.
- Not run: ShellCheck (not installed). The real GitLab, registry and Compose interaction is exercised by the rehearsal (Phase D).

Self-review:

| Severity | Finding | Disposition |
| --- | --- | --- |
| High | `verify-backup`'s cleanup trap referred to a function-local variable, so every run ended with "unbound variable", exit 1 and a leftover container. | Fixed with a global container name; verified with real Docker. |
| Medium | A stopped database or missing directory of the current release made `deploy` and `rollback` skip the backup silently. | Fixed: both fail closed with a message; a test covers it. |
| Medium | `urllib` forwards the token header across redirects, for example to object storage for artifacts. | A redirect handler drops the token for another origin; a test confirms that plain `urllib` would leak it. |
| Note | The registry user name `sharewise-deploy` and fetching a commit by its hash depend on GitLab behavior. | Verified by the rehearsal (R-02): both work with the real GitLab. |

## Phase D - Local rehearsal (agent tooling, maintainer run)

**Purpose:** run the complete host workflow against the real GitLab project on a disposable host before the VM is touched (D12). **Prerequisites:** Gate C. **Affected contracts:** the smoke probe's guard admits the rehearsal project.

**Agent:**

- [x] **Rehearsal image** `deploy/rehearsal/Dockerfile`, based on `ubuntu:26.04`. It installs Docker Engine 29.9 and Compose 5.6, pinned from Docker's apt repository to the versions recorded in A.2, plus `git`, `curl`, `openssl` and `python3`. Its entry point starts `dockerd`, and the inner Docker data lives on a dedicated volume.
- [x] **Launcher** `deploy/rehearsal/rehearsal.sh` with three commands:
    - `start` builds the image and starts the privileged container `sharewise-rehearsal`. It publishes only `127.0.0.1:9080` and `127.0.0.1:9443` on the maintainer's machine, without a workspace mount, the host's Docker socket or credentials. It refuses to start when a rehearsal container already exists, so every rehearsal begins empty.
    - `shell` opens a shell inside the container.
    - `destroy` removes the container and its volumes after confirmation.

    Inside the rehearsal, the operator follows the VM procedure. The bootstrap runs with `app --installation rehearsal --public-host sharewise-rehearsal.internal --bind-address 0.0.0.0 --http-port 9080 --https-port 9443`. The outer and inner ports are equal, so redirects and the issuer match the browser's origin. The browser reaches the rehearsal through the hosts entry `127.0.0.1 sharewise-rehearsal.internal`, without SOCKS.
- [x] **Smoke probe guard.** `api-http-smoke.py` accepts the Compose project `sharewise-rehearsal`, in addition to the disposable acceptance projects, and keeps refusing `sharewise`. The runbook gives the exact command for R-03. The probe's tests cover both names.
- [x] **Operator runbook** `deploy/host/README.md`, the single guide for the VM and the rehearsal. It covers:
    - access through the SSH template, and browser setup with the hosts entry and local name resolution (A.4);
    - the bootstrap, `deploy`, `rollback`, `status` and backup verification;
    - the manual restore of a backup into the live database;
    - token renewal and certificate trust;
    - the failure-injection release;
    - a troubleshooting table that follows [localizing VM failures](#localizing-vm-failures-with-the-rehearsal), including the DNS failure found in A.3.

    Phase G reconciles the other deployment documents with it.
- [x] **Tests and validation:** an offline launcher test with a fake `docker` checks:
    - `--privileged` and loopback-only port publishing;
    - no bind mount of the workspace or the Docker socket;
    - the refusal on an existing container;
    - the confirmation before `destroy`.

    Docker is available in the agent environment, so the agent also builds the image once, starts it, compares the inner `docker version` and `docker compose version` with the pins, and destroys it.

**Gate D, part 1:** the tooling patch is reviewed and accepted. Its commit is the tooling revision for the rehearsal.

**Phase D tooling record (December 6, 2026), approved by the maintainer.** Implemented in `deploy/rehearsal/Dockerfile`, `deploy/rehearsal/entrypoint.sh`, `deploy/rehearsal/rehearsal.sh` and the runbook `deploy/host/README.md`, with the probe guard in `deploy/scripts/api-http-smoke.py` and tests in `deploy/tests/test_rehearsal_launcher.py` and `deploy/tests/test_api_http_smoke.py`. Beyond the plan text:

- The image verifies Docker's repository signing key by its fingerprint, pins `docker-ce`, `docker-ce-cli` and `docker-compose-plugin` through an apt preference, and fails its build if the installed versions differ from the pins. It also installs `sudo`, so the runbook's commands work unchanged inside the rehearsal.
- The entry point moves the container's processes into a leaf cgroup before it starts `dockerd`, as `docker:dind` does, so that the inner engine can delegate cgroup controllers under cgroup v2. `rehearsal.sh` runs the container with `--init` and on the default bridge network, so the inner engine inherits a working resolver.
- `start` also refuses a leftover Docker data volume, and a failed start removes both the container and the volume, so a retry is not blocked.
- `verify-backup` from Phase C left the disposable container's anonymous data volume behind, which held a full restored copy of the database. It now removes the container with `--volumes`; a new test covers both outcomes.
- The runbook documents four manual procedures: the live restore, the certificate replacement, the recovery of the credential files from the volumes and a deliberate change of the host configuration. Script messages point to them.

Validation:

- `python3 -m unittest test_api_http_smoke test_rehearsal_launcher test_deploy_script` in `deploy/tests`: 41 tests, all passing. The launcher test checks `--privileged`, loopback-only publishing of exactly ports 9080 and 9443, the named Docker data volume as the only mount, no Docker socket, environment or network options, the refusal on an existing container or volume, the cleanup after a failed start and the confirmation before `destroy`. The probe tests admit `sharewise-rehearsal` and refuse `sharewise`, `sharewise-rehearsal-2`, an empty name and a different Compose file.
- After the message change in `generate-assets.sh`, `python3 -m unittest test_host_bootstrap test_asset_import`: 16 tests, all passing.
- Mutation check: without `--volumes` in the `verify-backup` cleanup, the new test fails.
- `python3 scripts/ci/check-script-modes.py`: passed (33 shebang scripts). `bash -n` on all three changed shell scripts: passed. All links and anchors in the runbook resolve.
- Real Docker (local engine 28.5.1):
    - `rehearsal.sh start` builds the image, and the inner engine reports Docker Engine 29.9.0 and Compose v5.6.0.
    - Inside, a container pulls `nginx:alpine` and publishes a port that answers `200`. Inner containers resolve `gitlab.gwdg.de` and reach HTTPS endpoints, and the host reaches the GitLab API.
    - A second `start` is refused. `destroy` keeps everything when declined, and after confirmation leaves neither the container nor its volume.
    - `verify-backup` with a dump holding a Flyway history restores, reports two migrations and leaves no volume behind. The six volumes that the Phase C validation had leaked were removed.
- The live-restore command `pg_restore --clean --create` was tested on a disposable `postgres:18-trixie` with the real role layout: data written after the dump is reverted, newer tables disappear, the database grants survive, and `sharewise_app` can still connect and read.
- Not run: ShellCheck (not installed). The runbook's procedures as a whole are exercised by the rehearsal (R-01 to R-04); the certificate replacement and the configuration change are not part of the rehearsal scenarios.

Self-review:

| Severity | Finding | Disposition |
| --- | --- | --- |
| High | `verify-backup` (Phase C) left each disposable container's anonymous volume, a full restored copy of the database, under the Docker root. | Fixed with `docker rm --volumes`, covered by a test, and verified with real Docker. |
| Medium | The probe guard reads `COMPOSE_PROJECT_NAME` from the environment, whereas the release's `.env` names the project for Compose. | Compose gives the environment precedence over `.env`, so the guard checks the project that the probe's commands reach. On the VM, setting the rehearsal name makes those commands target a nonexistent project and fail, without writes. |
| Note | The host messages of `generate-assets.sh` from Phase B said "restore the missing files from your copy", but no decision provides a copy of the host's secrets outside the host. | The maintainer decided against an off-host copy: the secrets are useful only with the volumes on the same host. The messages point to a runbook procedure that copies the files back from the volumes; its commands were tested with real Docker, including the stop on a missing volume. |
| Medium | The `dev-p26cd-1` tag pipeline failed in `test-deployment-contract`: the bootstrap parsed GNU `diff` output to list the changed configuration keys, but the CI image's BusyBox `diff` prints only the unified format, so the refusal listed no keys. The refusal itself still worked. | Fixed with a plain `awk` comparison. The full `deploy/tests` suite passes in the CI image `nginx:1.30.7-alpine3.24` with the job's packages: 135 tests, one skipped as in CI. |
| Note | Through `docker exec`, an attached `docker run` inside the rehearsal host printed nothing when it first had to pull its image; later runs printed normally. | A Docker CLI behavior outside the tooling: no script relies on attached output after an implicit pull. |
| Note | Inside the container, the inner engine uses the `cgroupfs` driver, whereas a systemd host such as the VM normally uses `systemd`. | Neither Compose behavior nor the tooling depends on the cgroup driver. |

**Maintainer:**

- [x] Create a **rehearsal** project access token: Reporter role, scopes `read_api`, `read_registry`, `read_repository`, a short expiry. Keep it in your password manager. It is never used on the VM.
- [x] Create a preview release from the task branch. Push the reviewed tooling commit, then run `git tag dev-p26cd-1 <commit>` and `git push origin dev-p26cd-1`. Wait until the tag pipeline passes, including `release-images`, and record the version (`0.1.<IID>-p26cd-1`).
- [x] Run `deploy/rehearsal/rehearsal.sh start`, then `shell`. Inside, clone the repository to `/opt/sharewise/tooling` at the tooling revision, entering the rehearsal token only at Git's password prompt. Run the bootstrap application stage twice (R-01).

    **Evidence (December 6, 2026).**
    - **Token:** the maintainer created the rehearsal token with the Reporter role and the three scopes.
    - **Preview release:** the first tag pipeline, on commit `e20fffbe`, failed in `test-deployment-contract` on the BusyBox `diff` defect recorded in the Phase D self-review. After the fix, the tag `dev-p26cd-1` was recreated on the tooling revision `d4c47c02`. Its pipeline passed and published version `0.1.879-p26cd-1`.
    - **Bootstrap, first run (R-01):** the bootstrap verified and stored the token, and wrote the host configuration. It generated the database credentials and a certificate for `sharewise-rehearsal.internal`, and imported them into new volumes. It built both key-init images and provisioned the signing keys `iam-rehearsal-1` and `groups-rehearsal-1`.
    - **Bootstrap, second run (R-01):** it asked for no token and only verified the stored token, the identical configuration, the existing credentials and certificate, and both keys. Both runs printed the same certificate fingerprint, `D0:02:0D:…:24:8E:66`.
    - **Image cache:** `rehearsal.sh start` finished in seconds, because the outer image was still in the maintainer's Docker build cache. The inner engine nevertheless started empty: it pulled `alpine:3.24` and built the key-init images.
- [x] Deploy the preview release (R-02), then repeat the pull step with the token revoked or without it and confirm that it fails clearly. Run the smoke probe and open the front page in a browser (R-03).

    **Evidence (December 6, 2026).**
    - **Deployment (R-02):** `deploy 0.1.879-p26cd-1 --preview` resolved the descriptor and fetched commit `d4c47c02` by its hash. It pulled the backend `…/backend@sha256:04cc25e3…` and the frontend `…/frontend@sha256:6457a506…` with the registry user name `sharewise-deploy`, which settles both GitLab assumptions from Phase C. It then built the PostgreSQL and key-init images and started the stack, and every service became healthy within 30 seconds. The smoke check passed, and the log recorded the operator, both digests and `succeeded`, with no previous release. `status` showed the backend, frontend and PostgreSQL healthy, with only the frontend publishing ports 9080 and 9443.
    - **Pull without credentials (R-02):** after the deployment, the registry refused a pull of the same backend digest with `access forbidden`, and Docker's configuration held no stored registry credentials. The removal of the local image before the pull was refused, because the running container uses it. The registry nevertheless answered the pull, so the check stands. After R-04, with the rehearsal token revoked in GitLab, `deploy 0.1.880-p26cd-2 --preview` failed with `GitLab rejected the token: it is invalid, expired or revoked` and exit code 1, and `status` was unchanged.
    - **Probe and browser (R-03):** `api-http-smoke.py` passed its IAM checks (registration, login, refresh rotation, logout and ES256 verification) and its profile and group checks. In Firefox, `https://sharewise-rehearsal.internal:9443/` loaded with the bootstrap's certificate, and registering an account through the front end worked.
- [x] Create a second preview release and the broken release `dev-p26cd-broken`, then run the upgrade, broken-release, manual-rollback and restore scenarios (R-04).

    **Evidence (December 6, 2026).** The maintainer ran each scenario with the commands and expected results given in the session, and confirmed that every result matched; the outputs were not pasted. The releases, all of which Phase F uses again on the VM:

    | Version | Tag | Commit | Purpose |
    | --- | --- | --- | --- |
    | `0.1.879-p26cd-1` | `dev-p26cd-1` | `d4c47c02` | First deployment |
    | `0.1.880-p26cd-2` | `dev-p26cd-2` | `d4c47c02` | Upgrade target |
    | `0.1.881-p26cd-broken` | `dev-p26cd-broken` | `1b5c4a96` | Failure injection |

    - **Upgrade (D-01):** `deploy 0.1.880-p26cd-2` backed up the database of `0.1.879-p26cd-1` as `…-0.1.879-p26cd-1-before-0.1.880-p26cd-2.dump`, switched and passed the smoke check. `status` showed `0.1.880-p26cd-2` as current and `0.1.879-p26cd-1` as previous. The account registered during R-03 could still log in.
    - **Broken release (D-02):** `deploy 0.1.881-p26cd-broken` backed up the database, started the release, and printed the services' state and logs; the backend log named `missing.pem`. The script returned to `0.1.880-p26cd-2`, reported that it was running again, and exited with code 1. The links were unchanged, and the log recorded the failed deployment and the successful automatic rollback.
    - **Manual rollback (D-03):** `rollback` took a `before-rollback-0.1.879-p26cd-1` backup, printed the forward-only migration note, started `0.1.879-p26cd-1` and passed the smoke check. The links were swapped, and the account from before the upgrade could still log in.
    - **Backup check (D-04):** `/opt/sharewise/backups` held three backups with mode `0600`. `verify-backup` restored the `before-0.1.880-p26cd-2` backup into the disposable container and reported its Flyway history.
    - **Live restore (runbook):** after a manual backup, a second account was registered. The runbook's restore commands then restored the backup, and `deploy 0.1.879-p26cd-1` started the current release again and logged a repair. The second account could no longer log in, and the first one still could.
    - **Scratch commit:** the broken release's commit `1b5c4a96` also contains documentation edits that were uncommitted in the shared checkout when it was created. They do not affect the release, whose failure comes only from the `deploy/compose.yaml` change, and the tag stays as it is.
- [x] Record each result. A rehearsal failure points to the repository tooling, the release or GitLab settings; report it with the script output, and do not change anything by hand inside the rehearsal host to work around it. Finish with `rehearsal.sh destroy`, and revoke the rehearsal token.

    **Evidence (December 6, 2026).** All results are recorded above. No change was made by hand inside the rehearsal host. The maintainer revoked the rehearsal token and removed the rehearsal host with `rehearsal.sh destroy`.

**Gate D:** R-01 to R-04 pass for one tooling revision, which then becomes the revision used on the VM.

**Gate D record (December 6, 2026).** R-01 to R-04 pass for the tooling revision `d4c47c02f6c6074aa4bf1243e079c7017778850f`, which is therefore the revision for the VM in Phases E and F. The rehearsal token is revoked.

## Phase E - Production host provisioning (maintainer, with agent support)

Every step on the VM runs in a shell opened from the team member's own machine with `ssh -J edudscloud_lab student@192.168.180.2`. The VM uses the rehearsed tooling revision `d4c47c02f6c6074aa4bf1243e079c7017778850f`. Later commits on the task branch change only documentation and the SSH template, which is used on members' machines, not on the VM.

The bootstrap starts no long-running service, so nothing listens on ports 80 and 443 until the first deployment in Phase F. Phase E therefore checks the closed ports and records the certificate fingerprint; Phase F repeats the port check with the stack running and trusts the certificate in the browser.

**Maintainer:**

- [x] Create the **production** project access token, with the same scopes and an expiry covering the course. Enter it only at interactive prompts on the VM: Git's password prompt for the tooling clone and the bootstrap's token prompt.

    **Evidence (December 7, 2026).** The maintainer created the token `sharewise-vm-production` with the Reporter role and the scopes `read_api`, `read_registry` and `read_repository`. It expires on February 28, 2027, and must be renewed before then if the installation is still needed.
- [x] Extend the root volume into the volume group's unallocated 15 GB (Q6) with `sudo lvextend --resizefs -l +100%FREE ubuntu-vg/ubuntu-lv`, and check the result with `df -h /`.

    **Evidence (December 7, 2026).** Before the change, the ext4 root filesystem had 15G with 6.8G free, and `ubuntu-vg` had 15.00g unallocated of its 30.00g. `lvextend` grew `ubuntu-vg/ubuntu-lv` from 3839 to 7679 extents and resized the filesystem online. Afterwards, `df -h /` shows 30G with 7.2G used and 21G free.
- [ ] Confirm that two team members can log in independently, each from their own machine through their own HsH account, with `ssh -J edudscloud_lab student@192.168.180.2`, and that each can use `sudo` (C-06).

    **Accepted deviation (December 7, 2026).** The maintainer dropped this check. The host tooling changes no accounts or SSH settings, and every member uses the same `student` account through the same path, so the check depends only on each member's own HsH account and key. It stays as a [follow-up in the backlog](../backlog.md#p26---production-packaging-deployment-and-cicd).
- [x] Clone the repository to `/opt/sharewise/tooling` at the rehearsed tooling revision.

    **Evidence (December 7, 2026).** `/opt/sharewise` was created with mode `0700`. The clone over HTTPS authenticated with the production token at Git's password prompt and received 17957 objects. `checkout --detach` and `rev-parse HEAD` show `d4c47c02f6c6074aa4bf1243e079c7017778850f`, the rehearsed tooling revision.
- [x] In the tooling checkout, run `sudo deploy/host/bootstrap-host.sh os`, then `sudo deploy/host/bootstrap-host.sh app --installation production --public-host sharewise.internal --bind-address 192.168.180.2`, and repeat both to confirm that nothing changes (C-01).

    **Evidence (December 7, 2026).** The tooling checkout's Git configuration holds only the plain `remote.origin.url` and no credential helper, so the token used for the clone is not stored.

    - **OS stage, first run:** all required tools and the unattended-upgrade settings were already present, so the stage installed and changed nothing. Its `unattended-upgrade` run found no pending updates, because the VM's daily timer had installed them at 06:11 that day, among them `openssl` and `git`. No reboot was required, so the check that `wg-quick@wg0` stays down after a restart (A.3) remains open.
    - **Application stage, first run:** it verified and stored the production token, wrote `config/production.env`, generated the database credentials and a 365-day certificate for `sharewise.internal`, and imported them into new `sharewise_*` volumes. It built both key-init images, generated the signing identities `iam-production-1` and `groups-production-1`, verified them with `require-existing`, and reported both keys provisioned.
    - **Second run of both stages (C-01):** the OS stage again changed nothing. The application stage asked for no token, verified the stored one, kept the identical configuration, preserved the credentials and the certificate, and found the asset files identical to the volumes' copies. It verified both signing keys without generating anything and created no volume. A list of SHA-256 hashes of every file under `config`, `credentials`, `assets` and `state`, together with the Docker volume names, was identical before and after this run, and both runs printed the same fingerprint.
- [x] From outside the VM, check ports 22, 80, 443, 8080 and 5432 of `192.168.180.2` from another machine in the eduDScloud network. Before the first deployment, only 22 answers (C-04, first half). On docker-02, a TCP connection attempt per port needs neither `nc` nor a login on the VM; port 22 serves as the control that the check works:

    ```bash
    for p in 22 80 443 8080 5432; do
      if timeout 3 bash -c "</dev/tcp/192.168.180.2/$p" 2>/dev/null; then echo "$p open"; else echo "$p closed"; fi
    done
    ```

    **Evidence (December 7, 2026).** Port 22 is open; 80, 443, 8080 and 5432 are closed. The check ran on docker-02 (`192.168.180.3`). A probe through the SOCKS proxy with Windows `curl.exe` and a `telnet://` URL did not return, presumably because curl's telnet mode waits for console input, and was abandoned.
- [x] Record the certificate fingerprint printed by the bootstrap, and compare it with `sudo openssl x509 -in /opt/sharewise/assets/tls/fullchain.pem -noout -fingerprint -sha256` (D6).

    **Evidence (December 7, 2026).** Both bootstrap runs and `openssl` on the host print the SHA-256 fingerprint `A9:F3:C2:24:63:07:84:E4:28:8B:08:C0:F6:86:18:5A:45:2D:B8:97:98:D7:33:75:E0:3B:27:81:C9:CC:B4:7C` for the certificate of `sharewise.internal`. Phase F compares the browser's view with it.

**Gate E:** C-01 and C-06 pass, the first half of C-04 passes, and the host configuration matches the rehearsed revision.

**Gate E record (December 7, 2026).** C-01 and the first half of C-04 pass, and the VM runs the rehearsed tooling revision `d4c47c02`. The maintainer accepted two open items and proceeds to Phase F:

- **C-06** is not yet verified: no second team member has logged in. Gate F must record it as passed or as an accepted deviation.
- **`wg0` after a restart** (A.3) is not yet confirmed, because the VM has not been restarted since the tunnel was disabled. If the tunnel came back, it would break name resolution again, and the bootstrap and `deploy` preflight would report a DNS failure. The reboot at the end of Phase F confirmed that the tunnel stays down.

## Phase F - Production deployment acceptance (maintainer)

- [x] Deploy the rehearsed preview release. Trust the certificate in the proxied browser after comparing its fingerprint with the one recorded in Phase E (D6), and open the front page and health endpoint through the SOCKS proxy (C-02, C-03).

    **Evidence (December 7, 2026).** The maintainer confirmed the results of the host-side steps; their outputs were not pasted.

    - **Deployment (C-02):** `deploy 0.1.879-p26cd-1 --preview` pulled both images by digest with the production token, built the auxiliary images, started the stack and passed the smoke check. `status` showed `0.1.879-p26cd-1` as current, with no previous release.
    - **Pull without credentials (C-02):** pulling the descriptor's backend reference failed both as `root` and as `student`, so neither account keeps registry credentials after the deployment.
    - **Health (C-03):** on the host, `curl --resolve sharewise.internal:443:192.168.180.2` against `/api/system/v1/health` returned `"status":"UP"`. From the maintainer's Windows machine, `curl.exe --socks5 localhost:1080` with the hosts entry returned `200` and `{"status":"UP"}` through the SOCKS proxy.
    - **Browser (C-03, D6):** Firefox Developer Edition loaded the page only after its proxy settings were corrected. Before that, it had connected directly instead of through the SOCKS proxy and reported "Verbindung fehlgeschlagen". The certificate's fingerprint matched the one recorded in Phase E. The front page and the health endpoint load at `https://sharewise.internal/`.
- [x] Repeat the Phase E port check with the stack running: only 22, 80 and 443 answer, and 8080 and 5432 do not (C-04).

    **Evidence (December 7, 2026).** With `0.1.879-p26cd-1` running, the same check as in Phase E reports 22, 80 and 443 open and 8080 and 5432 closed. `docker compose ps` agrees: only the frontend publishes ports, on `192.168.180.2:80` and `:443`.
- [x] Run the upgrade, automatic rollback, manual rollback and restore scenarios with the same releases as in Phase D (D-01 to D-04).

    **Evidence (December 7, 2026).** The operator name `sharewise.prod` appears in every log line below.

    - **Upgrade (D-01):** `deploy 0.1.880-p26cd-2 --preview` backed up the running database as `20261207T174317Z-0.1.879-p26cd-1-before-0.1.880-p26cd-2.dump` (mode `0600`, 54 KB). It recreated the backend and frontend, kept PostgreSQL running, and passed the smoke check. `status` shows `0.1.880-p26cd-2` as current and `0.1.879-p26cd-1` as previous. The two log lines record both deployments with their digests:

        | Time (UTC) | Version | Backend digest | Frontend digest | Previous | Result |
        | --- | --- | --- | --- | --- | --- |
        | 17:23:04 | `0.1.879-p26cd-1` | `sha256:04cc25e3…2613a271` | `sha256:6457a506…958c775d` | none | `succeeded` |
        | 17:43:43 | `0.1.880-p26cd-2` | `sha256:dbbe96ab…5a8b2c2f` | `sha256:d2fa56ac…f0d20537` | `0.1.879-p26cd-1` | `succeeded` |

        Both releases come from commit `d4c47c02`, but separate pipelines built them, so their digests differ. The acceptance account from D-05 could still log in after the upgrade and after D-02.
    - **Broken release (D-02):** `deploy 0.1.881-p26cd-broken --preview` backed up the database of `0.1.880-p26cd-2`, started the broken release, and printed the services' state and logs. The backend log named `missing.pem`. The script started `0.1.880-p26cd-2` again, reported that it passed the smoke check, and exited with code 1. The links were unchanged, and the log recorded the failed deployment and the successful `automatic-rollback`.
    - **Hang with piped output:** a first D-02 attempt, run as `sudo deploy.sh … 2>&1 | tee <file>`, stopped at "Backing up the database". `ps` showed both `docker compose exec -T postgres pg_dump` processes in state `T` (stopped), and PostgreSQL had no `pg_dump` session. With the output piped, `sudo` runs the command on a pseudo-terminal of its own (the `sudo` process is a session leader in `ps`), and `docker compose exec` reads standard input, which was still the terminal. That read presumably stops the process. Killing the two Compose processes made the script take its backup-failure path. It removed the empty partial file, reported that nothing was changed and exited, and `0.1.880-p26cd-2` kept running. The same command with `</dev/null` completed as described above. Running `deploy.sh` directly in the terminal, as in D-01, is not affected. Phase G decides between a runbook note and redirecting standard input in the script's `exec` calls; the script change requires a new rehearsal.
    - **Manual rollback (D-03):** `rollback` took the backup `20261207T180311Z-0.1.880-p26cd-2-before-rollback-0.1.879-p26cd-1.dump`, started `0.1.879-p26cd-1` with its original digests (`sha256:04cc25e3…` and `sha256:6457a506…`) and passed the smoke check. PostgreSQL kept running throughout. `status` shows `0.1.879-p26cd-1` as current and `0.1.880-p26cd-2` as previous. The log holds five entries: both deployments, the failed `0.1.881-p26cd-broken`, its `automatic-rollback` to `0.1.880-p26cd-2`, and the `rollback` to `0.1.879-p26cd-1`, all with the operator `sharewise.prod`. The three backups have mode `0600`. The acceptance account, created before the upgrade, could still log in.
    - **Backup check (D-04):** `verify-backup` pulled `postgres:18-trixie` from Docker Hub and restored the `before-0.1.880-p26cd-2` backup into the disposable container `sharewise-restore-check-74752`. It reported 16 Flyway migrations. Afterwards, no restore container remained; the only container besides ShareWise's is `optimistic_pascal`, which exited seven weeks earlier and predates the installation (A.2). Likewise, the only volume outside the `sharewise_*` volumes is an anonymous one created in October, the empty volume found in A.2.
    - **Live restore (runbook):** `backup` wrote `20261207T181012Z-0.1.879-p26cd-1-manual.dump`, and a second account, `restore-test`, was registered afterwards. In a root shell, the runbook's procedure verified the backup (16 migrations), stopped the frontend and backend, and restored the backup with `pg_restore --clean --create`. `deploy 0.1.879-p26cd-1 --preview` then found the backend stopped, started the release again and logged a `repair` as `succeeded`. `restore-test` could no longer log in, and the acceptance account still could. The procedure had been pasted as one block. After `exit`, the remaining lines ran again as `student` and failed without effect (`Permission denied` on `/opt/sharewise`), and the final `exit` closed the SSH session. The runbook does not yet warn against pasting a `sudo -i` block; Phase G treats this together with the piped-output hang.
- [x] Register and log in with a team acceptance account in the browser (D-05).

    **Evidence (December 7, 2026).** On `0.1.879-p26cd-1`, the maintainer registered a team acceptance account in Firefox, logged out and logged in again.
- [x] Inspect the repository, `.env`, script output and deployment log for secrets (C-05).

    **Evidence (December 7, 2026).**

    - **Repository:** no `.env`, key, token or secret file is tracked. Across the entire Git history of all branches, the only strings shaped like GitLab tokens are the three test fixtures `glpat-TESTtokenAAAA…`, `glpat-TESTtokenBBBB…` and `glpat-WRONGtoken…`. The only `PRIVATE KEY` markers are in test assertions, a test placeholder and the marker check in `init-jwt-keys.sh`. The same holds for the deployed release commits `d4c47c02` and `1b5c4a96`.
    - **Host:** a temporary root script used the installation's own secrets as fixed search patterns: the token and the three database passwords. It printed only counts and file names. No file under `/opt/sharewise` outside `credentials/` and `assets/` contains one of them, and neither do the shell histories of `root` and `student`, root's Git configuration or either Docker client configuration. The container configurations, image configurations, image histories, service logs and the deployment log contain no line with one of them. Root's Docker configuration holds no registry login, and `student` has none.
    - **Private keys:** outside `assets/`, the only files with a private-key marker are the three repository files named above, in each exported release tree.
    - **Release `.env`:** it holds only the host configuration (`COMPOSE_PROJECT_NAME`, the public host, binds and ports, the key modes, key IDs, issuer and audience) and the two image references.
    - **Script output:** none of the deployment, rollback, backup or restore output passed on during Phase F contained a secret.
- [ ] After merge, deploy the first stable `main` release to confirm the production path.

**Gate F:** All C and D cases pass on the VM, or a deviation is recorded and accepted.

**Phase F record (December 7, 2026).** On the VM, C-01 to C-05 and D-01 to D-05 pass with the rehearsed tooling revision `d4c47c02` and the releases from Phase D. C-06 is an accepted deviation (Phase E) and a backlog follow-up, and the first stable `main` release follows the merge. Further results:

- **Two operator findings** go to Phase G: `deploy.sh` hangs when its output is piped through `sudo`, and the remaining lines of a pasted `sudo -i` block run again as `student`. Both arise because `docker compose exec` reads the terminal. The maintainer chose runbook notes for this task; redirecting standard input in the script's `exec` calls, which requires a new rehearsal, is a backlog follow-up.
- **Reboot:** after `sudo reboot`, Docker started PostgreSQL, the backend and the frontend again through their `unless-stopped` restart policies, and all three became healthy without operator action. The `wg0` tunnel stayed down (A.3).
- **The `0.1.881-p26cd-broken` release directory** remains under `releases/`, because only a successful deployment removes releases that neither link uses. The next successful deployment removes it.

## Phase G - Documentation, review and merge

- [ ] **Agent:** reconcile the [deployment README](../../../../deploy/README.md), [production Compose guide](../../../development/production-compose.md) and affected architecture and stack documents. The README currently describes the stack as local-only and defers host provisioning and rollout to P2.6c/d.
- [ ] **Maintainer:** obtain the independent review, authorize the merge, and mark P2.6c/P2.6d complete in the backlog.

**Phase G documentation record (December 7, 2026), awaiting the maintainer's review.**

- The [deployment README](../../../../deploy/README.md) covers the local installation and points to the host runbook for the production host, and its key-provisioning guidance names the host bootstrap.
- The [production Compose guide](../../../development/production-compose.md), the [architecture](../../../architecture.md) and the [stack overview](../../../stack/overview.md) describe the production host as implemented.
- The [CI guide](../../../development/tests.md#ci-and-diagnostics) and the [P2.6a/b plan](../p2.6-production-packaging/plan.md#final-evidence-and-outstanding-acceptance) record the digest-pull evidence; `latest` promotion stays unverified.
- The [runbook](../../../../deploy/host/README.md) gains the two operator findings from Phase F: run `deploy.sh` without a pipe or with `</dev/null`, and enter the restore commands one at a time. It also covers the check after a reboot and two troubleshooting rows, for the stopped backup and for a browser that bypasses the proxy.

All relative links and anchors in the changed documents resolve, and `git diff --check` passes. No script changed, so the tooling revision on the VM stays `d4c47c02`.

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
