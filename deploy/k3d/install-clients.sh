#!/usr/bin/env bash
# Install the pinned k3d, kubectl, sops, age, flux, helm and cmctl binaries from deploy/k3d/versions.env.
set -euo pipefail

usage() {
    echo "Usage: $0 VERSIONS_FILE [PREFIX] [--kubectl-only]" >&2
    echo "Install k3d, kubectl, sops, age, flux, helm and cmctl into PREFIX/bin (default PREFIX=/usr/local)." >&2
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
    SOPS_VERSION
    SOPS_SHA256_LINUX_AMD64
    SOPS_SHA256_LINUX_ARM64
    AGE_VERSION
    AGE_SHA256_LINUX_AMD64
    AGE_SHA256_LINUX_ARM64
    FLUX_VERSION
    FLUX_SHA256_LINUX_AMD64
    FLUX_SHA256_LINUX_ARM64
    HELM_VERSION
    HELM_SHA256_LINUX_AMD64
    HELM_SHA256_LINUX_ARM64
    CMCTL_VERSION
    CMCTL_SHA256_LINUX_AMD64
    CMCTL_SHA256_LINUX_ARM64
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

sops_sha_key="SOPS_SHA256_LINUX_${arch_key}"
age_sha_key="AGE_SHA256_LINUX_${arch_key}"
SOPS_SHA=${VERSIONS[$sops_sha_key]}
AGE_SHA=${VERSIONS[$age_sha_key]}
SOPS_VERSION=${VERSIONS[SOPS_VERSION]}
AGE_VERSION=${VERSIONS[AGE_VERSION]}

sops_url="https://github.com/getsops/sops/releases/download/${SOPS_VERSION}/sops-${SOPS_VERSION}.linux.${ARCH}"
curl -fsSL "$sops_url" -o "$WORKDIR/sops"
printf '%s  %s\n' "$SOPS_SHA" "$WORKDIR/sops" | sha256sum -c -
install -m 0755 "$WORKDIR/sops" "$PREFIX/bin/sops"

age_url="https://github.com/FiloSottile/age/releases/download/${AGE_VERSION}/age-${AGE_VERSION}-linux-${ARCH}.tar.gz"
curl -fsSL "$age_url" -o "$WORKDIR/age.tar.gz"
printf '%s  %s\n' "$AGE_SHA" "$WORKDIR/age.tar.gz" | sha256sum -c -
tar -xzf "$WORKDIR/age.tar.gz" -C "$WORKDIR"
install -m 0755 "$WORKDIR/age/age" "$PREFIX/bin/age"
install -m 0755 "$WORKDIR/age/age-keygen" "$PREFIX/bin/age-keygen"

flux_sha_key="FLUX_SHA256_LINUX_${arch_key}"
FLUX_SHA=${VERSIONS[$flux_sha_key]}
FLUX_VERSION=${VERSIONS[FLUX_VERSION]}
flux_url="https://github.com/fluxcd/flux2/releases/download/${FLUX_VERSION}/flux_${FLUX_VERSION#v}_linux_${ARCH}.tar.gz"
curl -fsSL "$flux_url" -o "$WORKDIR/flux.tar.gz"
printf '%s  %s\n' "$FLUX_SHA" "$WORKDIR/flux.tar.gz" | sha256sum -c -
tar -xzf "$WORKDIR/flux.tar.gz" -C "$WORKDIR"
install -m 0755 "$WORKDIR/flux" "$PREFIX/bin/flux"

helm_sha_key="HELM_SHA256_LINUX_${arch_key}"
HELM_SHA=${VERSIONS[$helm_sha_key]}
HELM_VERSION=${VERSIONS[HELM_VERSION]}
helm_url="https://get.helm.sh/helm-${HELM_VERSION}-linux-${ARCH}.tar.gz"
curl -fsSL "$helm_url" -o "$WORKDIR/helm.tar.gz"
printf '%s  %s\n' "$HELM_SHA" "$WORKDIR/helm.tar.gz" | sha256sum -c -
tar -xzf "$WORKDIR/helm.tar.gz" -C "$WORKDIR"
install -m 0755 "$WORKDIR/linux-${ARCH}/helm" "$PREFIX/bin/helm"
actual_helm=$("$PREFIX/bin/helm" version --template '{{.Version}}')
if [[ "$actual_helm" != "$HELM_VERSION" ]]; then
    echo "Installed helm reports ${actual_helm:-unknown}, expected ${HELM_VERSION}." >&2
    exit 1
fi

cmctl_sha_key="CMCTL_SHA256_LINUX_${arch_key}"
CMCTL_SHA=${VERSIONS[$cmctl_sha_key]}
CMCTL_VERSION=${VERSIONS[CMCTL_VERSION]}
cmctl_url="https://github.com/cert-manager/cmctl/releases/download/${CMCTL_VERSION}/cmctl_linux_${ARCH}"
curl -fsSL "$cmctl_url" -o "$WORKDIR/cmctl"
printf '%s  %s\n' "$CMCTL_SHA" "$WORKDIR/cmctl" | sha256sum -c -
install -m 0755 "$WORKDIR/cmctl" "$PREFIX/bin/cmctl"
if ! "$PREFIX/bin/cmctl" version --client 2>/dev/null | grep -F "$CMCTL_VERSION" >/dev/null; then
    echo "Installed cmctl does not report ${CMCTL_VERSION}." >&2
    exit 1
fi

echo "Installed k3d ${K3D_VERSION}, kubectl ${KUBECTL_VERSION}, sops ${SOPS_VERSION}, age ${AGE_VERSION}, flux ${FLUX_VERSION}, helm ${HELM_VERSION} and cmctl ${CMCTL_VERSION} (${ARCH}) into ${PREFIX}/bin."
