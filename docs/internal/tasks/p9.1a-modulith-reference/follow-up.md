# P9.1a independent-review follow-up

**Status:** Agreed dispositions for [PR #64](https://github.com/frederik-hoeft/min-favs-sharewise/pull/64). This note records findings and decisions for the follow-up patch; it is not the operator guide.

Independent review of the harness raised measurement-validity, session, assignment and launcher issues. The catalog mix, public-API seed and edge attachment stay. Pagination of the group journal is a product gap, not a harness workaround.

## Do in this follow-up

| Id | Finding | Decision |
| --- | --- | --- |
| F1 | Worker thread exceptions are dropped on `join`, so a dead worker can leave `ok: true`. | Propagate the first worker failure and fail the run. |
| F2 | Workers share a session and `{email}` cookie jar when concurrency exceeds the user count. | One session and cookie jar per worker. Extra workers log in as `identities[i % users]`. Jars are keyed by session id, not email. IAM already allows concurrent sessions per user. |
| F3 | Swallowed `docker cp`; `SHAREWISE_BENCH_*` env passthrough can override launcher-owned report/revision/dirty. | Fail the run if the copy fails. Forward an explicit allowlist of public bench parameters. |
| F4 | Bench teardown does not refuse a project equal to the configured local Compose name. | Refuse that collision before any destructive command, as the smoke does. |
| F6 | `multi-hot` with `concurrency == hot_groups` pins only a prefix of the hot set. | Fail closed at parameter resolution unless `concurrency > hot_groups`. |
| F8 | Post-window failure leaves per-series `ok` true. Spec table says groups minimum 1 while `hot-spread` requires 2. | Clear series `ok` when the run fails. Document the scenario minimum. |
| F9 | Review asked to widen the revision regex. | Keep `[0-7][0-9a-f]{15}` to match `FinancialRevisionCodec`. Align wording in the task spec. |
| F10 | No outer deadline around `docker run`. | Wrap the client in `timeout` using setup + warmup + duration + slack. |
| — | An iteration can keep sending after `ends_at`; `read-heavy` inflates the window. | Check the deadline and window label before each operation. |
| — | Curl nonzero exit with HTTP 200 is counted as success. | Classify curl's exit before accepting `%{http_code}`. |
| — | `hot-spread` pins a single writer on the hot group. | Spec: two workers on that group when concurrency allows; concurrency 1 still alternates; concurrency 2 fails closed. `SHAREWISE_BENCH_HOT_WORKERS` default 2. |
| — | `mkdir` in the EXIT trap can skip disposal; volume inspect treats daemon errors as absence; git failure looks clean; `read_plan` interpolates Python; Compose env-file is inconsistent; `CDPATH` can corrupt `cd`/`pwd`. | Harden those paths in the same patch. |
| — | Orphan raw `docker run` clients are invisible to `cleanup.sh`. | Label the client with `com.sharewise.bench.project` and remove matching containers in `cleanup.sh test`. Check discovery command status without rewriting discovery. |

## Keep as-is / defer

| Id | Finding | Decision |
| --- | --- | --- |
| F5 | Blended series latency; unbounded journal GET grows until the 20s curl cap. | Keep the mix. `GET /history` returns the complete prefix; `maxRevision` is a point-in-time bound, not a page. Paginated journals are a backlog item. Do not split the report by operation in this patch. |
| F7 | `sharewise-p26ab-*` left the cleanup allowlist. | Do not keep legacy names. Operators remove leftover projects by hand. |
| F11 | Image rebuild on every `--run-all` child. | Defer. Build is outside the measured window and is seconds against a multi-minute run. |
| — | Unique per-run Compose project names / concurrent benches. | Defer. Two benches on one host invalidate comparison. |
| — | Expected 201 during measurement; post-warmup revision baseline. | Measurement validity is curl failure, non-2xx, empty series, error ceiling, and post-window HTTP 200 with revision above setup. Create 201 vs 200 stays with smoke/E2E. |

## Second review (after `e3371938`)

| Finding | Decision |
| --- | --- |
| Volume inspect can still treat a listing error as absence | List volumes with a checked `volume ls` and an exact name match. |
| EXIT trap `|| true` hides failed `rm`/`down` | Attempt every dispose step; a successful client with failed disposal exits nonzero. |
| `timeout --preserve-status` is SIGTERM-only and can look like success | `timeout --kill-after=30s`; timeout's own status is failure. |
| Watchdog budget ignores per-group setup waits and re-parses env | `launch.py` emits `client_timeout_seconds` from resolved parameters (`groups * setup timeout + warmup + duration + slack`). |
| Labeled clients removed after `compose down`; bulk discovery ignores the bench label | Remove labeled clients first; include `com.sharewise.bench.project` in `cleanup.sh tests`. |
| Collision guard and hostname `sed` miss quotes and exported Compose env | Resolve project name and host from `compose config`. Pin that host for issuer, client, and stack. |
| `import-assets.sh` can pick a different Compose file | Pin `COMPOSE_FILE` and `SHAREWISE_ENV_FILE` for that subprocess. |
| Error-ceiling failure leaves other series `ok: true` | Clear every series flag whenever the run is not ok. |
| Warmup clock starts before the worker barrier | Arm the timed window in the barrier action. |
| Every nonzero curl exit was classified as a timeout | `timed_out` only for curl 28 and `TimeoutExpired`; other transport failures are errors. |

## Third review (after `8b5c1113`)

| Finding | Decision |
| --- | --- |
| `grep -q` in a `pipefail` pipeline can SIGPIPE and treat an existing volume as absent | Search the listing with a here-string and treat grep exit 2 as abort. |
| `--sut` Compose can declare an explicit volume name outside `${project}_*` | Resolve volume names from `compose config` with `-p`, require the bench prefix, refuse names that already exist. Abort when the resolved volume list is empty. |

## Fourth review (BusyBox CI image)

CI's `test-deployment-contract` job ran on `nginx:1.30.7-alpine3.24`. BusyBox `timeout` has no `--kill-after`, and BusyBox `realpath` has no `-e`/`--`. A launcher workaround that avoided GNU `realpath` still failed on `timeout --kill-after`.

| Finding | Decision |
| --- | --- |
| Alpine/BusyBox cannot run the GNU launcher watchdog | Revert the BusyBox path workaround. Run the deployment-contract job and the frontend Nginx runtime on `nginx:1.31.11-trixie`, which provides GNU `timeout` and `realpath`. Health and image-smoke probes use `curl`, which that image ships. One-shot `alpine:3.24` init containers, Python/Node Alpine CI jobs, and the Python bench client image stay Alpine. |

## Product backlog

**Paginated group (and entity) journal reads.** The current `GET /api/finance/v1/groups/{id}/history` returns every change from the bound down to the first. Write-heavy public ingress will keep enlarging that payload until a later Finance task pages it. P9.4e reruns this mix; pagination is the product fix, not a harness bound.
