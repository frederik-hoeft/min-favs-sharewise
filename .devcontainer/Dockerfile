FROM mcr.microsoft.com/devcontainers/java:25-trixie

# Needed by setup-shell.sh when fetching the shared shell dotfiles.
RUN apt-get update && apt-get install -y --no-install-recommends wget python3 python3-yaml vim curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

# Pinned k3d, kubectl, sops, age, flux, helm and cmctl clients; versions live in deploy/k3d/versions.env.
COPY deploy/k3d/versions.env deploy/k3d/install-clients.sh /tmp/sharewise-k3d/
RUN bash /tmp/sharewise-k3d/install-clients.sh /tmp/sharewise-k3d/versions.env \
    && rm -rf /tmp/sharewise-k3d
# Docker initializes named volumes from these directories on first use.
# Make sure the non-root workspace user owns the Maven, npm, Zsh history, Grok home and GitHub CLI volumes.
USER vscode
RUN mkdir -p ~/.m2 ~/.npm ~/.local/share/zsh-history ~/.grok ~/.config/gh
# install Grok Build TUI for the non-root workspace user
RUN curl -fsSL https://x.ai/cli/unified/install.sh | bash
# workaround currently needed for internal TeachxAI accounts / doesn't work yet with the unified Grok Build/Cursor version
RUN /home/vscode/.local/bin/grok update --legacy-stable
USER root
