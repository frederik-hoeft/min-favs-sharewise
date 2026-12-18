# Modulith performance benchmark

**Status:** Implemented local harness. It measures the production-style Compose modulith through public HTTPS so later topology changes can be compared on the same machine.

The harness is a disposable Compose project and a dedicated client container. Functional correctness stays in CI and [`test-compose.sh`](../../deploy/scripts/test-compose.sh). This launcher does not join those gates, does not check timings into Git, and does not collect host CPU, memory or lock samples. Those resource signals belong to later scaled comparison work, which reruns the same scenarios on the host being measured. A report from another machine is not a baseline.

Comparisons are valid when the same scenario runs twice on the same host, through this launcher, against fresh stacks. The [P9.1a specification](../internal/tasks/p9.1a-modulith-reference/specification.md) is the task contract; this guide is how to run the implemented client.

## Running the harness

You need a trusted Docker Engine with Compose, and a bootstrapped `deploy/.env` for the checkout under test (the same first-time setup as [local Compose acceptance](production-compose.md)). Commands work from the VS Code devcontainer through Docker-outside-of-Docker or directly on the Docker host.

From the repository root:

```bash
./deploy/scripts/bench-compose.sh
```

That default is the `hot-spread` scenario: several groups, one busy group beside a spread set, mixed Finance writes and reads. Select another catalog name with `--scenario`, or run every name in declaration order with `--run-all`. `--run-all` cannot be combined with `--scenario` or with `SHAREWISE_BENCH_SCENARIO`. A failed name stops the remaining catalog.

```bash
./deploy/scripts/bench-compose.sh --scenario independent
./deploy/scripts/bench-compose.sh --run-all
```

Each scenario starts a fresh `sharewise-local-bench` stack, seeds it only through the public API, discards a warmup interval, measures a timed window, then copies a report and removes the client. The project and its volumes are removed afterward unless `--keep` is passed. `--run-all` always tears down intermediate stacks so the next name does not reuse a populated volume; `--keep` applies only to the last name.

Coded defaults are a 60-second discarded warmup and a 180-second measured window, with four concurrent workers. That window is long enough to cover group-attestation renewal and tens of thousands of samples. Longer overrides remain valid; journal bodies grow with the window, so a multi-minute run is a deeper-history experiment as well as a longer sample. For a short harness check, override the timings:

```bash
SHAREWISE_BENCH_WARMUP_SECONDS=5 SHAREWISE_BENCH_DURATION_SECONDS=15 ./deploy/scripts/bench-compose.sh
```

`--run-all` at the coded defaults is seven full stacks. The same timing overrides apply to every child.

`--sut DIR` builds and starts the Compose files from another checkout, including a Git worktree. The current tree still supplies the client and the report directory. The worktree does not need a copy of the harness. The client must match the public session contract of the stack it drives; revisions without the production Compose stack are outside the comparison set.

The launcher refuses a populated benchmark volume and refuses any Compose project name outside the `sharewise-local-bench` prefix. Override the project with `SHAREWISE_COMPOSE_BENCH_PROJECT` when you need a second disposable stack. Loopback ports default to `28081`/`18444` so they do not collide with the ordinary local deployment or with the smoke (`28080`/`18443`).

## Named scenarios

Shared code owns Compose, sessions, curl, summary and teardown. Each catalog name supplies seed size, worker-to-group assignment, the per-iteration operation list and the series labels in the report.

| Name | Question | Seed and mix |
| --- | --- | --- |
| `hot-spread` | Does one busy group stay serialized while others proceed? | Four groups and four users; deeper history on one hot group. Worker 0 stays on that group when concurrency is at least two; others round-robin the rest. Mixed expense, settlement, balances and journal. |
| `independent` | Does equal load across groups aggregate? | Same counts, even history, every worker round-robins every group. Same four operations. |
| `multi-hot` | Do several busy groups stay independent of the spread set? | Deeper history on two hot groups (`SHAREWISE_BENCH_HOT_GROUPS`, default 2). Hot workers pin when concurrency allows; the rest spread. Same four operations. |
| `read-heavy` | Do lock-free reads behave differently from the mixed case? | `hot-spread` seed and assignment; one expense and one settlement, then four balances and four journal reads. |
| `write-heavy` | Does write contention dominate? | `hot-spread` seed and assignment; four expenses, two settlements, one balances read. |
| `large-group` | How do deep journals and wide memberships cost? | Two groups, sixteen users, all members of both, deep history, round-robin, mixed operations. |
| `many-small` | How does a large group count behave before sharding? | Sixteen groups, two users in every group, shallow history, round-robin, mixed operations. |

Environment overrides still apply. A scenario that needs more groups or users than the override supplies fails before Docker. After the measured window, the client reads balances and the journal for one group in each series; those reads must return HTTP 200 with a revision strictly greater than setup.

`hot-spread`, `multi-hot`, `read-heavy` and `write-heavy` keep separate hot and spread series in the report. `independent`, `large-group` and `many-small` use a single series.

Setup is untimed. It registers users, creates groups, joins members through the public invitation flow, waits until Finance reports those members active, and writes the scenario's committed history. Login and password hashing happen here, not in the measured window. During measurement the client reuses sessions and reacquires access tokens and group attestations through the public 401 recovery contract; those recovery calls are untimed.

## Reports

Each run writes `deploy/.local/bench/<scenario>.result.json` in the **harness** checkout. `.local/` is already gitignored. The file identifies the launcher (`compose`), the scenario, the system-under-test Git revision, whether that tree was dirty, the resolved parameters, and, for each series, request counts, error and timeout rate, throughput, and nearest-rank latency percentiles of the **measured** window only. It does not contain passwords, cookies, access tokens, attestation JWTs or invitation tokens.

A dirty tree is recorded and does not by itself fail the run. Image build and stack startup are outside the measured window. There is no throughput or latency target. The error ceiling (default 1 percent) is a validity check: a run that mostly fails is not a performance sample.

The client writes `/out/result.json` inside its container. The launcher copies that file with `docker cp` because a bind mount from the devcontainer is not a path on the Docker daemon host.

## How the client reaches the stack

The client is a separate container attached only to the Compose **edge** network. It preserves the stack's public hostname for TLS SNI and the HTTP Host header, and it reaches the frontend service through Compose DNS. That is the same routing rule the smoke uses. The client is not the backend, frontend or PostgreSQL image, it is not a Compose service in the deployment files, and CI does not publish it.

The devcontainer shares the Docker daemon and not its network namespace. The stack publishes ports on the daemon's loopback interface, so a process inside the devcontainer cannot treat published `localhost` as the edge. Attaching to the edge network avoids that mismatch and keeps the client off the database network.

The client container has its own cgroup. It still consumes host CPU, as any external driver on one machine does. That cost is common to every revision measured on that machine.

## Failure and cleanup

Setup failure, an edge that does not become healthy, or a membership projection that does not become ready fails the run before any measured series is presented as a result. Exceeding the error ceiling during the window also fails the run. A diagnostic report may still be written. The client container is removed on success and on failure.

If a run fails, inspect `docker compose -p sharewise-local-bench ps -a` and `docker compose -p sharewise-local-bench logs` before removing the project. The ordinary local deployment (`sharewise-local`) and the smoke project are unaffected.

From `deploy/`:

```bash
./scripts/cleanup.sh test sharewise-local-bench
./scripts/cleanup.sh tests
```

`test` destroys one allowlisted disposable project. `tests` discovers every `sharewise-local-smoke*` and `sharewise-local-bench*` project. Both require confirmation or `--yes`. Do not use `cleanup.sh local` to discard a benchmark; that deletes the long-lived local stack and its credentials.

## Overrides

| Parameter | Default | Override |
| --- | --- | --- |
| Scenario | `hot-spread` | `--scenario` / `SHAREWISE_BENCH_SCENARIO` / `--run-all` |
| Groups | Scenario seed | `SHAREWISE_BENCH_GROUPS` |
| Users | Scenario seed | `SHAREWISE_BENCH_USERS` |
| Hot groups (`multi-hot`) | 2 | `SHAREWISE_BENCH_HOT_GROUPS` |
| Concurrent workers | 4 | `SHAREWISE_BENCH_CONCURRENCY` |
| Discarded warmup | 60 seconds | `SHAREWISE_BENCH_WARMUP_SECONDS` |
| Measured window | 180 seconds | `SHAREWISE_BENCH_DURATION_SECONDS` |
| Measured error ceiling | 1 percent | `SHAREWISE_BENCH_MAX_ERROR_RATE` |
| Compose project | `sharewise-local-bench` | `SHAREWISE_COMPOSE_BENCH_PROJECT` |
| HTTPS loopback port | `18444` | `SHAREWISE_BENCH_HTTPS_PORT` |

Daemon-free unit tests for project names, accounting, assignment and mix live under `deploy/tests/test_bench_*.py` and run in the existing deployment-contract CI job. They do not start the live stack.

Back to [development guides](README.md).
