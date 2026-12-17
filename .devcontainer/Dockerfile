FROM mcr.microsoft.com/devcontainers/java:25-trixie

# Needed by setup-shell.sh when fetching the shared shell dotfiles.
RUN apt-get update && apt-get install -y --no-install-recommends wget python3 vim \
    && rm -rf /var/lib/apt/lists/*

# Docker initializes named volumes from these directories on first use.
# Make sure the non-root workspace user owns the Maven, npm and Zsh history volumes.
USER vscode
RUN mkdir -p ~/.m2 ~/.npm ~/.local/share/zsh-history
# install Grok Build TUI for the non-root workspace user
RUN curl -fsSL https://x.ai/cli/unified/install.sh | bash
# workaround currently needed for internal TeachxAI accounts / doesn't work yet with the unified Grok Build/Cursor version
RUN /home/vscode/.local/bin/grok update --legacy-stable
USER root

# Keep Grok's runtime out of the image's read-only layers; overlayfs cannot rename them.
ENV GROK_AGENT_HOST_RUNTIME_DIR=/home/vscode/.local/state/grok-runtime
