# Modulith performance benchmark

This guide is for contributors who measure Finance load against the production-style Compose modulith. The harness drives the public HTTPS edge from a dedicated client container on a disposable `sharewise-local-bench` stack. GitLab CI and [`test-compose.sh`](../../deploy/scripts/test-compose.sh) own functional correctness; they do not run this workload. Each report is local to the machine that produced it and is not a baseline for another host.

The same scenarios can be rerun against extracted or sharded topologies. Those comparisons add host resource and lock evidence; this harness records client-observable latency, throughput and errors. The [P9.1a specification](../internal/tasks/p9.1a-modulith-reference/specification.md) defines the workload contract.

## Run a scenario

You need a trusted Docker Engine with Compose and a bootstrapped `deploy/.env` for the checkout under test, the same first-time setup as [local Compose acceptance](production-compose.md). Commands work from the VS Code devcontainer through Docker-outside-of-Docker or directly on the Docker host.

From the repository root:

```bash
./deploy/scripts/bench-compose.sh
```

The same catalog also runs on the local k3d cluster (`./deploy/scripts/bench-k3d.sh`). Reports still land under `deploy/.local/bench/` and record `launcher` as `k3d` or `compose`. See the [local k3d cluster](../../deploy/README.md#local-k3d-cluster) notes for status, logs and host ports.

The default scenario is `hot-spread`: several groups, one busy group beside a spread set, mixed Finance writes and reads. Pass `--scenario NAME` for another catalog entry, or `--run-all` for every name in declaration order. `--run-all` cannot be combined with `--scenario` or with `SHAREWISE_BENCH_SCENARIO`. The first failing name stops the rest of the catalog.

```bash
./deploy/scripts/bench-compose.sh --scenario independent
./deploy/scripts/bench-compose.sh --run-all
```

Each name starts a fresh stack, seeds it only through the public API, discards warmup, measures a timed window, copies a report and removes the client. The project and its volumes are removed afterward unless `--keep` is passed. `--run-all` always tears down intermediate stacks so the next name does not reuse a populated volume; `--keep` applies only to the last name.

Defaults are a 60-second discarded warmup, a 180-second measured window and four concurrent workers. That window covers group-attestation renewal and tens of thousands of samples. A longer override remains valid; journal bodies grow with the window, so the run becomes a deeper-history experiment as well as a longer sample. For a short harness check:

```bash
SHAREWISE_BENCH_WARMUP_SECONDS=5 SHAREWISE_BENCH_DURATION_SECONDS=15 ./deploy/scripts/bench-compose.sh
```

`--run-all` at those defaults is seven full stacks. Timing overrides apply to every name.

`--sut DIR` builds and starts Compose files from another checkout, including a Git worktree. This tree still supplies the client and the report directory; the other checkout does not need a copy of the harness. The client must match the public session contract of the stack it drives. Revisions without the production Compose stack are outside the comparison set.

The launcher admits only the `sharewise-local-bench` project prefix and refuses a populated benchmark volume. Set `SHAREWISE_COMPOSE_BENCH_PROJECT` for a second disposable stack. Loopback ports default to `28081`/`18444` so they stay clear of the ordinary local deployment and of the smoke (`28080`/`18443`).

Daemon-free tests under `deploy/tests/test_bench_*.py` cover project names, accounting, assignment and mix in the deployment-contract CI job. They do not start the live stack.

## What a run does

Setup is untimed. The client registers the scenario's users, creates its groups, joins members through the public invitation flow, waits until Finance reports those members active, and writes the committed expense and settlement history. Login and password hashing belong to this phase.

The measured window starts after the edge is healthy, setup has committed and warmup has been discarded. Workers repeat the scenario's operation list until the window ends. Amounts use the existing equal-split expense and settlement commands between admitted members. The client reuses sessions and reacquires access tokens and group attestations through the public 401 recovery contract; those recovery calls are untimed and are not Finance samples.

After the window, the client reads balances and the journal for one group in each series. Each read must return HTTP 200 with a revision strictly greater than setup. That check shows the group is still readable and that at least one measured write committed. It does not require an exact balance under concurrent writers; conservation remains the responsibility of the existing Finance tests.

## Named scenarios

The launcher owns Compose, sessions, curl, summary and teardown. Each catalog name supplies seed size, worker-to-group assignment, the per-iteration mix and the series labels in the report.

| Name | Question | Seed and mix |
| --- | --- | --- |
| `hot-spread` | Does one busy group stay serialized while others proceed? | Four groups and four users; deeper history on one hot group. Two workers stay on that group when concurrency is at least three; the others round-robin the rest. A single worker alternates. Mixed expense, settlement, balances and journal. |
| `independent` | Does equal load across groups aggregate? | Same counts, even history, every worker round-robins every group. Same four operations. |
| `multi-hot` | Do several busy groups stay independent of the spread set? | Deeper history on two hot groups (`SHAREWISE_BENCH_HOT_GROUPS`, default 2). One worker pins to each hot group; the rest spread. Concurrency must exceed the hot-group count. Same four operations. |
| `read-heavy` | Do lock-free reads behave differently from the mixed case? | `hot-spread` seed and assignment; one expense and one settlement, then four balances and four journal reads. |
| `write-heavy` | Does write contention dominate? | `hot-spread` seed and assignment; four expenses, two settlements, one balances read. |
| `large-group` | How do deep journals and wide memberships cost? | Two groups, sixteen users, all members of both, deep history, round-robin, mixed operations. |
| `many-small` | How does a large group count behave before sharding? | Sixteen groups, two users in every group, shallow history, round-robin, mixed operations. |

A scenario that needs more groups or users than an override supplies fails before Docker. Two-series scenarios also fail closed when concurrency cannot cover the pinned hot workers and at least one spread worker. Extra workers log in as additional sessions of the seeded users. `hot-spread`, `multi-hot`, `read-heavy` and `write-heavy` keep separate hot and spread series. `independent`, `large-group` and `many-small` use a single series.

## Reports

Each run writes `deploy/.local/bench/<scenario>.result.json` in the harness checkout. `.local/` is gitignored. The report records the launcher (`compose`), the scenario, the system-under-test Git revision, whether that tree was dirty, the resolved parameters, and, for each series, request counts, error and timeout rate, throughput, and nearest-rank latency percentiles of the measured window. It omits passwords, cookies, access tokens, attestation JWTs and invitation tokens.

A dirty tree is recorded and does not fail the run by itself. Image build and stack startup are outside the measured window. There is no throughput or latency target. The error ceiling (default 1 percent) is a validity check: a run that mostly fails is not a performance sample.

The client writes `/out/result.json` inside its container. The launcher copies that file with `docker cp` because a bind mount from the devcontainer is not a path on the Docker daemon host.

## Edge attachment

The client container joins only the Compose edge network. It preserves the stack's public hostname for TLS SNI and the HTTP Host header, and it reaches the frontend through Compose DNS, the same routing rule as the smoke. The production Compose files do not declare this client as a service, and CI does not publish its image.

The devcontainer shares the Docker daemon, not its network namespace. The stack publishes ports on the daemon's loopback, so a process inside the devcontainer cannot treat published `localhost` as the edge. Edge attachment avoids that mismatch and keeps the client off the database network.

The client has its own cgroup. It still consumes host CPU, as any external driver on one machine does. That cost is common to every revision measured on that host.

## Failure and cleanup

Setup failure, an edge that does not become healthy, or a membership projection that does not become ready fails the run before any measured series is presented as a result. Exceeding the error ceiling during the window also fails the run. A diagnostic report may still be written. The client container is removed on success and on failure.

If a run fails, inspect `docker compose -p sharewise-local-bench ps -a` and `docker compose -p sharewise-local-bench logs` before removing the project. The ordinary local deployment (`sharewise-local`) and the smoke project are unaffected.

From `deploy/`:

```bash
./scripts/cleanup.sh test sharewise-local-bench
./scripts/cleanup.sh tests
```

`test` destroys one allowlisted disposable project. `tests` discovers every `sharewise-local-smoke*` and `sharewise-local-bench*` project. Both require confirmation or `--yes`. `cleanup.sh local` deletes the long-lived local stack and its credentials; it is the wrong tool for discarding a benchmark project.

## Parameters

| Parameter | Default | Override |
| --- | --- | --- |
| Scenario | `hot-spread` | `--scenario` / `SHAREWISE_BENCH_SCENARIO` / `--run-all` |
| Groups | Scenario seed | `SHAREWISE_BENCH_GROUPS` |
| Users | Scenario seed | `SHAREWISE_BENCH_USERS` |
| Hot groups (`multi-hot`) | 2 | `SHAREWISE_BENCH_HOT_GROUPS` |
| Hot workers (`hot-spread` family) | 2 | `SHAREWISE_BENCH_HOT_WORKERS` |
| Concurrent workers | 4 | `SHAREWISE_BENCH_CONCURRENCY` |
| Discarded warmup | 60 seconds | `SHAREWISE_BENCH_WARMUP_SECONDS` |
| Measured window | 180 seconds | `SHAREWISE_BENCH_DURATION_SECONDS` |
| Measured error ceiling | 1 percent | `SHAREWISE_BENCH_MAX_ERROR_RATE` |
| Compose project | `sharewise-local-bench` | `SHAREWISE_COMPOSE_BENCH_PROJECT` |
| HTTPS loopback port | `18444` | `SHAREWISE_BENCH_HTTPS_PORT` |

Back to [development guides](README.md).
