# P9.1a - Modulith performance reference

**Status:** Approved. **Scope:** [P9.1a](../backlog.md#p91---transition-foundation-and-behavioral-baseline). **Plan:** [Implementation plan](plan.md).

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

Setup is untimed and must be clean. It registers the scenario's users, creates its groups, joins members through the public invitation flow, and waits, with a bounded timeout, until Finance reports those members active. That wait is the cross-context membership projection. Setup then writes the scenario's committed expense and settlement history and records each group's revision.

The measured window starts only after the edge is healthy, setup has committed, and a warmup interval has been discarded. Workers repeat the scenario's operation list until the window ends. Amounts use the existing equal-split expense and settlement commands between admitted members. The seed is produced only by those public operations, never by SQL against either the Compose database or the devcontainer database. Access tokens and group attestations are reacquired through the public refresh and issuance endpoints when a 401 recovery applies; those calls are untimed and are not Finance samples.

### D7 - Named scenarios

The launcher selects one named scenario. Shared code owns Compose, sessions, curl, summary and teardown. Each scenario is a module that supplies seed size, worker-to-group assignment, the per-iteration operation list and the series names in the report. `bench-compose.sh --scenario NAME` and `SHAREWISE_BENCH_SCENARIO` select it. The default is `hot-spread`. An unknown name fails before any container CLI invocation. `bench-compose.sh --run-all` runs every catalog name in declaration order, each as its own stack and report file. It cannot be combined with `--scenario` or with `SHAREWISE_BENCH_SCENARIO`. A failure stops the remaining names. Intermediate stacks are always removed so the next scenario does not reuse a populated volume; `--keep` applies only to the last name.

| Name | Question | Seed | Assignment | Iteration |
| --- | --- | --- | --- | --- |
| `hot-spread` | Does one busy group stay serialized while others proceed? | Four groups, four users; deeper history on one hot group | Two workers pin to the hot group when concurrency is at least three; the rest round-robin the spread set. A single worker alternates. Concurrency 2 fails closed. | expense, settlement, balances, journal |
| `independent` | Does equal load across groups aggregate? | Same counts as `hot-spread`, even history | Every worker round-robins every group | Same four operations |
| `multi-hot` | Do several busy groups stay independent of the spread set? | Four groups, four users; deeper history on two hot groups | One worker pinned to each hot group; the rest spread. Fails closed unless concurrency exceeds the hot-group count. | Same four operations |
| `read-heavy` | Do lock-free reads behave differently from the mixed case? | Same seed and assignment as `hot-spread` | Same as `hot-spread` | expense, settlement, then four balances and four journal reads |
| `write-heavy` | Does write contention dominate? | Same seed and assignment as `hot-spread` | Same as `hot-spread` | four expenses, two settlements, one balances read |
| `large-group` | How do deep journals and wide memberships cost? | Two groups, sixteen users, all members of both; deep history on both | All workers round-robin those groups | Same four operations as `hot-spread` |
| `many-small` | How does a large group count behave before sharding? | Sixteen groups, two users, both members of every group; shallow history | All workers round-robin every group | Same four operations |

Environment overrides still apply. A scenario that needs more groups or users than the override supplies fails at parameter resolution. `SHAREWISE_BENCH_HOT_GROUPS` selects how many groups `multi-hot` pins, default 2, minimum 2, and must be less than the group count. `SHAREWISE_BENCH_HOT_WORKERS` selects how many workers `hot-spread` (and the read/write mixes that reuse its assignment) pin to the single hot group, default 2, minimum 2. A two-series scenario fails closed when concurrency cannot cover those pinned workers and at least one spread worker.

The report contains one series per label the scenario uses. `hot-spread`, `multi-hot`, `read-heavy` and `write-heavy` keep separate hot and spread series. `independent`, `large-group` and `many-small` use a single series. After the window, the client reads balances and the journal for one group in each series. Each read must return HTTP 200, and that group's revision must be strictly greater than its setup revision.

Warmup, duration and concurrency are environment-overridable. The coded defaults are a 60-second discarded warmup and a 180-second measured window, set after a `hot-spread` trial on this host: that window covers at least one group-attestation lifetime and tens of thousands of samples. Longer overrides remain valid; journal bodies grow with the window, so a multi-minute run is a deeper-history experiment as well as a longer sample. There is no throughput or latency target. The error ceiling is a validity check: a run that mostly fails is not a performance sample.

| Parameter | Default | Override |
| --- | --- | --- |
| Scenario | `hot-spread` | `SHAREWISE_BENCH_SCENARIO` / `--scenario` / `--run-all` |
| Groups | Scenario seed and scenario minimum | `SHAREWISE_BENCH_GROUPS` |
| Users | Scenario seed and scenario minimum (at least 2) | `SHAREWISE_BENCH_USERS` |
| Setup expenses on each independent group | 2 | `SHAREWISE_BENCH_SETUP_EXPENSES` |
| Setup settlements on each independent group | 1 | `SHAREWISE_BENCH_SETUP_SETTLEMENTS` |
| Setup expenses on each hot group | 8 | `SHAREWISE_BENCH_HOT_EXPENSES` |
| Setup settlements on each hot group | 4 | `SHAREWISE_BENCH_HOT_SETTLEMENTS` |
| Hot groups (`multi-hot`) | 2, minimum 2 | `SHAREWISE_BENCH_HOT_GROUPS` |
| Hot workers (`hot-spread` family) | 2, minimum 2 | `SHAREWISE_BENCH_HOT_WORKERS` |
| Concurrent workers | 4 | `SHAREWISE_BENCH_CONCURRENCY` |
| Discarded warmup | 60 seconds | `SHAREWISE_BENCH_WARMUP_SECONDS` |
| Measured window | 180 seconds | `SHAREWISE_BENCH_DURATION_SECONDS` |
| Measured error ceiling | 1 percent | `SHAREWISE_BENCH_MAX_ERROR_RATE` |

### D6 - The report describes the run and stays local

The launcher writes one JSON report per scenario under `deploy/.local/bench/` in the harness checkout, named `<scenario>.result.json`. `.local/` is already ignored. The report identifies the launcher (`compose`), the scenario name, the system-under-test Git revision, whether that tree was dirty, the resolved seed and timing parameters, and, for each scenario series, the request counts, error and timeout rate, throughput, and latency percentiles of the measured window. It does not include passwords, cookies, access tokens, attestation JWTs or invitation tokens. A dirty tree is recorded and does not by itself fail the run; it is not a clean-revision comparison. Image build and stack startup are outside the measured window.

Resource limits stay those of the system-under-test Compose files. The reference stack sets none. The launcher does not add a default CPU or memory cap, because an older checkout would not have that cap either.

## Failure behavior

Setup failure, an edge that does not become healthy, or a membership projection that does not become ready fails the run before any measured sample is reported as a result. The same is true of a non-positive duration, warmup or concurrency, or of a group or user count below its minimum. The partial report may still be written for diagnosis.

During the measured window, HTTP error responses, curl transport failures and client timeouts count toward the error rate. Any 2xx counts as a successful sample; expected create statuses such as 201 remain a smoke and E2E contract. Exceeding the ceiling fails the run. After the window, a single-threaded client reads balances and the group journal for one group in each series. Each read must return HTTP 200, and each group's revision must be strictly greater than the revision recorded at the end of setup. That check shows the group is still readable. It does not require an exact balance under concurrent writers; conservation remains the responsibility of the existing Finance tests. A failed run clears per-series `ok` as well as the top-level flag.

Financial revision tokens on the wire are 16-digit lowercase hexadecimal with a leading nibble `0-7`, matching Finance's canonical encoding of a nonnegative 64-bit revision.

The client container is removed on success and on failure. The disposable project and its volumes are removed unless the operator asks to keep them. The project name uses a dedicated `sharewise-local-bench` prefix, added to the destructive-cleanup allowlist, and distinct from the smoke prefix and from the long-lived local project. The launcher refuses a populated benchmark volume and refuses any project name outside that prefix.

## Scope

The implementation adds a Compose launcher and client beside the smoke, named scenario modules, the allowlist entry that makes their teardown safe, and daemon-free unit tests for project-name checks, sample accounting, assignment, mix and redaction. Those unit tests join the existing deployment-contract CI job because that job already discovers `deploy/tests`. The live benchmark does not. GitLab does not gain a Docker-in-Docker job, and `test-compose.sh` does not grow a benchmark mode.

No application module, schema, public route, credential rule, production image or smoke assertion changes. k3d and university K3s are later origins for the same style of client. This task does not add a cluster launcher. P9.1c remains the K3s feasibility gate. P9.4c remains the metrics stack. P9.4e remains the scaled comparison, including host resource and lock evidence. It reruns these named scenarios on the comparison host rather than reading a stored report. It may emphasize a subset per topology; P9.1a still ships the full catalog so later work does not invent a second harness.

An offline agent run once reported six frontend accessibility failures. They have not been reproduced locally, in CI or in production. The observation stays a watch item. This task does not assign it to an owner and does not treat it as a baseline defect.

## Acceptance tests

The live rows are local operator runs. The unit rows execute without a daemon and are the automated part of this task.

| Id | Setup | Action | Expected outcome |
| --- | --- | --- | --- |
| P91A-T01 | Deployment-contract unit tests, no Docker daemon. | Evaluate the smoke prefix, the long-lived local project, and a name outside `sharewise-local-bench`. | The launcher logic rejects each of them before any destructive command. |
| P91A-T02 | Recorded samples from setup, warmup and the measured window, plus a fixture report. | Summarize a run. | Only measured-window samples contribute to throughput, latency and error rate. Declared series stay separate. The report contains the scenario, revision, dirty flag, launcher and parameters, and no credential material. |
| P91A-T08 | Daemon-free scenario modules. | Resolve each named scenario and assign workers. | `hot-spread` and `multi-hot` pin hot workers; `independent`, `large-group` and `many-small` round-robin; `read-heavy` and `write-heavy` keep the hot-spread assignment with their documented operation lists. An unknown name is rejected before any Docker call. |
| P91A-T03 | A fake client container specification. | Choose the network attachment. | The container joins only the edge network of the project the launcher started. It is not the backend, frontend or database container. |
| P91A-T04 | A system-under-test directory other than the harness checkout. | Resolve Compose inputs and the report path. | Builds use that directory's `deploy/` files. The report is written in the harness checkout. Teardown targets only the allowlisted project the launcher created. |
| P91A-T05 | Disposable Compose stack from the approved revision, on a Docker-capable host. | Run the default benchmark to completion. | Setup is untimed, warmup is discarded, and the report separates hot and spread series. Sampled balance and history reads succeed with revisions above the setup revisions. The project and client container are gone afterward. |
| P91A-T06 | The same stack, with the measured client pointed at a closed route or a forced failure. | Exceed the error ceiling, or stop the edge before setup completes. | The run fails. No measured series is presented as a successful sample. A diagnostic report may remain. The stack is still removed. |
| P91A-T07 | Current harness, and a worktree of another Compose-capable revision. | Run the harness with that worktree as the system under test. | Images and configuration come from the worktree. The worktree does not need to contain the harness. The report records that worktree's revision. |

P91A-T05 through T07 are manual local evidence. They are not GitLab jobs. A green deployment-contract run covers T01 through T04 only.

## Deferred choices

k3d, a K3s origin for this client, in-process profiling, Micrometer or Prometheus collection, database `EXPLAIN` capture, checked-in timings, a latency service-level objective, browser-driven load, and an external CPU or memory cap imposed by the launcher. The cap can be reconsidered if same-machine runs prove too noisy; it would have to be applied outside the system-under-test Compose files so every revision in a series receives it. None of these is required to accept this task.
