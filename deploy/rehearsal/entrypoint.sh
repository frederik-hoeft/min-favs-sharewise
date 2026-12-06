#!/usr/bin/env bash
# Starts the rehearsal host's own Docker Engine in the foreground.
set -euo pipefail

# Under cgroup v2, dockerd can delegate controllers to its containers only from a cgroup
# without processes; move this container's processes into a leaf first, as docker:dind does.
if [[ -f /sys/fs/cgroup/cgroup.controllers ]]; then
    mkdir -p /sys/fs/cgroup/init
    while ! xargs -rn1 < /sys/fs/cgroup/cgroup.procs > /sys/fs/cgroup/init/cgroup.procs 2>/dev/null; do :; done
    sed -e 's/ / +/g' -e 's/^/+/' < /sys/fs/cgroup/cgroup.controllers > /sys/fs/cgroup/cgroup.subtree_control
fi
exec dockerd
