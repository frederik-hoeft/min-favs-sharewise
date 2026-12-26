# Operating the ShareWise host

This runbook is the operator's guide to the ShareWise installation on the eduDScloud VM `docker-01` and to its local rehearsal. It covers access, the one-time host preparation, deployments, rollbacks, backups and the manual procedures that the tooling deliberately leaves to a person. The [university Compose stack](../../docs/development/production-compose.md) describes that topology. The [deployment README](../README.md) is the local k3d developer runbook and the shared credential PEM contract.

Two scripts from a checkout of this repository operate the host. [`bootstrap-host.sh`](bootstrap-host.sh) prepares it once and verifies that preparation on every later run. [`deploy.sh`](../scripts/deploy.sh) deploys a release that CI has published, rolls back to the previous release, and takes and checks backups. Both run as `root` through `sudo`. All team members share the VM's `student` account, so a lock admits only one bootstrap or deployment at a time, and every deployment records the operator's name in a log.

## How the host is organized

Everything ShareWise keeps on a host lives under `/opt/sharewise`, which belongs to `root` with mode `0700`:

| Path | Contents |
| --- | --- |
| `tooling/` | The checkout of this repository that provides the scripts. Deployments never update it. |
| `config/production.env` | The host configuration rendered by the bootstrap: Compose project, hostname, bind address, ports, issuers and credential-file settings. It holds no secrets. |
| `credentials/gitlab-token` | The installation's GitLab project access token, mode `0600` |
| `assets/` | The generated database passwords and the self-signed certificate, the only copies outside Docker's volumes |
| `repo.git/` | A Git cache of the fetched release commits |
| `releases/<version>/` | One directory per release: its validated descriptor `release.json` and its `deploy/` directory with a generated `.env` |
| `current`, `previous` | Links to the running release and to the one before it |
| `state/` | The lock, the deployment log `deployments.log` and the key-provisioning marker |
| `backups/` | Database backups, the five most recent kept |

A **release** is what one CI pipeline published: a backend and a frontend image, pinned by digest, and the commit they were built from. The pipeline's `release-images` job describes it in a `release.json` artifact. `deploy.sh` reads that descriptor through the GitLab API, and accepts it only when its version, pipeline, commit and image references are consistent and point to this project's registry. After pulling the images, it checks that their labels name the same version and commit. The release's own `deploy/` directory, exported from that commit, supplies the Compose file. The script writes the release's `.env` from the host configuration and the two digests, so plain `docker compose` commands in `/opt/sharewise/current/deploy` run exactly the deployed images. Never edit that file.

All releases use the same Compose project, so the database, TLS certificate and Credential Signing CA and leaf files live in named volumes that persist across same-format releases. The token reaches `curl`, `git` and `docker login` only on standard input or through a credential helper. It never appears in command arguments, output or the log.

## Access

### Shell on the VM

Copy the two hop entries of [`ssh-config.example`](ssh-config.example) into `~/.ssh/config` on your machine, with your own HsH user name and key. The VM itself is always reached with a jump through the lab hop, never through a configuration entry of its own:

```bash
ssh -J edudscloud_lab student@192.168.180.2
```

This opens a shell as `student` on the VM through both hops. The examples below assume this shell; `sudo` asks for the `student` password.

### Browser

The VM has only a private address, `192.168.180.2`, and serves ShareWise under the hostname `sharewise.internal`. Nginx refuses connections that do not name this host, so `https://192.168.180.2/` fails by design. Your browser therefore needs two things: a route into the eduDScloud network and a local mapping of the name.

1. Open the SOCKS proxy with `ssh edudscloud_lab` in its own terminal and keep it open. It forwards `localhost:1080` into the network and opens no shell.
2. Add the line `192.168.180.2 sharewise.internal` to your hosts file (`C:\Windows\System32\drivers\etc\hosts` on Windows, `/etc/hosts` elsewhere). This needs administrator rights.
3. In Firefox, open **Settings → Network Settings**, choose **Manual proxy configuration**, set **SOCKS Host** `localhost`, port `1080`, **SOCKS v5**, and **clear Proxy DNS when using SOCKS v5**. The browser must resolve the name itself, because the proxy cannot.
4. Open `https://sharewise.internal/` and trust the certificate as described in [certificate trust](#certificate-trust).

Chrome works with `socks4://localhost:1080`, which also resolves names locally. Without administrator rights, a separate Chrome instance can map the name itself: `chrome --user-data-dir=<new directory> --proxy-server="socks5://localhost:1080" --host-resolver-rules="MAP sharewise.internal 192.168.180.2"`. The team has verified only the Firefox setup.

### Certificate trust

The bootstrap generates a self-signed certificate for the configured hostname, valid for 365 days, and prints its SHA-256 fingerprint. Before you accept the certificate in the browser, compare that fingerprint with the one the browser shows under **Advanced → View Certificate**. The fingerprint can be printed again on the host at any time:

```bash
sudo openssl x509 -in /opt/sharewise/assets/tls/fullchain.pem -noout -fingerprint -sha256
```

## Preparing a host

A host is prepared once. Every step can be repeated: the bootstrap then verifies the existing state and reports, instead of replacing anything.

### The GitLab token

Each installation has its own project access token: one for the VM and one for each rehearsal. Create it in GitLab under **Settings → Access tokens** of `min-favs/sharewise` with the **Reporter** role and the scopes `read_api`, `read_registry` and `read_repository`. Give the VM's token an expiry that covers the course, and a rehearsal token a short one. Keep the token in your password manager. Enter it only at the two prompts below, and never put it into a command line, a file, a chat or an issue.

### The tooling checkout

Create the host directory and clone the repository into it. Git asks for a user name, for which any non-empty value works, and for a password, which is the token:

```bash
sudo install -d -m 0700 /opt/sharewise
sudo git clone https://gitlab.gwdg.de/min-favs/sharewise.git /opt/sharewise/tooling
sudo git -C /opt/sharewise/tooling checkout --detach <tooling-revision>
```

Use the tooling revision that passed the most recent rehearsal. Git does not keep the token, because `root` has no credential helper configured; leave it that way. The checkout changes only when a newer tooling revision has passed a rehearsal: fetch that commit the same way and check it out.

### The bootstrap

On the VM, the **OS stage** installs the few packages the tooling needs (`git`, `curl`, `openssl`, `python3`) and enables Ubuntu's unattended security upgrades. It creates no accounts and changes neither SSH, the firewall nor the network.

```bash
sudo /opt/sharewise/tooling/deploy/host/bootstrap-host.sh os
```

The **application stage** prepares ShareWise itself:

```bash
sudo /opt/sharewise/tooling/deploy/host/bootstrap-host.sh app \
    --installation production --public-host sharewise.internal --bind-address 192.168.180.2
```

It checks Docker, the free space and the connection to GitLab, then asks for the token, verifies it against the API and the registry, and stores it. It renders the host configuration, generates the database passwords and the certificate, imports them into Docker volumes, and provisions the Credential Signing CA plus IAM and Group signing leaves. Finally it prints the certificate fingerprint, the hosts-file line for team members and the deployment command.

The CA and leaves are generated only by the first successful run. After that, the bootstrap and every deployment require them to exist, so a lost credential volume stops the installation instead of silently creating a different identity. Losing a signing private key stops new issuance with that key; losing the CA private key stops new certificates under that CA. Already issued JWTs remain verifiable until expiry while the public CA stays trusted. PostgreSQL session rows survive; users sign in again after replacement trust is in place. The configuration is equally fixed: a later run with a different hostname, address or ports is refused and lists the differing settings (see [changing the host configuration](#changing-the-host-configuration)).

Never delete or edit `/opt/sharewise/assets`. Every bootstrap run compares its files with the copies in Docker's volumes, and refuses to continue when they differ. The installation keeps no other copy of these secrets; if the files are damaged, [copy them back from the volumes](#recovering-the-credential-files).

## Deploying a release

Every pipeline that publishes images defines a release version from its pipeline IID, the project's own pipeline counter. The number GitLab shows as `#<number>` on a pipeline page is the instance-wide pipeline ID instead, so read the version from the pipeline's `release-images` job: its log prints `Verified complete image pair: <version>`, and its `image-release/release.json` artifact holds it in the `version` field.

- `0.1.<IID>` is a release from `main`.
- `0.1.<IID>-<slug>` is a **preview** release from the protected tag `dev-<slug>`. Deploying it requires `--preview`, so that a preview is never deployed by mistake.

Deploy a release with your name as the operator; without `--operator`, the script asks for it:

```bash
sudo /opt/sharewise/tooling/deploy/scripts/deploy.sh deploy 0.1.859 --operator "Dana"
sudo /opt/sharewise/tooling/deploy/scripts/deploy.sh deploy 0.1.873-p26cd-1 --preview --operator "Dana"
```

Run `deploy.sh` directly in the terminal. Its `docker compose exec` calls read standard input, and under `sudo` with piped output, that read stops the script at the backup without a message. To keep a copy of the output, give the script `/dev/null` as standard input; `--operator` is then required, because the script cannot ask for a name:

```bash
sudo /opt/sharewise/tooling/deploy/scripts/deploy.sh deploy 0.1.859 --operator "Dana" </dev/null 2>&1 | tee ~/deploy.txt
```

A deployment runs in two parts. **The first part changes nothing that is running**, so any failure there leaves the current release untouched. It resolves and validates the descriptor, fetches the release's commit and exports its `deploy/` directory, checks the resulting Compose configuration, pulls both images by digest, builds the auxiliary PostgreSQL and key-initialization images, and backs up the running database.

**The second part switches the stack** with `docker compose up --wait` and then runs the smoke check: from inside the backend container, the health endpoint must report `UP` through Nginx, and the front page must load, both under the configured hostname. On success, `current` points to the new release and `previous` to the old one; releases and images that neither link uses are removed. On failure, the script prints the services' state and their last 100 log lines, starts the previous release again, checks it, and exits with an error. The log records both outcomes.

Deploying the version that is already current is safe: if it passes the smoke check, the run is logged as a no-op; otherwise the script starts it again and logs a repair. This is also the check after a reboot of the VM: Docker starts PostgreSQL, the backend and the frontend again by their restart policies, and the backend may restart a few times until the database is ready.

`status` shows the current and previous releases, the running services and the last five log entries:

```bash
sudo /opt/sharewise/tooling/deploy/scripts/deploy.sh status
```

Each line of `/opt/sharewise/state/deployments.log` is tab-separated: UTC time, operator, action, version, backend digest, frontend digest, previous version and result.

## Rolling back

`rollback` returns to the previous release, with a backup first, and swaps the two links:

```bash
sudo /opt/sharewise/tooling/deploy/scripts/deploy.sh rollback --operator "Dana"
```

This ordinary rollback is same-format: both releases must consume the current Credential Signing CA and leaf PEM files (`ca.pem`, `leaf.pem`, `active.pem`). Database migrations run forward only. If the newer release migrated the schema in a way the older release cannot read, the older release fails its smoke check, and the script starts the newer one again. The data is then intact, and the way back to the older release is to [restore](#restoring-a-backup-into-the-live-database) the backup taken before the newer release was deployed.

The university Compose installation is playground data. K3s is the replacement platform for this host. There is no in-place conversion from earlier raw-key volumes to PKIX PEM, and `rollback` cannot start a pre-PKIX release against PKIX volumes. Signing keys, certificates and outstanding JWTs need not survive that replacement; users sign in again. Playground database contents may move with an optional dump and restore.

## Backups

Every deployment and rollback backs up the running database before it switches, and aborts if the backup fails. A manual backup works the same way:

```bash
sudo /opt/sharewise/tooling/deploy/scripts/deploy.sh backup --operator "Dana"
```

Backups are `pg_dump` files in custom format in `/opt/sharewise/backups`, named `<UTC time>-<version>-<label>.dump`, where the version is the release that was running and the label says why the backup was taken (`before-<version>`, `before-rollback-<version>` or `manual`). Only the five most recent are kept. Copy a backup elsewhere before a risky change if it must outlive five more deployments.

`verify-backup` restores a backup into a disposable PostgreSQL container without network access, checks the migration history, and removes the container with its data. The live database is not touched:

```bash
sudo /opt/sharewise/tooling/deploy/scripts/deploy.sh verify-backup /opt/sharewise/backups/<file>.dump
```

## Restoring a backup into the live database

A restore replaces the entire live database with the backup's content, so everything written since the backup is lost. Use it when neither release can run on the current data, typically after a migration that the older release cannot read and a newer release that cannot be fixed quickly. Agree on it with the team first.

A backup's file name carries the release whose data it holds, and the restore runs under that release. Work in a root shell, so that the shell can read the backup directory, and enter the commands one at a time. Pasted as one block, the lines after `exit` run a second time in the `student` shell, where they fail with `Permission denied`.

```bash
sudo -i
cd /opt/sharewise/tooling/deploy/scripts
./deploy.sh status                       # which release is current?
./deploy.sh verify-backup /opt/sharewise/backups/<file>.dump
```

If `current` is another release, use `/opt/sharewise/releases/<version>/deploy` of the backup's release in place of `/opt/sharewise/current/deploy` below; if that directory no longer exists, deploy the release first and expect its smoke check to fail. Then stop the services that use the database, keep PostgreSQL running, and restore. `--clean --create` drops the database and creates it again from the backup, with its grants:

```bash
cd /opt/sharewise/current/deploy
docker compose stop frontend backend
docker compose up -d --no-build --wait postgres
docker compose exec -T postgres pg_restore -U postgres --clean --create --exit-on-error -d postgres \
    < /opt/sharewise/backups/<file>.dump
```

Then start the backup's release through the deployment script. It runs the smoke check and logs the result: a repair if the release is current, otherwise a deployment that switches the links to it.

```bash
/opt/sharewise/tooling/deploy/scripts/deploy.sh deploy <version> [--preview] --operator "Dana"
exit
```

## Maintenance

### Renewing the token

When the token expires or is revoked, GitLab rejects it, and the scripts say so. Create a new token as in [the GitLab token](#the-gitlab-token), then rerun the application stage with exactly the arguments of the original bootstrap and `--replace-token`. It verifies the new token before it replaces the stored one:

```bash
sudo /opt/sharewise/tooling/deploy/host/bootstrap-host.sh app \
    --installation production --public-host sharewise.internal --bind-address 192.168.180.2 --replace-token
```

Revoke the old token in GitLab afterwards.

### Replacing the certificate

`deploy.sh` warns when the certificate expires within 30 days, and the bootstrap refuses an expired certificate. Replacing it means a short outage and a new fingerprint that every team member must trust again:

```bash
sudo -i
cd /opt/sharewise/current/deploy
docker compose down                      # keeps all volumes
docker volume rm sharewise_tls_certs
mv /opt/sharewise/assets/tls /opt/sharewise/assets/tls.replaced-$(date -u +%Y%m%d)
/opt/sharewise/tooling/deploy/host/bootstrap-host.sh app \
    --installation production --public-host sharewise.internal --bind-address 192.168.180.2
/opt/sharewise/tooling/deploy/scripts/deploy.sh deploy <current version> [--preview] --operator "Dana"
exit
```

The bootstrap generates and imports a new certificate and prints its fingerprint; the database passwords stay unchanged. The deployment of the current version starts the stack again as a repair. Delete the old certificate directory once the new one works.

### Recovering the credential files

The files in `/opt/sharewise/assets` must match what the Docker volumes hold. When some files are missing, the bootstrap reports partial credentials or TLS material. When the directory is missing entirely, the bootstrap generates new files, and the import then refuses them with `Existing deployment asset differs; refusing implicit rotation`. In both cases the volumes still hold the valid values, and the files can be copied back from them. Work in a root shell, and set `project` to the Compose project of the installation, `sharewise` on the VM or `sharewise-rehearsal` in the rehearsal:

```bash
sudo -i
project=sharewise
assets=/opt/sharewise/assets
docker volume inspect "${project}_postgres_secrets" "${project}_tls_certs" >/dev/null
```

If `docker volume inspect` reports a missing volume, stop: the installation's credentials are lost, and copying would create empty volumes. Otherwise, copy the five files and set their modes:

```bash
umask 077
mkdir -p "$assets/secrets" "$assets/tls"
for name in postgres_admin_password sharewise.database.app-password sharewise.database.migrator-password; do
    docker run --rm --network none -v "${project}_postgres_secrets:/from:ro" alpine:3.24 cat "/from/$name" > "$assets/secrets/$name"
done
for name in fullchain.pem privkey.pem; do
    docker run --rm --network none -v "${project}_tls_certs:/from:ro" alpine:3.24 cat "/from/$name" > "$assets/tls/$name"
done
chmod 0600 "$assets"/secrets/* "$assets/tls/privkey.pem"
chmod 0644 "$assets/tls/fullchain.pem"
exit
```

Then rerun the application stage with the installation's usual arguments. Its import finds identical files and completes.

### Changing the host configuration

The hostname, bind address and ports are part of the installation: the certificate, the token issuers, the browser's origin and the team's hosts entries all depend on them, so the bootstrap refuses to change them implicitly. To change them deliberately:

1. Take a [backup](#backups) and agree on a time with the team; existing sessions end, because the issuer changes with the hostname or port.
2. In a root shell, stop the stack with `docker compose down` in `/opt/sharewise/current/deploy`, and move `/opt/sharewise/config/production.env` aside.
3. If the hostname changes, also remove the certificate volume and move the certificate aside, as in [replacing the certificate](#replacing-the-certificate).
4. Run the application stage with the new arguments, then deploy the current version as a repair, as above.

The installation kind cannot change: `--installation` selects the Compose project, so another value would start an empty installation beside the existing data.

## Rehearsing on your own machine

The rehearsal runs this runbook against the real GitLab project on a disposable host before anything changes on the VM. [`rehearsal.sh`](../rehearsal/rehearsal.sh) starts a privileged `ubuntu:26.04` container with its own Docker Engine at the VM's Docker and Compose versions. The container starts empty: no images, no registry credentials, no workspace mount and no access to your machine's Docker. It publishes only `127.0.0.1:9080` and `127.0.0.1:9443`. Because it is privileged, run it only on your own machine, never on shared runners or the VM.

```bash
deploy/rehearsal/rehearsal.sh start      # builds the image and starts the host
deploy/rehearsal/rehearsal.sh shell      # a root shell inside it
deploy/rehearsal/rehearsal.sh destroy    # removes it with all its data, after confirmation
```

`start` refuses when a rehearsal host already exists, so every rehearsal begins from nothing; finish an old one with `destroy`. Inside the shell, follow [preparing a host](#preparing-a-host) with a rehearsal token, skip the OS stage, and run the application stage with the rehearsal installation:

```bash
sudo /opt/sharewise/tooling/deploy/host/bootstrap-host.sh app \
    --installation rehearsal --public-host sharewise-rehearsal.internal \
    --bind-address 0.0.0.0 --http-port 9080 --https-port 9443
```

The deployment commands are the same as on the VM. In your browser, without a proxy, add the hosts entry `127.0.0.1 sharewise-rehearsal.internal` and open `https://sharewise-rehearsal.internal:9443/`.

The rehearsal also runs the automated API probe, which registers accounts, exercises sessions, profiles and groups through Nginx, and writes test rows directly into the database. It therefore refuses every Compose project except the disposable acceptance projects and `sharewise-rehearsal`, and must never run on the VM. Run it from the current release:

```bash
cd /opt/sharewise/current/deploy
COMPOSE_PROJECT_NAME=sharewise-rehearsal COMPOSE_FILE=compose.yaml python3 scripts/api-http-smoke.py \
    --host sharewise-rehearsal.internal --port 9443 \
    --issuer https://sharewise-rehearsal.internal:9443 --audience sw-api-v1
```

A rehearsal failure points to the tooling, the release or the GitLab settings. Report it with the script's output, and do not fix anything by hand inside the rehearsal host, because the VM would not have that fix. When you are done, run `destroy` and revoke the rehearsal token.

### A deliberately broken release

The rollback scenarios need a release that fails at startup. Create it on a scratch branch from the tooling revision, and never merge that branch:

1. In `deploy/compose.yaml`, change the backend setting `SHAREWISE_IAM_AUTH_TRUST_ANCHOR_FILE: /run/iam/public/ca.pem` to `/run/iam/public/missing.pem`.
2. Commit the change, tag the commit `dev-p26cd-broken`, and push only the tag: `git push origin dev-p26cd-broken`.
3. Wait for the tag pipeline to publish the release, then deploy `0.1.<IID>-p26cd-broken` with `--preview`.

The generated `.env` cannot override this literal path. The backend loads its keys when it starts, so it never becomes healthy, and the deployment takes the automatic-rollback path.

## Troubleshooting

The rehearsal and the VM run the same tooling against the same releases. When a step fails on the VM but passed in the rehearsal, look first at what only the VM has: its network, its token, its resources and manual changes. The [task plan](../../docs/internal/tasks/p2.6cd-deployment/plan.md#localizing-vm-failures-with-the-rehearsal) attributes each failing step this way.

| Message or symptom | Cause and action |
| --- | --- |
| `cannot resolve gitlab.gwdg.de: the host's DNS does not answer` | Run `resolvectl status`. A link whose DNS domain is `~.` captures every lookup; on the VM, this was the WireGuard interface `wg0`, which the team disabled with `systemctl disable --now wg-quick@wg0`. If it is active again, ask the team before changing course infrastructure. `resolvectl query -i ens19 gitlab.gwdg.de` checks the gateway's DNS on its own. |
| `no HTTPS connection to …`, `no connection to …` | The host has no route or is blocked. Check `curl -sI https://gitlab.gwdg.de/` on the host. |
| `another bootstrap or deployment is running` | Someone else holds the lock; wait and ask the team. The lock ends with the process that holds it, so a stale lock is impossible. |
| `GitLab rejected the token`, `the registry … rejected the token` | The token is invalid, expired or revoked: [renew it](#renewing-the-token). |
| `the token lacks the read_api scope`, `… needs the read_registry scope`, `… read_repository scope`, `… needs the Reporter role` | Create a token with the role and all three scopes, and rerun with `--replace-token`. |
| `no successful pipeline … on main`, `… pass --preview` | The version does not exist on that ref, or the release kind and `--preview` do not match. Check the pipeline IID and the tag. |
| `missing or expired` descriptor, `cannot pull the … image` | The pipeline's artifact expired, or the registry no longer holds the image. Check the project's registry cleanup policy, and deploy a newer release. |
| `the database of … is not running, so it cannot be backed up` | Start it with `docker compose up -d` in `/opt/sharewise/current/deploy` as `root`, then repeat the command. |
| `the current release directory … is missing` | Someone removed it by hand. Deploy the current version again, or restore the directory from a copy. |
| `the signing keys are not provisioned`, `missing …/production.env` | Run the bootstrap application stage. |
| A signing-key or CA error in the bootstrap after the first run | A credential volume was lost. Do not delete the provisioning marker. Replacing the public CA withdraws verification after restart; replacing only a signing leaf stops new issuance with that key. Ask the team. |
| `Partial database credentials …`, `Partial TLS material …`, `Existing deployment asset differs; refusing implicit rotation` | The files in `/opt/sharewise/assets` no longer match the volumes: [recover them](#recovering-the-credential-files). |
| `the existing host configuration … differs in:` | See [changing the host configuration](#changing-the-host-configuration). |
| `TLS certificate … has expired`, or the expiry warning | See [replacing the certificate](#replacing-the-certificate). |
| `deploy.sh` stops at `Backing up the database` and prints nothing more | Its output is piped, and `docker compose exec` was stopped reading the terminal; `ps -eo pid,stat,args --forest` shows it in state `T`. Nothing has changed yet. Kill the two `docker compose exec` processes by their PIDs, and the script ends with `the database backup failed; nothing was changed`. Rerun it without the pipe, or with `</dev/null`. |
| The smoke check fails after a switch | The script printed the services' state and logs, and returned to the previous release. A release that fails here also fails in the rehearsal; otherwise, check the VM's free memory and disk with `free -h` and `df -h /`. |
| The browser cannot connect, or reports a TLS error | Check that `ssh edudscloud_lab` is open, the hosts entry is present, **Proxy DNS when using SOCKS v5** is cleared, and you use `https://sharewise.internal/`, not the IP address. Firefox's "Unable to connect" ("Verbindung fehlgeschlagen") means it bypasses the proxy: select **Manual proxy configuration** again and check that no extension overrides it. `curl -sk --socks5 localhost:1080 https://sharewise.internal/api/system/v1/health` (`curl.exe` in PowerShell) tests the path outside the browser, with the same hosts entry. |
