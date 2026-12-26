# ChatGPT development workspace and review workflow

This guide explains how ShareWise's [AI-assisted development and QA process](ai-development-workflow.md) is carried out with **ChatGPT's web interface** and the project's GitHub review mirror. It covers the practical workspace handoff, Git patch exchange and connector-based review. Task requirements, test-case design, implementation gates and human acceptance are defined in the vendor-independent workflow.

**Prerequisite:** The [ShareWise development environment](../development.md) is working locally, and you can commit and push to the authoritative university GitLab repository. ChatGPT's hosted container is a separate, temporary development environment.

## 1. Prepare the ChatGPT Project

Create a **ChatGPT Project** (for example, `MIN-FAVS`) and add the reusable build-toolchain files to its **Sources**. Project files provide shared reference material across task conversations; they are not a writable Git checkout. Keep task-specific repository archives in their respective conversations, where the intended baseline is unambiguous.

![The ChatGPT Project's Sources tab holds reusable development inputs.](assets/chatgpt-project-sources.png)

## 2. Supply the offline toolchain

ChatGPT's hosted container is ephemeral, and the available shell environment is network-isolated. Tools, workspace files and Git history may disappear between sessions. Connector access to GitHub does not provide shell access to Maven/npm downloads. A source archive plus the **offline toolchain handoff** supplies a reproducible workspace.

On a connected Linux x86-64 development environment, run:

```sh
scripts/create-offline-handoff.sh pack
```

By default, the repository script prepares and verifies both Maven and npm dependencies, producing five handoff files:

```text
.offline-handoff-cache/
├── sharewise-offline-deps-linux-x64.tar.gz
├── sharewise-offline-deps-linux-x64.tar.gz.sha256
└── toolchains/
    ├── OpenJDK25U-jdk_x64_linux_hotspot_*.tar.gz
    ├── apache-maven-3.10.0-bin.zip
    └── node-v24.*-linux-x64.tar.xz
```

![The five handoff files in the devcontainer's Git-ignored offline cache.](assets/devcontainer-offline-cache.png)

For backend-only or frontend-only tasks, use `pack --deps maven` or `pack --deps node`, respectively. These produce smaller handoffs requiring only the selected dependencies and vendor toolchains. The Maven selection tracks every reactor POM and the wrapper descriptor; an artifact addition, removal or POM change requires a refreshed Maven bundle but does not invalidate the npm-only bundle. Transfer the matching dependency archive, its `.sha256` file, and the original vendor archives listed in `manifest/toolchain-files.txt`. See the [offline handoff instructions](../development.md#portable-offline-dependency-handoff) for filenames and commands, and the [offline development skill](https://github.com/frederik-hoeft/custom-skills/blob/main/dev/java-nextjs-offline.skill) for selection-aware workspace setup and verification.

Reuse a handoff while its selected dependency descriptors and toolchain versions remain unchanged. Regenerate and replace the matching artifacts together when those inputs change; do not mix handoff generations. Supply the project source ZIP separately.

## 3. Supply an exact source baseline

The **university GitLab** is authoritative for commits and merges. The public [GitHub repository](https://github.com/frederik-hoeft/min-favs-sharewise) is a push mirror used for convenient source downloads and review pull requests. Allow time for mirror replication after pushing to GitLab.

On the intended mirrored branch, choose **Code → Local → Download ZIP** and attach that source ZIP to the task conversation. A GitLab source archive is also suitable.

![Select the intended branch, then Code and Download ZIP on the public mirror.](assets/github-download-branch-zip.png)

State the branch and commit that the archive represents. ZIP files contain the tracked source, but no `.git` history, build caches or secrets. The agent reconstructs a clean local Git baseline and creates a separate task branch. For follow-up work, supply accepted patches **in order** or a fresh archive of the current approved branch; do not combine incompatible baselines.

## 4. Start and run a task conversation

Use a fresh ChatGPT conversation for each independent implementation task. Reuse its conversation for design feedback and subsequent patches to the same task. For independent merge-request review, start a separate conversation with a fresh reviewer agent.

An initial task instruction can be:

```text
Use https://github.com/frederik-hoeft/custom-skills/blob/main/dev/local-development.skill and https://github.com/frederik-hoeft/custom-skills/blob/main/dev/java-nextjs-offline.skill to prepare an offline local workspace for the attached source archive. Onboard yourself with the repository, read the AGENTS.md, /docs and development guidelines, then validate the unchanged baseline before making changes. It is crucial that you understand the overall project architecture, goals, dependencies, and data flow. Follow docs/development/ai-development-workflow.md for architectural specification, test design, phased implementation and human review gates. Before substantial repository work, pay close attention to repository-specific guidelines, read the repository's AGENTS.md and follow its instructions for selecting and loading applicable skills.

[Describe this task, constraints and requested deliverables.]
```

The [local-development skill](https://github.com/frederik-hoeft/custom-skills/blob/main/dev/local-development.skill) covers baseline reconstruction, task branches and incremental patches. The offline skill handles toolchain extraction, cached dependency resolution and build verification. The agent reports the baseline build/test results before changing the source.

The [general development workflow](ai-development-workflow.md) governs task discussion, `specification.md`, `plan.md`, implementation and acceptance. ChatGPT conversations are the discussion and delivery medium; the Git branch and approved documentation remain the durable task record.

For a substantial task with an approved specification and plan, the maintainer can explicitly select the [autonomous implementation extension](ai-development-workflow.md#autonomous-implementation-extension). Agree on the stop points and any exception permitting local execution before upstream patch application. For example, after approving both task artifacts:

```text
Use the autonomous implementation extension for this approved plan. Publish a reviewed, verified incremental patch and phase report before continuing to the next phase. Stop at the human gates recorded in the plan, including any external code-generation handoff and aggregate implementation acceptance before documentation. Ask for approval before material changes to the agreed scope or architecture. Do not merge or mark the backlog complete without final authorization.
```

Without explicit authorization, use the default gated workflow.

## 5. Apply and review ChatGPT patches

The task agent exports a downloadable `.patch` file against the agreed baseline or the last accepted state (the preceding published checkpoint during authorized autonomous execution). Download the patch and review its contents while staging the changes, before committing. [Fork](https://git-fork.com/) supports **Repository → Apply Patch…**, diff review and selective staging.

![Fork's Repository menu contains Apply Patch.](assets/fork-apply-patch.png)

![Reviewing unstaged and staged changes before committing.](assets/patch-staging-review.png)

The equivalent CLI sequence is:

```sh
git status --short
git apply --check /path/to/change.patch
git apply /path/to/change.patch
git diff --check
git diff
git add -p
git diff --cached --check
git diff --cached
# Run relevant tests, then commit and push accepted changes.
```

New files require explicit staging. If a patch fails to apply cleanly, verify the baseline and request a corrected patch; do not force incompatible hunks. Tell the task agent about locally adjusted or rejected changes so subsequent patches match the actual accepted state.

ChatGPT's hosted container cannot run Docker or k3d. Run the relevant Maven/npm checks inside that workspace, then run disposable k3d smoke (`./deploy/scripts/test-k3d.sh`) and any staging Flux diagnosis from the Dev Container as described in the [deployment guide](../../deploy/README.md). The [AI-assisted workflow](ai-development-workflow.md#6-perform-local-deployment-smoke-and-manual-acceptance) owns the local smoke gate.

If ChatGPT's container resets, reconstruct it from the saved source ZIP and accepted patches, or provide a new archive of the current branch. Downloadable artifacts and committed Git changes are the durable handoff.

### Autonomous patch exchange and recovery

The agent publishes each reviewed phase as a separately downloadable incremental patch, together with its self-review record and validation report. Maintain an ordered manifest containing the patch filename, intended commit message, SHA-256 digest, predecessor tree and resulting tree. Local commit IDs may differ from those on GitLab because the archive contains no Git history; matching Git tree IDs establish that the tracked source contents match. Record the upstream baseline commit separately when known.

The agent verifies each patch against its predecessor using a disposable Git index or checkout. Start from the recorded predecessor tree. For a binary Git diff, verify the digest with `sha256sum`, check with `git apply --check`, apply and stage the full patch (for example, with `git apply --index`), then compare `git write-tree` to the expected resulting tree. For a format-patch with commit metadata, verify the digest, use `git am` in a disposable checkout, and compare `git rev-parse HEAD^{tree}`. Verification occurs before publication, not only when the maintainer later integrates the changes. A handoff archive may bundle the exact ordered patches and manifest, but does not replace incremental review.

Download the artifacts and retain the original source ZIP. At each agreed human gate, apply the patches in order on the authoritative task branch, review and commit each increment, then run the required checks on that integrated revision. Send any locally modified patch, generated diff or fresh source archive back to the agent. Do not stack further patches on a different source tree merely because their hunks appear to apply.

After a container reset, reconstruct the exact supplied archive, verify the patch digests and replay the published checkpoints in order, checking their resulting trees. Resume only from the last verified checkpoint. If artifacts are missing or the maintainer rebased the branch, obtain an exact replacement baseline and reconcile the pending changes. Do not reconstruct lost implementation from summaries. Keep the original local baseline unchanged and distinguish local self-reviewed commits from upstream commits, human acceptance and merge authorization.

If execution stops before the next human gate, the agent reports the last published checkpoint, the remaining work and any blocker. It does not claim uncompleted work will continue outside the active turn.

## 6. Review through the GitHub connector

Once the branch has passed local review and mirrored to GitHub, open a **review-only pull request** against the appropriate mirrored base. Connect GitHub to ChatGPT, then use a fresh reviewer conversation to examine the whole change.

![The GitHub connector enables PR analysis and inline comments.](assets/chatgpt-github-plugin.png)

For example:

```text
Review https://github.com/frederik-hoeft/min-favs-sharewise/pull/<number> using the GitHub connector. Read the task requirements, architecture and complete diff, follow the affected call paths, and review correctness, authorization, concurrency, failure handling, maintainability and test coverage. Leave specific, actionable inline comments for warranted findings, distinguishing confirmed defects from optional improvements. Do not implement or merge.
```

Bring findings back to the original task conversation, assess them with the task agent and apply accepted fixes as incremental patches. Push each accepted revision to GitLab, wait for the GitHub mirror, and have the reviewer recheck the current commit. The **human acceptance gate** in the [general workflow](ai-development-workflow.md) determines when the branch can be merged through GitLab.
