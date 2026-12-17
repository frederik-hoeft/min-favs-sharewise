# Persist Grok Build state across Dev Container rebuilds

**Status:** Approved architectural solution for the `grok-home` Dev Container volume. Implementation follows this contract without a separate plan document.

**Related documents:** [development environment](../../../development.md), [AI development workflow](../../../development/ai-development-workflow.md), branch `tooling/install-grok-build`.

## Goal

A developer who signs in to Grok Build inside the ShareWise Dev Container keeps that login, conversation history, memory, settings and related CLI state when the container is rebuilt. Today that state lives only in the container filesystem at `~/.grok` and is discarded with the container. Maven caches, npm caches, Zsh history and PostgreSQL already survive rebuilds through named Docker volumes; Grok should follow the same persistence model.

## Architectural solution

### Why the whole Grok home is the volume

Grok treats `$GROK_HOME` (default `~/.grok`) as one home: credentials (`auth.json`), sessions, memory, `config.toml`, trusted folders, plugins, worktrees, logs, the installed CLI and its extracted runtime. Several of those files are replaced atomically (for example `auth.json` with a `.commit.lock`). The Zsh history setup already showed that pointing a tool at a symlink in `$HOME` is unsafe when the tool saves by copy-and-replace. Per-file mounts and a split between “image binaries” and “volume data” via `GROK_HOME` would recreate that class of failure, and Grok does not document a supported split between install prefix and data directory.

The Dev Container therefore mounts one named Compose volume at the default home:

| Volume | Mount | Survives rebuild |
| --- | --- | --- |
| `maven-cache` | `/home/vscode/.m2` | Maven cache |
| `npm-cache` | `/home/vscode/.npm` | npm cache |
| `zsh-history` | `/home/vscode/.local/share/zsh-history` | Zsh history file |
| `postgres-data` | `/var/lib/postgresql` | Development database |
| **`grok-home`** | **`/home/vscode/.grok`** | **Grok Build home** |

`GROK_HOME` stays unset, so Grok continues to use `~/.grok`. The workspace user owns the directory in the image, matching the Maven, npm and Zsh history volumes. Compose mounts the volume when the container starts, after the image has been built. Docker copies the image’s `~/.grok` into an empty volume on first use, which seeds the Dockerfile-installed CLI (including the current `--legacy-stable` workaround) without a setup-script migration. Rebuilding the image does not write into an existing `grok-home` volume.

### Overlayfs runtime directory

Grok extracts a host runtime under `~/.grok/runtime`. That path is a named volume, so it is a normal filesystem and overlayfs cannot block renames there. The image does not set `GROK_AGENT_HOST_RUNTIME_DIR`; runtime stays on `grok-home` with the rest of the home.

### What the volume retains besides login state

Because the mount covers the whole home, a later `grok update` inside the running container also persists. After the volume exists, a Dockerfile change to the installed Grok version is hidden until the developer runs `grok update` or deletes `grok-home`. The image rebuild itself cannot clobber that volume. That is the same first-init-wins rule as `maven-cache` and `npm-cache`. Login and session continuity take priority over forcing the image layer’s CLI onto an already-initialized volume.

### First rebuild after introducing the volume

State already written into the current container’s writable layer is not on `grok-home`. The first rebuild that adds the volume initializes it from the image (installed CLI, no developer `auth.json`). The developer signs in once more. Every later rebuild that keeps named volumes preserves that home.

### Rejected alternatives

- **Host bind of the developer’s own `~/.grok`:** the Linux container CLI and a Windows or macOS host CLI cannot share one home; the repository already persists toolchain state in named volumes, not host paths.
- **`GROK_HOME` pointed at a data-only volume while binaries stay in the image:** unsupported split; `grok update` and the managed install path (`$GROK_HOME/bin/grok`) would diverge from `~/.local/bin/grok`.
- **Volume only for `sessions/` and `memory-v2/`:** leaves `auth.json`, `config.toml`, trusted folders and plugins ephemeral; `auth.json` cannot be a named volume.

## Scope

**In scope:** named `grok-home` volume; image ownership of `/home/vscode/.grok`; removal of `GROK_AGENT_HOST_RUNTIME_DIR`; developer-guide description of the volume, first-rebuild re-login, and how to reset Grok state; manual rebuild acceptance.

**Out of scope:** changing how Grok is installed; sharing one Grok home across multiple checkouts; persisting VS Code UI or other CLI state; Git or GitHub CLI verification (a later step on this branch); product code, CI jobs or Maven/npm tests.

## Invariants

1. After a Dev Container rebuild that keeps named volumes, `/home/vscode/.grok` is the `grok-home` volume and is writable by `vscode`.
2. Files Grok writes there after first volume initialization remain across rebuilds, including `auth.json`, `sessions/`, `memory-v2/` and `config.toml`.
3. An empty `grok-home` is seeded from the image’s `~/.grok`, so `grok` is on `PATH` and runnable without a second install step.
4. Deleting `grok-home` and rebuilding restores the image-installed CLI and clears developer Grok state.
5. The Grok home is not bind-mounted from the host and is not committed to the repository.

## Failure behavior

- A volume that Docker cannot mount fails container start; there is no fallback to an ephemeral `~/.grok`.
- A volume left owned by `root` from a mistaken image layer prevents Grok from writing `auth.json` (mode `0600`); ownership is established in the image as `vscode` before first volume initialization.
- Removing the volume is destructive and is the documented reset path, parallel to removing `postgres-data`. Docker refuses `docker volume rm` while a container, including a stopped one, still references the volume; the reset removes the Compose containers without `-v` first.

## Acceptance criteria and test cases

Manual Dev Container rebuilds are the evidence. Automated Maven, frontend and Compose production-stack tests do not exercise `.devcontainer/` volumes.

| ID | Setup | Action | Expected outcome | Verification |
| --- | --- | --- | --- | --- |
| GH-T01 | Empty `grok-home` (new volume or after the [named-volume reset](../../../development.md#named-volumes)) | Build and start the Dev Container | `grok` runs; `~/.grok` is the named volume, owned by `vscode`; no developer `auth.json` yet | `grok --version`; `docker inspect` mount; `ls -ld ~/.grok` |
| GH-T02 | Container from GH-T01; developer signed in; a session and a memory note exist | Rebuild the container, keeping named volumes | Same `auth.json`, session directory and memory files; `grok` still runs without a new login | File identity (content or checksum) of `auth.json` and a chosen session/memory path before and after |
| GH-T03 | Populated `grok-home` | Remove the Compose containers without `-v`, delete only `grok-home`, and rebuild | Image-seeded CLI; previous `auth.json` and sessions absent | `test ! -f ~/.grok/auth.json`; `grok --version` |
| GH-T04 | Running container | Confirm `GROK_AGENT_HOST_RUNTIME_DIR` is unset and runtime lives under `~/.grok` | No overlayfs workaround env; runtime on the volume | `echo ${GROK_AGENT_HOST_RUNTIME_DIR-}` empty; runtime path under `~/.grok` |

## Open questions and deferrals

- None that block this design. Git/`gh` CLI verification stays a separate step after this volume change is approved and implemented.
