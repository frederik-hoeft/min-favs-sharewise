# Disposable "simulated docker-host" for the P2.6c/d rehearsal (D12): the VM's OS release
# with its own Docker Engine at the VM's versions. Started only by rehearsal.sh, privileged,
# on a maintainer's own machine; never on university runners or the production host.
FROM ubuntu:26.04

# The versions found on the VM (docker-01). Update both together with the VM.
ARG DOCKER_VERSION=29.9.0
ARG COMPOSE_VERSION=5.6.0
# Docker's release signing key, as published in Docker's installation guide.
ARG DOCKER_SIGNING_FINGERPRINT=9DC858229FC7DD38854AE2D88D81803C0EBFCD88

RUN set -eux; \
    export DEBIAN_FRONTEND=noninteractive; \
    apt-get update; \
    apt-get install -y --no-install-recommends ca-certificates curl gnupg; \
    install -d -m 0755 /etc/apt/keyrings; \
    curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc; \
    test "$(gpg --show-keys --with-colons /etc/apt/keyrings/docker.asc | awk -F: '$1 == "fpr" { print $10; exit }')" \
        = "$DOCKER_SIGNING_FINGERPRINT"; \
    . /etc/os-release; \
    printf 'Types: deb\nURIs: https://download.docker.com/linux/ubuntu\nSuites: %s\nComponents: stable\nSigned-By: /etc/apt/keyrings/docker.asc\n' \
        "$VERSION_CODENAME" > /etc/apt/sources.list.d/docker.sources; \
    printf 'Package: docker-ce docker-ce-cli\nPin: version 5:%s-*\nPin-Priority: 1001\n\nPackage: docker-compose-plugin\nPin: version %s-*\nPin-Priority: 1001\n' \
        "$DOCKER_VERSION" "$COMPOSE_VERSION" > /etc/apt/preferences.d/docker-versions; \
    apt-get update; \
    # The tools the VM's bootstrap OS stage installs, plus sudo so the runbook's commands work unchanged.
    apt-get install -y --no-install-recommends docker-ce docker-ce-cli containerd.io docker-compose-plugin \
        docker-buildx-plugin git openssl python3 sudo; \
    apt-get purge -y --auto-remove gnupg; \
    rm -rf /var/lib/apt/lists/*; \
    docker --version | grep -F "version $DOCKER_VERSION,"; \
    docker compose version --short | grep -Fx "$COMPOSE_VERSION"

COPY entrypoint.sh /usr/local/bin/rehearsal-entrypoint
# rehearsal.sh mounts a dedicated volume here, so the inner overlay storage is not nested
# in the container's own overlay filesystem, and destroy removes it.
VOLUME /var/lib/docker
ENTRYPOINT ["/usr/local/bin/rehearsal-entrypoint"]
