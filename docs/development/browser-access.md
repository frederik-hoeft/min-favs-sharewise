# Browser access for local and staging clusters

This guide is the procedure for opening ShareWise and Grafana from a browser on the **Docker daemon host**. Cluster create, Flux, curl and Cloudflare dashboard configuration stay in the [deployment guide](../../deploy/README.md). Origins, cookies and TLS ownership are explained in the [deployment topology](../architecture/deployment.md).

Run the browser on the machine that published the k3d ports, not inside the Dev Container. Keep Host and SNI as the origin hostname. Developer and disposable origins include the published HTTPS port (`:28443`, `:28445`). Direct staging origins stay portless (`https://sharewise-staging.hoeft.foo/`); do not put `:28447` in that URL. Do not disable certificate verification.

## Origins

IAM cookies are host-only. Distinct hostnames have distinct cookie jars. Developer `:28443` and disposable `:28445` share the `localhost` jar, so each needs its own browser profile.

| Surface | URL | TLS | Grafana |
| --- | --- | --- | --- |
| Developer application | `https://localhost:28443/` | Self-signed certificate `deploy/.k3d/assets/tls/fullchain.pem` (OpenSSL marks it `CA:TRUE`) | `http://127.0.0.1:18183/` (Host `127.0.0.1`, HTTP, no Transport CA) |
| Disposable smoke | `https://localhost:28445/` | Same certificate as developer | Same Grafana origin as developer |
| Staging application, direct | `https://sharewise-staging.hoeft.foo/` | Transport CA `deploy/.k3d/staging/tls/ca.pem` | `https://sharewise-staging-grafana.hoeft.foo/login` on the same HTTPS listener |
| Staging, Cloudflare | Same Hosts via public DNS | Cloudflare's public certificate and Access | Separate Access application on the Grafana Host |

k3d publishes staging HTTPS as `127.0.0.1:28447` mapped to in-cluster 443. Direct staging URLs stay portless. Send TCP to host 443 after a local forward, or use Chromium `MAP host:443 127.0.0.1:28447`. HTTP `18182` redirects both staging Hosts to HTTPS on 443; open the `https://` URLs directly.

## Dedicated profiles

Start a **separate browser profile** for each origin you need isolated (developer vs disposable `localhost`, staging MAP vs public Cloudflare). Chromium flags apply only to a new process with its own user-data directory; they are ignored if you reuse an already-running Chrome or Brave window.

Chrome and Brave are Chromium. They share the same flags. Firefox has no `--host-resolver-rules`; it uses a **machine-wide** hosts file (every browser and profile on that host). Prefer Chromium MAP when you need direct staging and Cloudflare Access on the same machine. Windows commands below are Command Prompt; in PowerShell use `$env:LOCALAPPDATA` in place of `%LOCALAPPDATA%`.

Suggested profile directories:

| Browser | Linux | Windows |
| --- | --- | --- |
| Chrome | `$HOME/.config/sharewise/chrome-staging` | `%LOCALAPPDATA%\sharewise\chrome-staging` |
| Brave | `$HOME/.config/sharewise/brave-staging` | `%LOCALAPPDATA%\sharewise\brave-staging` |
| Firefox | `$HOME/.config/sharewise/firefox-staging` | `%LOCALAPPDATA%\sharewise\firefox-staging` |

Use a different directory for the developer `localhost` profile, for example `chrome-local`.

## Forward staging HTTPS to host 443

Required for **direct** staging (no Cloudflare) so the origin stays portless. Run the forward on the Docker daemon host, not in a Dev Container terminal. Leave it running until you finish with the browser.

Linux (`socat`):

```sh
sudo socat TCP-LISTEN:443,fork,reuseaddr,bind=127.0.0.1 TCP:127.0.0.1:28447
```

Windows (elevated Command Prompt). The IP Helper service must be running:

```text
netsh interface portproxy add v4tov4 listenaddress=127.0.0.1 listenport=443 connectaddress=127.0.0.1 connectport=28447
netsh interface portproxy show all
```

If add or listen fails, inspect `netsh interface ipv4 show excludedportrange protocol=tcp`. Hyper-V and Docker Desktop often reserve 443. When host 443 cannot listen, do not put `:28447` in the origin URL. Use Chromium `MAP host:443 127.0.0.1:28447` below, a Linux Docker-daemon host with `socat`, or curl `--connect-to` from the Dev Container. Firefox still needs a working host 443.

Remove the forward when done:

```text
netsh interface portproxy delete v4tov4 listenaddress=127.0.0.1 listenport=443
```

If ingress already listens on host 443, skip the forward. Native GitOps operators set `ingress_port` from the [bootstrap runbook](https://gitlab.gwdg.de/min-favs/infrastructure/-/blob/main/docs/gitops-bootstrap.md) and skip `socat` when that port is already 443.

## Chrome and Brave

Chromium `--host-resolver-rules` maps names before DNS, including public AAAA records. Prefer it over a hosts file.

Staging MAP (both application and Grafana Hosts). Mapping the name to `127.0.0.1` keeps port 443, so you still need the 443 forward. Mapping `host:443` to `127.0.0.1:28447` sends TCP to the published k3d port while the origin URL stays portless (same idea as curl `--connect-to`):

```text
MAP sharewise-staging.hoeft.foo 127.0.0.1,MAP sharewise-staging-grafana.hoeft.foo 127.0.0.1
```

```text
MAP sharewise-staging.hoeft.foo:443 127.0.0.1:28447,MAP sharewise-staging-grafana.hoeft.foo:443 127.0.0.1:28447
```

Linux:

```sh
google-chrome \
  --user-data-dir="${HOME}/.config/sharewise/chrome-staging" \
  --host-resolver-rules="MAP sharewise-staging.hoeft.foo 127.0.0.1,MAP sharewise-staging-grafana.hoeft.foo 127.0.0.1"
```

```sh
brave-browser \
  --user-data-dir="${HOME}/.config/sharewise/brave-staging" \
  --host-resolver-rules="MAP sharewise-staging.hoeft.foo 127.0.0.1,MAP sharewise-staging-grafana.hoeft.foo 127.0.0.1"
```

Windows (adjust the install path if needed). These lines remap HTTPS to published `28447` so host 443 does not need to listen:

```text
"C:\Program Files\Google\Chrome\Application\chrome.exe" --user-data-dir="%LOCALAPPDATA%\sharewise\chrome-staging" --host-resolver-rules="MAP sharewise-staging.hoeft.foo:443 127.0.0.1:28447,MAP sharewise-staging-grafana.hoeft.foo:443 127.0.0.1:28447"
```

```text
"C:\Program Files\BraveSoftware\Brave-Browser\Application\brave.exe" --user-data-dir="%LOCALAPPDATA%\sharewise\brave-staging" --host-resolver-rules="MAP sharewise-staging.hoeft.foo:443 127.0.0.1:28447,MAP sharewise-staging-grafana.hoeft.foo:443 127.0.0.1:28447"
```

Developer `localhost` does not need MAP. Start a dedicated profile without `--host-resolver-rules` and open `https://localhost:28443/` and `http://127.0.0.1:18183/`. Use a second profile for disposable `https://localhost:28445/`.

### Trust the certificate (Chromium)

In that profile, open `chrome://settings/certificates` (Brave: `brave://settings/certificates`), choose **Authorities**, import the PEM, and enable trust for identifying websites. The dedicated profile isolates browser state and host mapping, not certificate trust. On Linux, Chromium uses a shared per-user NSS certificate database. On Windows, import typically adds the CA to the Current User Trusted Root store, so other browsers for that user may trust it too. Firefox can also trust roots installed in the operating system.

| Cluster | File |
| --- | --- |
| Developer / disposable | `deploy/.k3d/assets/tls/fullchain.pem` (self-signed `localhost` certificate; OpenSSL `CA:TRUE`) |
| Staging direct | `deploy/.k3d/staging/tls/ca.pem` (cluster Transport CA). Native-tool operators export the same bytes from `configmap/transport-ca`. |

After replacing the Transport CA or regenerating the localhost certificate, import the new certificate and remove the obsolete one from every certificate store into which you imported it. Remove these development trust entries when permanently retiring the corresponding cluster or certificate. Match certificates by their fingerprints to avoid removing unrelated roots. Keep this MAP profile off the public Cloudflare hostnames; it never exercises Access.

## Firefox

Firefox has no host-resolver flag. For **direct staging**, add hosts entries on the Docker daemon host and turn **DNS over HTTPS** off in that profile (Settings → Privacy & Security → Enable DNS over HTTPS). Those two names then resolve to `127.0.0.1` for **every** process on the machine, including ordinary Chrome/Brave/Firefox profiles and host curl. Remove the lines and flush the DNS cache before any Cloudflare Access check. Do not add `::1` lines; these names can have public AAAA records. If IPv6 still wins, set `network.dns.ipv4OnlyDomains` in `about:config` to `sharewise-staging.hoeft.foo,sharewise-staging-grafana.hoeft.foo`.

Linux `/etc/hosts` and Windows `C:\Windows\System32\drivers\etc\hosts` (administrator):

```text
127.0.0.1 sharewise-staging.hoeft.foo sharewise-staging-grafana.hoeft.foo
```

Start a dedicated profile (`-no-remote` so an already-open Firefox is not reused):

```sh
firefox -no-remote -profile "${HOME}/.config/sharewise/firefox-staging"
```

```text
"C:\Program Files\Mozilla Firefox\firefox.exe" -no-remote -profile "%LOCALAPPDATA%\sharewise\firefox-staging"
```

### Trust the certificate (Firefox)

Settings → Privacy & Security → Certificates → **View Certificates** → **Authorities** → Import the same PEM as in the Chromium table, and trust it for identifying websites. Both the staging Transport CA and the developer `fullchain.pem` import as authorities (`CA:TRUE`). An explicit Firefox Authorities import adds trust to that profile's certificate store; Firefox may also trust roots from the operating system, independently of the profile. Apply the same certificate replacement and retirement cleanup described above.

Developer Grafana is HTTP on `127.0.0.1`; Firefox does not need a certificate for that origin.

## Developer cluster

After `./deploy/scripts/k3d.sh up`:

1. Open `https://localhost:28443/` in a dedicated profile that trusts `fullchain.pem`.
2. Open Grafana at `http://127.0.0.1:18183/` (Host `127.0.0.1`). There is no Grafana Host on the application origin. Print the admin login with `./deploy/scripts/k3d.sh grafana` (Secret `kube-prometheus-stack-grafana`).
3. Use a second profile for disposable smoke on `https://localhost:28445/`.

Folder **ShareWise** has Cluster and workload, GitOps and rollout, Application and ingress, and Database dashboards. Empty panels are missing scrape. Developer k3d has no Flux, so GitOps panels stay empty (not applicable).

## Staging without Cloudflare

After staging bootstrap and the independent origin waits in the [deployment guide](../../deploy/README.md#direct-access-and-local-trust):

1. Forward host 443 to `28447` as above.
2. Start Chrome or Brave with the staging MAP, or Firefox with the hosts file and DoH off.
3. Import `deploy/.k3d/staging/tls/ca.pem` (or the PEM exported from `configmap/transport-ca` when using the native GitOps runbook).
4. Open `https://sharewise-staging.hoeft.foo/` and `https://sharewise-staging-grafana.hoeft.foo/login`.

Anonymous Grafana access is off. Staging lists Discord alerting, so Grafana also needs Secret `monitoring/grafana-alerting`. Print the login (do not paste it into tickets or transcripts):

```sh
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n monitoring get secret grafana-admin \
  -o jsonpath='{.data.admin-user}' | base64 -d; echo
kubectl --kubeconfig deploy/.k3d/staging/kubeconfig \
  -n monitoring get secret grafana-admin \
  -o jsonpath='{.data.admin-password}' | base64 -d; echo
```

## Staging with Cloudflare

When the cloudflared Component is uncommented and the dashboard hostnames are live, use an **ordinary** browser profile with public DNS. Cloudflare presents a publicly trusted certificate and Access in front of Traefik. Verify the public edge certificate and complete the Access login. No Transport CA import is needed for this path, even if the browser already trusts it through a shared certificate store. Do not start a MAP process against those names. Remove any `127.0.0.1` hosts lines for the staging Hosts first; a leftover hosts file sends every profile, including this one, to local Traefik.

Tunnel Service URL, SNI and Access applications are configured in the [deployment guide](../../deploy/README.md#optional-cloudflare-tunnel). The MAP profile remains the way to reach the origin while Access or the connector is down. Successful Access login does not prove the Transport CA path, and a healthy direct origin does not prove the tunnel.

## Checks

- Curl from the Dev Container still uses `--connect-to` and `--cacert` as in the deployment guide; it does not replace a browser check of cookies and Host.
- Wrong Host is rejected at Traefik (404). Grafana `/metrics` on the Grafana Host is 404.
- On staging, a Ready Grafana leaf with a down Grafana Deployment returns 502 until `sharewise-monitoring-stack` and Secrets `grafana-admin` and `grafana-alerting` exist. Empty ShareWise dashboards before `sharewise-monitoring-config` is Ready mean missing dashboards or PodMonitors, not a scrape failure.
- If the browser shows a public Cloudflare certificate while you intended the Transport CA, you are on the tunnel path or public DNS, not the MAP profile.
- If an ordinary profile shows the Transport CA leaf or skips Access, a hosts file or MAP process is still sending those names to `127.0.0.1`.

Back to [development guides](README.md).
