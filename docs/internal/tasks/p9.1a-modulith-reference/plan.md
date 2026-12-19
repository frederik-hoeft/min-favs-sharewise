# P9.1a - Implementation plan

**Status:** Approved. Follows the approved [specification](specification.md) and the [AI development workflow](../../../development/ai-development-workflow.md). On 2026-12-18 the maintainer authorized autonomous execution of Phases A–D with the documented self-review workflow and a local commit after each phase. H1 live evidence, Phase E documentation, and H2 acceptance remain human gates. Do not merge to `main` or open a pull request unless the maintainer asks.

The implementing agent works on the GitLab task branch that mirrors to GitHub. One phase is one commit. Maintainer checkboxes stay unchecked until the maintainer accepts that gate. Agent-verified checkpoints are recorded in the phase notes.

## How to execute a phase

Before editing, read [AGENTS.md](../../../../AGENTS.md), the [engineering-quality skill](../../../../.agents/skills/engineering-quality/SKILL.md), and the specification sections named by the phase. Read the [documentation skill](../../../../.agents/skills/documentation/SKILL.md) before Phase E. Read the files the phase names. Do not start the next phase because its shape is predictable.

Stay inside the phase's file list. The benchmark must not change application behavior, the production Compose services, the smoke, or CI's job graph. In particular, do not modify:

- `deploy/scripts/api-http-smoke.py` and `deploy/scripts/test-compose.sh`
- `deploy/compose.yaml` and every production Dockerfile
- `.gitlab-ci.yml`, the image release scripts, and backend or frontend source

Do not insert into `groups.users` or any other table. Registration publishes the user, and group creation and invitation redemption already reconcile a missing caller. A `503 group_identity_unavailable` fails setup. It is not a signal to seed SQL. Copy the smoke's public session and Finance request shapes, not its database fixture.

Daemon-free tests are the agent's gate. Live Compose runs are the maintainer's gate. Never report T05–T07 as passed from a fake transport or from a run that did not happen.

From the repository root, the usual checks are:

```bash
python3 -m unittest discover -s deploy/tests -p 'test_bench_*.py' -v
python3 -m unittest discover -s deploy/tests -p 'test_cleanup.py' -v
python3 scripts/ci/check-script-modes.py
git diff --check
```

When Python, Bash, Git, Nginx, OpenSSL and `envsubst` are available, also run `python3 -m unittest discover -s deploy/tests -p 'test_*.py' -v`. If a prerequisite is missing, record which command did not run. Do not weaken a test to avoid it. A new shell script needs a shebang and Git mode `100755` (`git update-index --chmod=+x`).

Load new Python modules from their file path with `importlib`, as `deploy/tests/test_api_http_smoke.py` does. Add no dependency to `requirements` or the frontend.

## H0 - Plan approval

- [x] Maintainer approves this plan against the specification. Implementation stays stopped until that approval is recorded here.

## Phase A - Measurement summary

**Covers:** D2, D5 defaults, D6 report fields, the validity rules in the specification's failure section, P91A-T02.

**Create:** `deploy/bench/summary.py`, `deploy/tests/test_bench_summary.py`.

**Do not create** the HTTP client, Docker image, or launcher in this phase.

The module is pure. It parses the specification's environment overrides, rejects a non-positive duration, warmup or concurrency, and rejects group or user counts below the stated minima. Defaults match the specification table. It classifies samples as setup, warmup or measured. Throughput, latency and error rate use only measured samples. Compute p50, p95 and p99 by nearest rank on the ascending measured latencies, and name that method in the report. An empty measured series is a failed run, not a zero latency. Successful requests divided by the measured duration are the throughput. HTTP errors and timeouts are errors and are not successes. Hot-group and spread samples stay in separate series.

The report object contains `launcher`, the system-under-test revision, the dirty flag, the resolved parameters, and those two series. `redact` removes passwords, cookies, access tokens, attestation JWTs and invitation tokens from the serialized JSON. The test plants each of those strings and asserts that the serialized report does not contain them.

**Gate A:** The new unit module passes. No other tree is modified. Stop for review.

Suggested commit: `P9.1a-A: Add benchmark summary accounting`

**Agent-verified A (2026-12-18):** `deploy/bench/summary.py` and `deploy/tests/test_bench_summary.py` added. `python3 -m unittest discover -s deploy/tests -p 'test_bench_summary.py' -v` passed 9 tests. `git diff --check` and `python3 scripts/ci/check-script-modes.py` passed. Full `deploy/tests` is expected to fail in this host environment; it is not this phase's gate. Self-review: no remaining findings. Maintainer checkbox stays unchecked.

## Phase B - Launch decisions and cleanup allowlist

**Covers:** D4, D6 teardown, P91A-T01 and P91A-T04.

**Create:** `deploy/bench/launch.py`, `deploy/tests/test_bench_launch.py`.

**Modify:** `deploy/scripts/cleanup.sh`, `deploy/tests/test_cleanup.py`.

`launch.py` owns the decisions. The later shell must call it rather than reimplement them.

- The default project is `sharewise-local-bench`. `SHAREWISE_COMPOSE_BENCH_PROJECT` may select another name only when it matches `^sharewise-local-bench[a-z0-9_-]*$`. Reject the smoke prefix, `sharewise-local`, and any other name before a destructive command is possible.
- The system-under-test directory defaults to the repository that contains the harness. Compose files come from `<sut>/deploy`. The report directory is `<harness>/deploy/.local/bench`, even when the system under test is a different checkout.
- The client network is the Compose network labeled `com.docker.compose.network=edge` for the project the launcher started. The planned container is not the backend, frontend or database container, and it is not attached to the `data` network.
- Teardown names only that allowlisted project. It does not invoke the system-under-test's `cleanup.sh`.

In `cleanup.sh`, extend `is_test_project` with a second alternative for the bench prefix. Do not replace the smoke pattern and do not widen it to every `sharewise-local-` name. Keep the rejection of the local project name. Update the `tests` usage line so it names both prefixes. Existing cleanup tests must stay valid. Add tests that `cleanup.sh test sharewise-local-bench --yes` is accepted, that `sharewise-local-other` is rejected, and that a rejected name records no Docker call.

**Gate B:** `test_bench_launch.py` and `test_cleanup.py` pass, and `git diff --check` is clean. Stop for review.

Suggested commit: `P9.1a-B: Restrict benchmark project teardown`

**Agent-verified B (2026-12-18):** `launch.py` owns project, path, edge-network and teardown decisions. `cleanup.sh` admits the bench prefix beside the smoke prefix and still rejects `sharewise-local-other` and the local project. `python3 -m unittest discover -s deploy/tests -p 'test_bench_*.py' -v` and `test_cleanup.py` passed. `git diff --check` passed. Self-review: no remaining findings. Maintainer checkbox stays unchecked.

## Phase C - Workload driver

**Covers:** D3 session boundary, D5 setup and measured mix, the post-window revision check. P91A-T02's window rule is exercised again through this driver.

**Create:** `deploy/bench/workload.py`, `deploy/tests/test_bench_workload.py`.

The driver accepts an injected transport. Unit tests use a scripted fake. They do not open sockets, start Docker, or import `api-http-smoke.py`.

Setup, all untimed:

1. Register the configured users through the public IAM session flow and retain access tokens. Do not put registration inside the measured window.
2. Create the configured groups, invite and redeem so every user is a member, and attest group membership.
3. Poll `GET /api/finance/v1/groups/{groupId}/actors` until every expected member is `active` or the setup timeout elapses. `409 finance_group_not_ready` is a retry, not a measured error.
4. Create the configured setup expenses and settlements. Read the top-level `revision` on the balance or journal body and store it per group.

Measured window, after discarded warmup:

- Each iteration creates an expense, creates a settlement, reads current balances, and reads the group journal.
- Expense bodies use `splitStrategy: "equal"` and the admitted `participantIds`, in the shape already sent by the smoke.
- Settlement bodies use `senderId`, `recipientId` and a positive `amountMinor` for two distinct admitted members, matching `SettlementRequests.Create`.
- One worker stays on the hot group when concurrency is at least two. The others round-robin the remaining groups. A single worker alternates and the report still separates the series.
- Finance calls send the group attestation. Refresh an access token only when the existing session contract requires it.

After the window, one untimed read of balances and one of the group journal, for the hot group and one independent group, must return HTTP 200. Each top-level `revision` must match `[0-7][0-9a-f]{15}` and parse as a hexadecimal integer strictly greater than that group's setup revision. Any other outcome fails the run. The check does not recompute balances.

A transport failure during setup fails the run before a measured series can be reported as successful. Measured HTTP errors and timeouts feed the Phase A error rate. Above the ceiling, the run fails.

**Gate C:** The workload tests pass without a daemon, and the smoke file is unmodified (`git diff -- deploy/scripts/api-http-smoke.py` is empty). Stop for review.

Suggested commit: `P9.1a-C: Drive the benchmark through a fake transport`

**Agent-verified C (2026-12-18):** `workload.py` drives setup, discarded warmup, the finance mix and the post-window revision check through an injected transport. `python3 -m unittest discover -s deploy/tests -p 'test_bench_*.py' -v` passed 25 tests. `git diff -- deploy/scripts/api-http-smoke.py` is empty. Self-review: no remaining findings. Maintainer checkbox stays unchecked.

## Phase D - Launcher and client container

**Covers:** D3, D4 and D6 wiring, P91A-T03. The live rows remain unclaimed.

**Create:** `deploy/bench/client.py`, `deploy/bench/Dockerfile`, `deploy/scripts/bench-compose.sh`, `deploy/tests/test_bench_compose.py`.

**Do not modify** `test-compose.sh` or add a Compose service.

`client.py` is the container entrypoint. It adapts curl to the Phase C transport, using the smoke's rule that secrets travel on stdin and are not process arguments. It runs inside the client container. It does not use `docker compose exec`.

The image is local to this benchmark. Base it on a pinned Python tag, not `latest`, and include `curl`. Do not add the image to the release descriptor or to a GitLab publish job. The image's only job is to run `client.py` with the bench modules on `PYTHONPATH`.

`bench-compose.sh` is a thin wrapper:

- Call `launch.py` for the project, the system-under-test `deploy/` directory, the report path and the rejection of a bad project name. On rejection, exit before invoking the container CLI.
- Use `COMPOSE_FILE=compose.yaml` so the disposable stack ignores a local PostgreSQL port override. Refuse an existing `${project}_postgres_data` volume, as `test-compose.sh` does.
- Build and start with the system-under-test directory as the Compose project directory. Wait until the edge health response is UP. Startup time is not a sample.
- Discover the edge network by the Compose project and `com.docker.compose.network=edge` labels. Run a new container on that network only. Preserve the stack's public hostname for SNI and Host, connecting to the frontend service on port 443.
- Write the report under the harness checkout's `deploy/.local/bench/`. Remove the client container and, unless `--keep` was passed, the project and its volumes on every exit, including setup failure. Removal uses the current harness's allowlisted project, not the system-under-test's cleanup script.
- Accept `--sut DIR` and `--keep`. Default `--sut` to the harness repository.

`test_bench_compose.py` uses a fake container CLI, in the style of `test_cleanup.py`. Assert that a rejected project performs no Docker call, that the client invocation names the edge network and does not exec into `backend`, and that teardown's project is the bench project. Also assert the shell script's Git mode.

**Gate D:** The daemon-free bench and cleanup tests pass, script-mode check passes, and `git diff --stat` shows no application, smoke, Compose-service or CI-job edits. Stop for review. Do not claim a live benchmark.

Suggested commit: `P9.1a-D: Launch the benchmark client on the edge network`

**Agent-verified D (2026-12-18):** `client.py`, `deploy/bench/Dockerfile` and `bench-compose.sh` attach a dedicated client to the project edge network. `python3 -m unittest discover -s deploy/tests -p 'test_bench_*.py' -v` passed 29 tests; `test_cleanup.py` passed. `git diff --stat` has no application, smoke, Compose-service or CI-job edits. Live T05–T07 are unclaimed. Self-review: no remaining findings. Maintainer checkbox stays unchecked.

## Phase F - Named scenarios

**Covers:** D7, P91A-T02 report `scenario` field, P91A-T08.

**Create:** `deploy/bench/scenarios/` modules (`hot_spread`, `independent`, `multi_hot`, `read_heavy`, `write_heavy`, `large_group`, `many_small`) and `deploy/tests/test_bench_scenarios.py`.

**Modify:** `workload.py`, `summary.py`, `client.py`, `Dockerfile`, `bench-compose.sh`, `launch.py` as needed for `--scenario` / `SHAREWISE_BENCH_SCENARIO`, `test_bench_workload.py`, `test_bench_compose.py`, `test_bench_summary.py`.

Shared driver, transport and Compose stay in the existing modules. Each scenario file exports name, seed, assignment, iteration operations and series labels. Default `hot-spread` preserves today's mix. An unknown name fails in `launch.py` before Docker. Post-window checks one group per declared series.

**Gate F:** `python3 -m unittest discover -s deploy/tests -p 'test_bench_*.py' -v` passes. Smoke and application trees are unmodified.

Suggested commit: `P9.1a-F: Add named benchmark scenarios`

**Agent-verified F (2026-12-18):** Named catalog under `deploy/bench/scenarios/` with shared driver, `--scenario` / `SHAREWISE_BENCH_SCENARIO`, and daemon-free T08. `python3 -m unittest discover -s deploy/tests -p 'test_bench_*.py' -v` passed 44 tests; `test_cleanup.py`, `check-script-modes.py` and `git diff --check` passed. A 180-second `hot-spread` edge run completed `ok: true` with zero measured errors (7648 hot / 22992 spread successes). Coded defaults are warmup 60s and duration 180s. Self-review findings below. Maintainer checkbox stays unchecked.

Self-review:

- **High — expired group attestations:** 120-second membership JWTs made a 10-minute run report ~80% HTTP errors. Disposition: reacquire on `attestation_required` / `invalid_attestation` through the public issuance endpoint; recovery is untimed. Regression: `test_expired_attestation_is_reissued` and the 180-second live run.
- **High — settlement caller was not a party:** workers above index 1 posted settlements between users 0 and 1 and received 403. Disposition: the calling session is the sender. Regression: workload happy-path asserts the bearer is a party; 180-second live run had zero errors.
- **High — post-window skipped 401 recovery:** a clean measured window still failed the revision check. Disposition: post-window reads go through `_authed`. Regression: 180-second live run exited 0.
- **Medium — seed below a scenario minimum spun Compose:** `launch.py` now resolves parameters before any Docker call. Regression: `test_seed_below_scenario_minimum_makes_no_docker_call`.

## Follow-up - Per-scenario reports and `--run-all`

**Modify:** `launch.py`, `bench-compose.sh`, `test_bench_compose.py`, `test_bench_launch.py`, the specification D6/D7 wording.

Reports land at `deploy/.local/bench/<scenario>.result.json`. `--run-all` re-invokes the launcher once per catalog name; `--keep` applies only to the last child.

**Gate:** `python3 -m unittest discover -s deploy/tests -p 'test_bench_*.py' -v` passes. Smoke and application trees are unmodified.

Suggested commit: `P9.1a: Name reports after the scenario and add --run-all`

## H1 - Live evidence

The agent stops here. The maintainer runs these on a Docker-capable host, from the harness checkout, and records the revision, command and result in this plan. A missing run is not a pass. Daemon-free T08 is the Phase F gate.

**Agent live debug (2026-12-18):** Compose projects are `sharewise-local`, `sharewise-local-smoke*` and `sharewise-local-bench*`. A shortened edge run (`GROUPS=2`, `USERS=2`, `CONCURRENCY=2`, `WARMUP_SECONDS=5`, `DURATION_SECONDS=15`) completed with `ok: true`, zero errors, separate hot/spread series, and teardown of `sharewise-local-bench`. Default-duration T05 remains the maintainer row. The client copies `/out/result.json` with `docker cp` because a bind mount from the devcontainer is not a daemon-host path.

- [x] **P91A-T05.** `deploy/scripts/bench-compose.sh` with the defaults (scenario `hot-spread`) reaches a successful report. Hot and spread series are separate, setup and warmup are absent from them, and the sampled revisions are greater than the setup revisions. The project and client container are gone afterward.
- [x] **P91A-T06.** A forced measured failure, or an edge stopped before setup completes, fails the run and does not present a successful series. The stack is still removed.
- [x] **P91A-T07.** A second checkout is passed as `--sut`. Its Compose files are the ones built. That checkout does not contain the harness. The report records its revision.
- [x] Remaining catalog names (`independent`, `multi-hot`, `read-heavy`, `write-heavy`, `large-group`, `many-small`) each complete at least once at a short or intermediate duration.
- [x] `deploy/scripts/test-compose.sh` still passes against the same revision. The benchmark did not change the smoke.

## Phase E - Steady-state documentation

Start only after H1 is accepted. Read the documentation skill. The maintainer asked for a dedicated guide under `docs/development/` as the authoritative operator document, with short pointers from the development index and [deploy/README.md](../../../../deploy/README.md). Cover what `bench-compose.sh` runs, that it is outside CI, that reports stay in ignored `deploy/.local/bench/<scenario>.result.json`, how `--scenario` / `--run-all` / `--sut` select work, and the Docker-outside-of-Docker constraint in the same terms as the smoke: the client joins the edge network because the devcontainer does not share the daemon host's loopback. Do not restate domain journeys, invariants or the task plan. Do not edit architecture documents unless a sentence there is now false.

Then set this plan's phase record and leave final acceptance unchecked until the maintainer confirms the docs.

**Gate E:** `git diff --check` is clean, links resolve, and the development guide describes the launcher that H1 actually ran.

Suggested commit: `P9.1a-E: Document the modulith benchmark`

**Agent-verified E (2026-12-18):** Added [docs/development/benchmark.md](../../../development/benchmark.md) and linked it from the development index, `docs/development.md` and `deploy/README.md`. `git diff --check` is clean. Maintainer checkbox stays unchecked.

## Follow-up - Independent review

See [follow-up.md](follow-up.md). Implements the agreed PR #64 dispositions: worker failure propagation, per-worker sessions, fail-closed assignment, two hot-spread writers, launcher hardening, and a backlog item for journal pagination. Unique project names, image-cache flags and legacy `p26ab-*` cleanup names stay deferred.

## H2 - Acceptance

- [x] Maintainer accepts the branch against the specification: daemon-free tests, H1 results, unchanged smoke, and the README. Independent review and merge to `main` are separate later decisions. The agent does not merge.
