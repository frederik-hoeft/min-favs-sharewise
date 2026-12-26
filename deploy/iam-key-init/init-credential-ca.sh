#!/bin/sh
# Create or validate one long-lived deployment CA. Never place the CA private
# key on the public volume. Root replacement is an explicit operator mode.
set -eu
umask 077

purpose="${JWT_CA_PURPOSE:-credential}"
case "$purpose" in
    credential)
        label="Credential Signing"
        cn="ShareWise Credential Signing CA"
        ;;
    transport)
        label="Transport"
        cn="ShareWise Transport CA"
        ;;
    *) echo "JWT_CA_PURPOSE must be credential or transport" >&2; exit 1 ;;
esac
private_dir="${JWT_CA_PRIVATE_DIR:-/keys/ca-private}"
public_dir="${JWT_CA_PUBLIC_DIR:-/keys/ca-public}"
mode="${JWT_CA_MODE:-require-existing}"

case "$mode" in
    generate-if-absent | require-existing | replace-ca) ;;
    *) echo "JWT_CA_MODE must be generate-if-absent, require-existing or replace-ca" >&2; exit 1 ;;
esac
[ "$private_dir" != "$public_dir" ] || {
    echo "${label} CA private and public paths must be different" >&2
    exit 1
}
for dir in "$private_dir" "$public_dir"; do
    [ -d "$dir" ] && [ ! -L "$dir" ] || {
        echo "Missing or unsafe ${label} CA volume: $dir" >&2
        exit 1
    }
done

lock_dir="$private_dir/.ca-lock"
[ ! -L "$lock_dir" ] && mkdir "$lock_dir" 2>/dev/null || {
    echo "${label} CA initialization already running or interrupted; inspect the private volume" >&2
    exit 1
}
stage=""
public_stage=""
cleanup() {
    [ -z "$stage" ] || rm -rf -- "$stage"
    [ -z "$public_stage" ] || rm -rf -- "$public_stage"
    rmdir -- "$lock_dir"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

ca_key="$private_dir/ca.key"
ca_cert="$private_dir/ca.pem"
public_ca="$public_dir/ca.pem"
for path in "$ca_key" "$ca_cert" "$public_ca"; do
    [ ! -L "$path" ] || { echo "Refusing symlink at $path" >&2; exit 1; }
done

present=0
for path in "$ca_key" "$ca_cert" "$public_ca"; do
    if [ -e "$path" ]; then
        [ -f "$path" ] && [ -s "$path" ] || {
            echo "Invalid ${label} CA fixture at $path" >&2
            exit 1
        }
        present=$((present + 1))
    fi
done

issue_ca() {
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:prime256v1 \
        -out "$stage/ca.key" >/dev/null 2>&1
    openssl req -new -x509 -key "$stage/ca.key" -days 1825 \
        -subj "/CN=${cn}" \
        -addext "basicConstraints=critical,CA:TRUE" \
        -addext "keyUsage=critical,keyCertSign,cRLSign" \
        -out "$stage/ca.pem" >/dev/null 2>&1
}

install_ca() {
    for leftover in "$private_dir"/.ca-init.* "$public_dir"/.ca-public.*; do
        [ ! -e "$leftover" ] && [ ! -L "$leftover" ] || {
            echo "Interrupted ${label} CA provisioning left staging artifacts; refusing regeneration" >&2
            exit 1
        }
    done
    stage="$(mktemp -d "$private_dir/.ca-init.XXXXXXXX")"
    issue_ca
    public_stage="$(mktemp -d "$public_dir/.ca-public.XXXXXXXX")"
    cp "$stage/ca.pem" "$public_stage/ca.pem"
    mv "$stage/ca.key" "$ca_key"
    mv "$stage/ca.pem" "$ca_cert"
    mv "$public_stage/ca.pem" "$public_ca"
    rm -rf -- "$stage" "$public_stage"
    stage=""
    public_stage=""
}

if [ "$mode" = replace-ca ]; then
    rm -f -- "$ca_key" "$ca_cert" "$public_ca"
    present=0
    install_ca
    echo "Replaced the ${label} CA. Reissue every leaf and withdraw the previous trust anchor." >&2
elif [ "$present" -eq 0 ]; then
    [ "$mode" = generate-if-absent ] || {
        echo "${label} CA absent; generation not authorized (JWT_CA_MODE=${mode})" >&2
        exit 1
    }
    install_ca
    echo "Generated a new ${label} CA." >&2
elif [ "$present" -ne 3 ]; then
    echo "Partial ${label} CA fixture; restore the original volumes; refusing regeneration" >&2
    exit 1
elif [ "$mode" = generate-if-absent ] || [ "$mode" = require-existing ]; then
    :
else
    echo "${label} CA already present; refusing implicit replacement" >&2
    exit 1
fi

LC_ALL=C awk '
    NR == 1 { if ($0 != "-----BEGIN PRIVATE KEY-----") exit 1; next }
    $0 == "-----END PRIVATE KEY-----" { if (closed) exit 1; closed = 1; next }
    closed || $0 !~ /^[A-Za-z0-9+\/=]+$/ { exit 1 }
    { body = 1 }
    END { if (!closed || !body) exit 1 }
' "$ca_key" || {
    echo "${label} CA key must contain exactly one unencrypted PKCS#8 PRIVATE KEY PEM block" >&2
    exit 1
}
openssl pkey -in "$ca_key" -noout -text 2>/dev/null | grep -q 'ASN1 OID: prime256v1' || {
    echo "${label} CA key must be an unencrypted EC P-256 private key" >&2
    exit 1
}
openssl x509 -in "$ca_cert" -noout >/dev/null 2>&1 || {
    echo "Invalid ${label} CA certificate" >&2
    exit 1
}
cmp -s "$ca_cert" "$public_ca" || {
    echo "${label} public trust anchor does not match the private CA certificate" >&2
    exit 1
}
grep -q "BEGIN PRIVATE KEY" "$public_ca" && {
    echo "${label} public trust anchor must not contain private material" >&2
    exit 1
}
from_cert="$(openssl x509 -in "$ca_cert" -noout -pubkey 2>/dev/null || true)"
from_key="$(openssl pkey -in "$ca_key" -pubout 2>/dev/null || true)"
[ -n "$from_cert" ] && [ "$from_cert" = "$from_key" ] || {
    echo "${label} CA certificate does not match the private key" >&2
    exit 1
}
chown 0:0 "$private_dir" "$ca_key" "$ca_cert"
chmod 0750 "$private_dir"
chmod 0400 "$ca_key"
chmod 0444 "$ca_cert"
chown 0:0 "$public_dir" "$public_ca"
chmod 0755 "$public_dir"
chmod 0444 "$public_ca"
echo "${label} CA ready; private key retained for leaf renewal." >&2
