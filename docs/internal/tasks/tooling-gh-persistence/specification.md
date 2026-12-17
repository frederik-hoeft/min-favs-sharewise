# Persist GitHub CLI state across Dev Container rebuilds

**Status:** Approved architectural solution for the `gh-config` Dev Container volume.

**Related documents:** [development environment](../../../development.md), [Grok home volume](../tooling-grok-persistence/specification.md), branch `tooling/install-grok-build`.

## Goal

A developer who signs in to GitHub CLI (`gh`) inside the ShareWise Dev Container keeps that login and CLI settings when the container is rebuilt. That state lives in `~/.config/gh` and is discarded with the container filesystem. Maven caches, npm caches, Zsh history, Grok Build and PostgreSQL already survive rebuilds through named Docker volumes; GitHub CLI follows the same persistence model.

## Architectural solution

### Why the config directory is the volume

`gh` stores host tokens and settings under `$GH_CONFIG_DIR`, which defaults to `~/.config/gh` (`hosts.yml`, `config.yml`). It replaces those files atomically. The Zsh history setup already showed that pointing a tool at a symlink in `$HOME` is unsafe when the tool saves by copy-and-replace, so the volume is the directory rather than an individual file.

The binary stays at `/usr/bin/gh` from the Dev Container `github-cli` feature. Only the config directory needs to persist. `GH_CONFIG_DIR` stays unset, so `gh` continues to use `~/.config/gh`.

The Dev Container mounts one named Compose volume at that default path:

| Volume | Mount | Survives rebuild |
| --- | --- | --- |
| `maven-cache` | `/home/vscode/.m2` | Maven cache |
| `npm-cache` | `/home/vscode/.npm` | npm cache |
| `zsh-history` | `/home/vscode/.local/share/zsh-history` | Zsh history file |
| `grok-home` | `/home/vscode/.grok` | Grok Build home |
| `postgres-data` | `/var/lib/postgresql` | Development database |
| **`gh-config`** | **`/home/vscode/.config/gh`** | **GitHub CLI tokens and settings** |

The workspace user owns the directory in the image, matching the other home-directory volumes. Compose mounts the volume when the container starts, after the image has been built. Docker copies the image’s `~/.config/gh` into an empty volume on first use. Rebuilding the image does not write into an existing `gh-config` volume.

This image has no Secret Service, so `gh` stores credentials in `hosts.yml` on that volume. A keyring-backed token would not survive a rebuild; that storage is outside this image.

### Git config remains container-local

`~/.gitconfig` is not a named volume. VS Code copies host Git identity into the container and injects a per-container credential helper whose path includes a VS Code Server commit and a throwaway script under `/tmp`. A volume over `.gitconfig` would freeze that helper and hide the host copy. `user.name` and `user.email` continue to come from the host Git config on each create. `setup-shell.sh` continues to add `safe.directory = *`.

When `gh` is already authenticated from `gh-config`, `setup-shell.sh` runs `gh auth setup-git` so `git` HTTPS to GitHub uses the persisted token in the new container. When `gh` is logged out, the script leaves Git credentials alone and VS Code’s helper remains the GitHub path.

### First rebuild after introducing the volume

State already written into the current container’s writable layer is not on `gh-config`. The first rebuild that adds the volume initializes it from the image (empty config, logged out). The developer signs in once more. Every later rebuild that keeps named volumes preserves that config.

### Rejected alternatives

- **Host bind of the developer’s own `~/.config/gh`:** the Linux container CLI and a Windows or macOS host CLI cannot share one config; the repository already persists toolchain state in named volumes, not host paths.
- **Volume over all of `~/.config`:** would persist VS Code, fish and other tool state and hide image-provided config.
- **`GH_CONFIG_DIR` pointed at another path:** extra indirection; the default directory is the right mount.
- **Persist `~/.local/share/gh` (extensions) or `~/.ssh`:** not required for login continuity.

## Scope

**In scope:** named `gh-config` volume; image ownership of `/home/vscode/.config/gh`; `gh auth setup-git` from `setup-shell.sh` when already logged in; developer-guide description of the volume, first-rebuild re-login, and how to reset GitHub CLI state; manual rebuild acceptance.

**Out of scope:** changing how `gh` is installed; sharing one `gh` config across checkouts; persisting Git identity, SSH keys, gh extensions, or VS Code UI state; product code, CI jobs or Maven/npm tests.

## Invariants

1. After a Dev Container rebuild that keeps named volumes, `/home/vscode/.config/gh` is the `gh-config` volume and is writable by `vscode`.
2. Files `gh` writes there after first volume initialization remain across rebuilds, including `hosts.yml` and `config.yml`.
3. An empty `gh-config` is seeded from the image directory, so `gh` is on `PATH` and runnable without a second install step, and starts logged out.
4. Deleting `gh-config` and rebuilding clears developer GitHub CLI state.
5. The config directory is not bind-mounted from the host and is not committed to the repository.
6. `~/.gitconfig` remains container-local (host copy, VS Code helper and `setup-shell.sh`).

## Failure behavior

- A volume that Docker cannot mount fails container start; there is no fallback to an ephemeral `~/.config/gh`.
- A volume left owned by `root` from a mistaken image layer prevents `gh` from writing `hosts.yml` (mode `0600`); ownership is established in the image as `vscode` before first volume initialization.
- Removing the volume is destructive and is the documented reset path, parallel to removing `postgres-data`. Docker refuses `docker volume rm` while a container, including a stopped one, still references the volume; the reset removes the Compose containers without `-v` first.
- `setup-shell.sh` must not fail `postCreateCommand` when `gh` is logged out.

## Acceptance criteria and test cases

Manual Dev Container rebuilds are the evidence. Automated Maven, frontend and Compose production-stack tests do not exercise `.devcontainer/` volumes.

| ID | Setup | Action | Expected outcome | Verification |
| --- | --- | --- | --- | --- |
| GCLI-T01 | Empty `gh-config` (new volume or after the [named-volume reset](../../../development.md#named-volumes)) | Build and start the Dev Container | `gh` runs; `~/.config/gh` is the named volume, owned by `vscode`; logged out | `gh --version`; `gh auth status`; `docker inspect` mount; `ls -ld ~/.config/gh` |
| GCLI-T02 | Container from GCLI-T01; developer signed in with `gh auth login`; `hosts.yml` present | Rebuild the container, keeping named volumes | Same login without a new `gh auth login`; `hosts.yml` identity preserved | `gh auth status`; file identity of `hosts.yml` before and after |
| GCLI-T03 | Populated `gh-config` | Remove the Compose containers without `-v`, delete only `gh-config`, and rebuild | Previous `hosts.yml` absent; logged out | `test ! -f ~/.config/gh/hosts.yml`; `gh auth status` |
| GCLI-T04 | Logged in on the volume | Rebuild, keeping named volumes | GitHub.com credential helper is `gh auth git-credential` | `git config --global --get-regexp 'credential.*github'` |

## Open questions and deferrals

- None that block this design. Git identity, SSH keys and gh extensions stay outside this volume.
