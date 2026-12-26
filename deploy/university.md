# University host access

This is the access and frozen-host operations guide for the eduDScloud VM. Native K3s cutover is a separate rollout task. The current Compose installation on `docker-01` is frozen playground data: do not provision a new Compose stack, deploy a new release, or mutate the host without an explicit rollout authorization.

Last-known VM details below are pending R1 preflight. For exceptional recovery of the frozen installation, the historical Compose runbook is `deploy/host/README.md` at git revision `0010a1ef`.

## Access

Copy the two hop entries of [`ssh-config.example`](ssh-config.example) into `~/.ssh/config`, with your HsH user name and key. The VM is always reached with a jump through the lab hop:

```bash
ssh -J edudscloud_lab student@192.168.180.2
```

`ssh edudscloud_lab` in its own terminal opens a SOCKS5 proxy on `localhost:1080` and no shell. Add `192.168.180.2 sharewise.internal` to your hosts file. In Firefox, use a manual SOCKS v5 proxy on that port and clear **Proxy DNS when using SOCKS v5**. Open `https://sharewise.internal/`. Nginx refuses connections that use the IP address.

Before trusting the browser certificate, compare its SHA-256 fingerprint with the host file:

```bash
sudo openssl x509 -in /opt/sharewise/assets/tls/fullchain.pem -noout -fingerprint -sha256
```

## Frozen Compose installation

The last-known layout is `/opt/sharewise` (`root`, mode `0700`). Useful paths:

| Path | Contents |
| --- | --- |
| `current`, `previous` | Links to the running release and the one before it |
| `releases/<version>/` | Descriptor and generated Compose directory for that release |
| `assets/` | Database passwords and the self-signed certificate |
| `state/deployments.log` | UTC time, operator, action, version, digests and result |
| `backups/` | `pg_dump` custom-format files; the five most recent are kept |

As `root` in `/opt/sharewise/current/deploy`, `docker compose ps` and `docker compose logs` inspect the running stack. Restart existing services only when separately authorized. Do not run retired in-tree `deploy.sh` or `bootstrap-host.sh` from a current checkout.

`curl -sk --socks5 localhost:1080 https://sharewise.internal/api/system/v1/health` tests the path outside the browser.
