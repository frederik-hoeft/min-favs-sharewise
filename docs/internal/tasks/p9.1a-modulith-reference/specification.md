# P9.1a - Modulith performance reference

**Status:** Proposed for review. **Scope:** [P9.1a](../backlog.md#p91---transition-foundation-and-behavioral-baseline). The implementation plan follows approval of this specification.

The [Phase 9 foundation](../../integration/phase-9-foundation.md#resilience-observability-and-performance) compares later Finance topologies with the post-reactor modulith. That runtime includes the [P9.1b reactor](../p9.1b-maven-reactor/specification.md). P9.1a supplies a workload that can be run again against it, and later against extracted or sharded deployments, on the machine where the comparison is made. It does not restate business journeys or invariants. Those remain in the domain and architecture docs and in the accepted task records.

Functional regression is already owned elsewhere. GitLab CI runs the Unit, real PostgreSQL Integration and E2E, frontend and jOOQ freshness gates. Deployed ingress behavior is owned by [deploy/scripts/test-compose.sh](../../../../deploy/scripts/test-compose.sh), which exercises IAM, Groups and Finance through the public HTTPS edge. This task does not add cases to those gates, does not snapshot a pipeline log as the reference, and does not accept unfinished earlier tasks.

## Architectural solution

### D1 - The reference runtime is the post-reactor modulith

The system under test is the single modulith host and its one PostgreSQL database, composed with local authority adapters, as deployed by the production Compose stack. The reactor split the build without changing that runtime, so there is no separate pre-reactor performance baseline to reconstruct or preserve. Broker integration, service extraction and Finance sharding are later topology changes. The workload exists so those changes can be measured against this composition, not so the reactor can be re-benchmarked.

P9.1b's historical records asked for a pre-reactor workload that was never supplied. That request is withdrawn. Reactor parity remains the behavioral evidence already accepted for P9.1b.

### D2 - The deliverable is a rerunnable client, not a stored result

Comparisons are valid when the same workload runs twice on the same machine, through the same launcher, against fresh stacks. A timing captured on one host is not a baseline for another host, and this task does not check golden numbers into Git. Each run writes a local report and discards the stack. P9.4e reuses the workload definition and reruns it on the comparison host. It owns CPU, memory, lock and resource-limit interpretation for extracted, replicated and sharded topologies. P9.1a does not collect those signals and does not add application metrics.

### D3 - Measurement stays outside the application

The client is a separate container attached only to the Compose edge network. It speaks the public HTTPS contract: session establishment, Group membership, Group attestation, and Finance reads and writes. It preserves the stack's public hostname for TLS SNI and the HTTP Host header, and it reaches the frontend service through Compose DNS. That is the same routing rule the smoke uses, without executing inside the backend container.

The devcontainer shares the Docker daemon and not its network namespace, and the stack publishes ports on the daemon's loopback interface. A client in the devcontainer therefore cannot treat published `localhost` as the edge. Attaching to the edge network avoids that mismatch and also keeps the client off the database network, so the harness cannot observe PostgreSQL except through the API.

The client container has its own cgroup. It still consumes host CPU, as any external driver on one machine does. That cost is common to every revision measured on that machine. The client is not the backend, frontend or PostgreSQL image, it is not published by CI, and it is not a Compose service in the deployment files. A revision under test does not need a copy of the harness inside its Compose definition.

Login and the PBKDF2 password check happen during setup. The measured window reuses access tokens and refreshes them only as the existing session contract requires. Registration cost is not a Finance latency sample.

### D4 - The system under test can be another checkout

The launcher defaults to the tree that contains it. An explicit system-under-test directory selects another checkout, including a Git worktree of an older revision. Compose is invoked with that directory's `deploy/` project, so image builds and stack configuration come from the revision being measured. The current harness supplies the client and tears the project down itself. It does not call the system-under-test's cleanup scripts, which may not know the benchmark project name.

The client must match the public session contract of the stack it drives. The later cookie-name and path change in P9.2b5 is a client compatibility boundary: a client built for one session contract is not a silent measurement of a stack that speaks the other. Service names, the public API and the edge network are the compatibility assumptions for revisions that still have the production Compose stack. Revisions without that stack are outside the comparison set.

### D5 - Setup and measured work are different phases

Setup is untimed and must be clean. It registers the configured users, creates the configured groups, joins members through the public invitation flow, and waits, with a bounded timeout, until Finance reports those members active. That wait is the cross-context membership projection. Setup then creates a small committed history of expenses and settlements on every group, including a deeper history on one hot group, and records each group's revision.

The measured window starts only after the edge is healthy, setup has committed, and a warmup interval has been discarded. Workers then repeat a fixed mix: create an expense, create a settlement, read current balances, and read the group journal. One worker stays on the hot group whenever concurrency is at least two. The other workers round-robin the remaining groups. With a single worker, iterations alternate between the hot group and the other groups, and the report still separates the two series. Amounts use the existing equal-split expense and settlement commands between admitted members. The seed is produced only by those public operations, never by SQL against either the Compose database or the devcontainer database.

Warmup and measurement durations, concurrency, group and user counts, and setup history depth are environment-overridable. The defaults below are a laptop-sized run, not a capacity target.

| Parameter | Default | Override |
| --- | --- | --- |
| Groups, including the hot group | 4, minimum 2 | `SHAREWISE_BENCH_GROUPS` |
| Users | 4, minimum 2 | `SHAREWISE_BENCH_USERS` |
| Setup expenses on each independent group | 2 | `SHAREWISE_BENCH_SETUP_EXPENSES` |
| Setup settlements on each independent group | 1 | `SHAREWISE_BENCH_SETUP_SETTLEMENTS` |
| Setup expenses on the hot group | 8 | `SHAREWISE_BENCH_HOT_EXPENSES` |
| Setup settlements on the hot group | 4 | `SHAREWISE_BENCH_HOT_SETTLEMENTS` |
| Concurrent workers | 4 | `SHAREWISE_BENCH_CONCURRENCY` |
| Discarded warmup | 15 seconds | `SHAREWISE_BENCH_WARMUP_SECONDS` |
| Measured window | 60 seconds | `SHAREWISE_BENCH_DURATION_SECONDS` |
| Measured error ceiling | 1 percent | `SHAREWISE_BENCH_MAX_ERROR_RATE` |

There is no throughput or latency target. The ceiling is a validity check: a run that mostly fails is not a performance sample.

### D6 - The report describes the run and stays local

The launcher writes one JSON report under `deploy/.local/bench/` in the harness checkout. `.local/` is already ignored. The report identifies the launcher (`compose`), the system-under-test Git revision, whether that tree was dirty, the resolved seed and timing parameters, and, separately for the hot group and the spread groups, the request counts, error and timeout rate, throughput, and latency percentiles of the measured window. It does not include passwords, cookies, access tokens, attestation JWTs or invitation tokens. A dirty tree is recorded and does not by itself fail the run; it is not a clean-revision comparison. Image build and stack startup are outside the measured window.

Resource limits stay those of the system-under-test Compose files. The reference stack sets none. The launcher does not add a default CPU or memory cap, because an older checkout would not have that cap either.

## Failure behavior

Setup failure, an edge that does not become healthy, or a membership projection that does not become ready fails the run before any measured sample is reported as a result. The same is true of a non-positive duration, warmup or concurrency, or of a group or user count below its minimum. The partial report may still be written for diagnosis.

During the measured window, HTTP error responses and client timeouts count toward the error rate. Exceeding the ceiling fails the run. After the window, a single-threaded client reads balances and the group journal for the hot group and for one independent group. Each read must return HTTP 200, and each group's revision must be strictly greater than the revision recorded at the end of setup. That check shows the group is still readable and that at least one measured write committed. It does not require an exact balance under concurrent writers; conservation remains the responsibility of the existing Finance tests.

The client container is removed on success and on failure. The disposable project and its volumes are removed unless the operator asks to keep them. The project name uses a dedicated `sharewise-p26ab-bench` prefix, added to the destructive-cleanup allowlist, and distinct from the smoke prefix and from the long-lived local project. The launcher refuses a populated benchmark volume and refuses any project name outside that prefix.

## Scope

The implementation adds a Compose launcher and client beside the smoke, the allowlist entry that makes their teardown safe, and daemon-free unit tests for project-name checks, sample accounting and redaction. Those unit tests join the existing deployment-contract CI job because that job already discovers `deploy/tests`. The live benchmark does not. GitLab does not gain a Docker-in-Docker job, and `test-compose.sh` does not grow a benchmark mode.

No application module, schema, public route, credential rule, production image or smoke assertion changes. k3d and university K3s are later origins for the same style of client. This task does not add a cluster launcher. P9.1c remains the K3s feasibility gate. P9.4c remains the metrics stack. P9.4e remains the scaled comparison, including host resource and lock evidence, and it reruns this workload rather than reading a stored report.

An offline agent run once reported six frontend accessibility failures. They have not been reproduced locally, in CI or in production. The observation stays a watch item. This task does not assign it to an owner and does not treat it as a baseline defect.

## Acceptance tests

The live rows are local operator runs. The unit rows execute without a daemon and are the automated part of this task.

| Id | Setup | Action | Expected outcome |
| --- | --- | --- | --- |
| P91A-T01 | Deployment-contract unit tests, no Docker daemon. | Evaluate the smoke prefix, the long-lived local project, and a name outside `sharewise-p26ab-bench`. | The launcher logic rejects each of them before any destructive command. |
| P91A-T02 | Recorded samples from setup, warmup and the measured window, plus a fixture report. | Summarize a run. | Only measured-window samples contribute to throughput, latency and error rate. Hot and spread series stay separate. The report contains the revision, dirty flag, launcher and parameters, and no credential material. |
| P91A-T03 | A fake client container specification. | Choose the network attachment. | The container joins only the edge network of the project the launcher started. It is not the backend, frontend or database container. |
| P91A-T04 | A system-under-test directory other than the harness checkout. | Resolve Compose inputs and the report path. | Builds use that directory's `deploy/` files. The report is written in the harness checkout. Teardown targets only the allowlisted project the launcher created. |
| P91A-T05 | Disposable Compose stack from the approved revision, on a Docker-capable host. | Run the default benchmark to completion. | Setup is untimed, warmup is discarded, and the report separates hot and spread series. Sampled balance and history reads succeed with revisions above the setup revisions. The project and client container are gone afterward. |
| P91A-T06 | The same stack, with the measured client pointed at a closed route or a forced failure. | Exceed the error ceiling, or stop the edge before setup completes. | The run fails. No measured series is presented as a successful sample. A diagnostic report may remain. The stack is still removed. |
| P91A-T07 | Current harness, and a worktree of another Compose-capable revision. | Run the harness with that worktree as the system under test. | Images and configuration come from the worktree. The worktree does not need to contain the harness. The report records that worktree's revision. |

P91A-T05 through T07 are manual local evidence. They are not GitLab jobs. A green deployment-contract run covers T01 through T04 only.

## Deferred choices

k3d, a K3s origin for this client, in-process profiling, Micrometer or Prometheus collection, database `EXPLAIN` capture, checked-in timings, a latency service-level objective, browser-driven load, and an external CPU or memory cap imposed by the launcher. The cap can be reconsidered if same-machine runs prove too noisy; it would have to be applied outside the system-under-test Compose files so every revision in a series receives it. None of these is required to accept this task.
