# Modulith performance benchmark

This guide is for contributors who measure Finance load against the local k3d modulith. The harness drives the public HTTPS ingress from a dedicated client Job in `sharewise-smoke-client`. GitLab CI and [`test-k3d.sh`](../../deploy/scripts/test-k3d.sh) own functional correctness; they do not run this workload. Each report is local to the machine that produced it and is not a baseline for another host.

The same scenarios can be rerun against extracted or sharded topologies. Those comparisons add host resource and lock evidence; this harness records client-observable latency, throughput and errors. The [P9.1a specification](../internal/tasks/p9.1a-modulith-reference/specification.md) defines the workload contract.

## Run a scenario

You need Docker Desktop, the Dev Container's pinned k3d/kubectl, and a running developer cluster (`./deploy/scripts/k3d.sh up`). Commands run from the Dev Container.

From the repository root:

```bash
./deploy/scripts/bench-k3d.sh
```

The default scenario is `hot-spread`: several groups, one busy group beside a spread set, mixed Finance writes and reads. Pass `--scenario NAME` for another catalog entry. Unknown names fail before deploy. `--run-all` runs every catalog name in declaration order, each with its own report file. It cannot be combined with `--scenario` or `SHAREWISE_BENCH_SCENARIO`. A failed name stops the remainder.

Each run starts a fresh `sharewise-smoke` namespace, seeds it only through the public API, discards warmup, measures a timed window, copies a report and removes the namespaces. Occupied disposable namespaces are refused. `--keep` retains that run's namespaces; with `--run-all` it applies only to the last child.

Defaults are a 60-second discarded warmup, a 180-second measured window and four concurrent workers. That window covers group-attestation renewal and tens of thousands of samples. A longer override remains valid; journal bodies grow with the window, so the run becomes a deeper-history experiment as well as a longer sample. For a short harness check:

```bash
SHAREWISE_BENCH_WARMUP_SECONDS=5 SHAREWISE_BENCH_DURATION_SECONDS=15 ./deploy/scripts/bench-k3d.sh
```

Check out the revision you want to measure and run this tree's `bench-k3d.sh` with a compatible infrastructure checkout named by `SHAREWISE_INFRA_CHECKOUT`. Keep both checkouts unchanged through image build, disposable deploy and the measured window so the recorded identities describe the system that ran. The client Job, disposable manifests and application images all come from that same application checkout. To compare revisions, check out each application revision and run its own tooling against the corresponding infrastructure revision. The report records the application Git revision, the infrastructure Git revision, and whether each worktree was dirty.

The disposable origin uses `https://localhost:28445` on host ports `18181`/`28445`. See the [local k3d cluster](../../deploy/README.md#local-k3d-cluster) notes for status, logs and occupancy. The deployment includes RabbitMQ and the Finance Messaging Gateway, which delivers every Group fact to Finance in addition to the local listener. Compare a report only with reports of the same composition.

Daemon-free tests under `deploy/tests/test_bench_*.py` cover accounting, assignment and mix in the deployment-contract CI job. They do not start the live cluster.

## What a run does

Setup is untimed. The client registers the scenario's users, creates its groups, joins members through the public invitation flow, waits until Finance reports those members active, and writes the committed expense and settlement history. Login and password hashing belong to this phase.

The measured window starts after the edge is healthy, setup has committed and warmup has been discarded. Workers repeat the scenario's operation list until the window ends. Amounts use the existing equal-split expense and settlement commands between admitted members. The k3d client verifies Traefik TLS with the cluster CA. The client reuses sessions and reacquires access tokens and group attestations through the public 401 recovery contract; those recovery calls are untimed and are not Finance samples.

After the window, the client reads balances and the journal for one group in each series. Each read must return HTTP 200 with a revision strictly greater than setup. That check shows the group is still readable and that at least one measured write committed. It does not require an exact balance under concurrent writers; conservation remains the responsibility of the existing Finance tests.

## Named scenarios

The launcher owns sessions, curl, summary and teardown. Each catalog name supplies seed size, worker-to-group assignment, the per-iteration mix and the series labels in the report.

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

Each run writes `deploy/.local/bench/<scenario>.result.json` in this checkout. `.local/` is gitignored. The report records the launcher (`k3d`), the scenario, the application Git revision, whether that tree was dirty, the infrastructure Git revision and dirty flag, the resolved parameters, and, for each series, request counts, error and timeout rate, throughput, and nearest-rank latency percentiles of the measured window. It omits passwords, cookies, access tokens, attestation JWTs and invitation tokens. A later comparison is valid only when both runs used matching scenario names, the same catalog contract, and recorded application plus infrastructure identities; timings from another machine are not a baseline.

A dirty tree is recorded and does not fail the run by itself. Image build and stack startup are outside the measured window. There is no throughput or latency target. The error ceiling (default 1 percent) is a validity check: a run that mostly fails is not a performance sample.

The client writes `/out/result.json` inside its Job. The launcher copies that file with `kubectl cp` while the container is still running.

## Edge attachment

The client Job runs in `sharewise-smoke-client` with no ServiceAccount token and egress limited to Traefik and DNS. It preserves `localhost` for TLS SNI and the HTTP Host header, and connects to Traefik inside the cluster. It has no application secrets, data volumes or Docker socket.

The Dev Container shares the Docker daemon, not its network namespace. Host `localhost:28445` is the Docker-host browser URL; in-cluster clients use Service DNS to the same Traefik entrypoint.

## Failure and cleanup

Setup failure, an edge that does not become healthy, or a membership projection that does not become ready fails the run before any measured series is presented as a result. Exceeding the error ceiling during the window also fails the run. A diagnostic report may still be written. Default teardown deletes the disposable namespaces.

If a run fails, the client Job is removed and the disposable namespaces are deleted unless `--keep` was passed. Use `--keep` to inspect `kubectl logs` in `sharewise-smoke` / `sharewise-smoke-client`. The developer namespace is unaffected.

From the repository root:

```bash
./deploy/scripts/k3d.sh status
```

`--keep` retains `sharewise-smoke` for diagnosis. The next run refuses until those namespaces are deleted.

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

Back to [development guides](README.md).
