#!/usr/bin/env bash
# Install the pinned k3d and kubectl binaries from deploy/k3d/versions.env.
set -euo pipefail

usage() {
    echo "Usage: $0 VERSIONS_FILE [PREFIX] [--kubectl-only]" >&2
    echo "Install k3d and kubectl into PREFIX/bin (default PREFIX=/usr/local)." >&2
    echo "--kubectl-only installs the pinned kubectl for kustomize renders without k3d." >&2
    exit 2
}

if [[ $# -lt 1 || $# -gt 3 ]]; then
    usage
fi

VERSIONS_FILE=$1
PREFIX=/usr/local
kubectl_only=false
shift
while [[ $# -gt 0 ]]; do
    case "$1" in
        --kubectl-only) kubectl_only=true ;;
        *) PREFIX=$1 ;;
    esac
    shift
done

if [[ ! -f "$VERSIONS_FILE" ]]; then
    echo "Version file not found: $VERSIONS_FILE" >&2
    exit 1
fi

if [[ "${EUID}" -ne 0 ]]; then
    echo "Install the cluster clients as root into ${PREFIX}/bin." >&2
    exit 1
fi

case "$(uname -m)" in
    x86_64|amd64) ARCH=amd64 ;;
    aarch64|arm64) ARCH=arm64 ;;
    *)
        echo "Unsupported architecture: $(uname -m)" >&2
        exit 1
        ;;
esac

# Read KEY=VALUE assignments only. Reject shell expansion and duplicate keys.
declare -A VERSIONS=()
while IFS= read -r line || [[ -n "$line" ]]; do
    case "$line" in
        ''|'#'*) continue ;;
    esac
    if [[ "$line" != *=* ]]; then
        echo "Invalid version file line: $line" >&2
        exit 1
    fi
    key=${line%%=*}
    value=${line#*=}
    if [[ ! "$key" =~ ^[A-Z][A-Z0-9_]*$ ]]; then
        echo "Invalid version file key: $key" >&2
        exit 1
    fi
    if [[ "$value" =~ [\$\`] || "$value" == *'$('* ]]; then
        echo "Version file values must be literals: $key" >&2
        exit 1
    fi
    if [[ -n "${VERSIONS[$key]+x}" ]]; then
        echo "Duplicate version file key: $key" >&2
        exit 1
    fi
    VERSIONS[$key]=$value
done < "$VERSIONS_FILE"

required_keys=(
    K3D_VERSION
    K3S_IMAGE
    KUBECTL_VERSION
    K3D_SHA256_LINUX_AMD64
    K3D_SHA256_LINUX_ARM64
    KUBECTL_SHA256_LINUX_AMD64
    KUBECTL_SHA256_LINUX_ARM64
)
for key in "${required_keys[@]}"; do
    if [[ -z "${VERSIONS[$key]:-}" ]]; then
        echo "Missing required version key: $key" >&2
        exit 1
    fi
done

arch_key=$(echo "$ARCH" | tr '[:lower:]' '[:upper:]')
k3d_sha_key="K3D_SHA256_LINUX_${arch_key}"
kubectl_sha_key="KUBECTL_SHA256_LINUX_${arch_key}"
K3D_SHA=${VERSIONS[$k3d_sha_key]}
KUBECTL_SHA=${VERSIONS[$kubectl_sha_key]}
K3D_VERSION=${VERSIONS[K3D_VERSION]}
KUBECTL_VERSION=${VERSIONS[KUBECTL_VERSION]}

WORKDIR=$(mktemp -d)
trap 'rm -rf "$WORKDIR"' EXIT

kubectl_url="https://dl.k8s.io/release/${KUBECTL_VERSION}/bin/linux/${ARCH}/kubectl"
curl -fsSL "$kubectl_url" -o "$WORKDIR/kubectl"
printf '%s  %s\n' "$KUBECTL_SHA" "$WORKDIR/kubectl" | sha256sum -c -
install -d "$PREFIX/bin"
install -m 0755 "$WORKDIR/kubectl" "$PREFIX/bin/kubectl"
actual_kubectl=$("$PREFIX/bin/kubectl" version --client=true --output=json \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["clientVersion"]["gitVersion"])')
if [[ "$actual_kubectl" != "$KUBECTL_VERSION" ]]; then
    echo "Installed kubectl reports ${actual_kubectl:-unknown}, expected ${KUBECTL_VERSION}." >&2
    exit 1
fi

if [[ "$kubectl_only" == true ]]; then
    echo "Installed kubectl ${KUBECTL_VERSION} (${ARCH}) into ${PREFIX}/bin."
    exit 0
fi

k3d_url="https://github.com/k3d-io/k3d/releases/download/${K3D_VERSION}/k3d-linux-${ARCH}"
curl -fsSL "$k3d_url" -o "$WORKDIR/k3d"
printf '%s  %s\n' "$K3D_SHA" "$WORKDIR/k3d" | sha256sum -c -
install -m 0755 "$WORKDIR/k3d" "$PREFIX/bin/k3d"
actual_k3d=$("$PREFIX/bin/k3d" version | awk '/^k3d version/{print $3; exit}')
if [[ "$actual_k3d" != "$K3D_VERSION" ]]; then
    echo "Installed k3d reports ${actual_k3d:-unknown}, expected ${K3D_VERSION}." >&2
    exit 1
fi

echo "Installed k3d ${K3D_VERSION} and kubectl ${KUBECTL_VERSION} (${ARCH}) into ${PREFIX}/bin."
