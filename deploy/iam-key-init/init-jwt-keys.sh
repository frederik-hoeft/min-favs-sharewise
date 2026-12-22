#!/bin/sh
# Create or validate one certificate-backed ES256 signing identity.
# Never export private material or silently rotate an existing signing identity.
set -eu
umask 077

authority="${JWT_KEY_AUTHORITY:?JWT_KEY_AUTHORITY must be set}"
case "$authority" in
    iam)
        label=IAM
        category=iam
        purpose=access
        ;;
    groups)
        label=Group
        category=groups
        purpose=membership
        ;;
    *) echo 'Unsupported key authority' >&2; exit 1 ;;
esac
private_dir="${JWT_PRIVATE_DIR:-/keys/private}"
public_dir="${JWT_PUBLIC_DIR:-/keys/public}"
key_id="${JWT_KEY_ID:?JWT_KEY_ID must be set explicitly}"
mode="${JWT_KEY_MODE:-require-existing}"
ca_dir="${JWT_CA_DIR:?JWT_CA_DIR must point at the Credential Signing CA private volume}"

case "$key_id" in
    *[!a-z0-9-]* | '' | [!a-z]* | *--* | *- )
        echo "Invalid ${label}_KEY_ID (use a canonical lowercase identifier with internal hyphens)" >&2
        exit 1 ;;
esac
[ "${#key_id}" -le 63 ] || { echo "${label}_KEY_ID exceeds 63 characters" >&2; exit 1; }
case "$mode" in
    generate-if-absent | require-existing | reissue) ;;
    *) echo "${label}_KEY_MODE must be generate-if-absent, require-existing or reissue" >&2; exit 1 ;;
esac
[ "$private_dir" != "$public_dir" ] || {
    echo "${label} private and public key paths must be different" >&2; exit 1;
}
for dir in "$private_dir" "$public_dir" "$ca_dir"; do
    [ -d "$dir" ] && [ ! -L "$dir" ] || {
        echo "Missing or unsafe ${label} key volume: $dir" >&2; exit 1;
    }
done
ca_key="$ca_dir/ca.key"
ca_cert="$ca_dir/ca.pem"
for path in "$ca_key" "$ca_cert"; do
    [ ! -L "$path" ] || { echo "Refusing symlink at $path" >&2; exit 1; }
    [ -f "$path" ] && [ -s "$path" ] || {
        echo "${label} Credential Signing CA is missing $path; provision the CA first" >&2
        exit 1
    }
done
# A volume-local atomic lock prevents concurrent bootstrap/up invocations from
# both deciding that an empty volume needs a new signing identity.
lock_dir="$private_dir/.${authority}-lock"
[ ! -L "$lock_dir" ] && mkdir "$lock_dir" 2>/dev/null || {
    echo "${label} key initialization already running or interrupted; inspect the private volume" >&2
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

private_key="$private_dir/active.pem"
private_id="$private_dir/key-id"
private_cert="$private_dir/leaf.pem"
public_ca="$public_dir/ca.pem"
public_id="$public_dir/key-id"
legacy_public="$public_dir/active.pem"
san="URI:urn:sharewise:signer:${category}:${purpose}:${key_id}"

for path in "$private_key" "$private_id" "$private_cert" "$public_ca" "$public_id" "$legacy_public"; do
    [ ! -L "$path" ] || { echo "Refusing symlink at $path" >&2; exit 1; }
done

present_new=0
for path in "$private_key" "$private_id" "$private_cert" "$public_ca" "$public_id"; do
    if [ -e "$path" ]; then
        [ -f "$path" ] && [ -s "$path" ] || {
            echo "Invalid ${label} key fixture at $path" >&2; exit 1;
        }
        present_new=$((present_new + 1))
    fi
done
present_legacy=0
for path in "$private_key" "$private_id" "$legacy_public" "$public_id"; do
    if [ -e "$path" ]; then
        [ -f "$path" ] && [ -s "$path" ] || {
            echo "Invalid ${label} key fixture at $path" >&2; exit 1;
        }
        present_legacy=$((present_legacy + 1))
    fi
done

issue_leaf() {
    key="$1"
    ca_key="$2"
    ca_cert="$3"
    out="$4"
    printf '%s\n' \
        "basicConstraints=critical,CA:FALSE" \
        "keyUsage=critical,digitalSignature" \
        "subjectAltName=${san}" > "$stage/leaf.ext"
    openssl req -new -key "$key" -subj "/CN=ShareWise ${label} JWT signer" \
        -out "$stage/leaf.csr" >/dev/null 2>&1
    # Serial lives in the writable staging directory. The CA volume is mounted
    # read-only and must not receive ca.srl.
    openssl x509 -req -in "$stage/leaf.csr" -CA "$ca_cert" -CAkey "$ca_key" \
        -CAserial "$stage/ca.srl" -CAcreateserial -out "$out" -days 7 \
        -extfile "$stage/leaf.ext" >/dev/null 2>&1
}

if [ "$present_new" -eq 0 ] && [ "$present_legacy" -eq 0 ]; then
    # A killed provisioning job can leave private material in a staging dir.
    # Refuse a new identity until the operator has inspected those artifacts.
    for leftover in "$private_dir"/.${authority}-init.* "$public_dir"/.${authority}-public.*; do
        [ ! -e "$leftover" ] && [ ! -L "$leftover" ] || {
            echo "Interrupted ${label} key provisioning left staging artifacts; refusing regeneration" >&2
            exit 1
        }
    done
    [ "$mode" = generate-if-absent ] || {
        echo "${label} signing keys absent; generation not authorized (${label}_KEY_MODE=require-existing)" >&2
        exit 1
    }
    stage="$(mktemp -d "$private_dir/.${authority}-init.XXXXXXXX")"
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:prime256v1 \
        -out "$stage/private.pem" >/dev/null 2>&1
    issue_leaf "$stage/private.pem" "$ca_key" "$ca_cert" "$stage/leaf.pem"
    printf '%s' "$key_id" > "$stage/key-id"
    public_stage="$(mktemp -d "$public_dir/.${authority}-public.XXXXXXXX")"
    cp "$ca_cert" "$public_stage/ca.pem"
    cp "$stage/key-id" "$public_stage/key-id"
    mv "$stage/private.pem" "$private_key"
    mv "$stage/leaf.pem" "$private_cert"
    mv "$stage/key-id" "$private_id"
    mv "$public_stage/ca.pem" "$public_ca"
    mv "$public_stage/key-id" "$public_id"
    rm -rf -- "$stage" "$public_stage"
    stage=""
    public_stage=""
    echo "Generated a new certificate-backed ES256 ${label} signing identity in Docker volumes." >&2
elif [ "$mode" = reissue ] && [ "$present_new" -eq 5 ]; then
    [ "$(cat "$private_id")" = "$key_id" ] && [ "$(cat "$public_id")" = "$key_id" ] || {
        echo "${label} key ID does not match persisted signing identity; refusing implicit rotation" >&2
        exit 1
    }
    stage="$(mktemp -d "$private_dir/.${authority}-init.XXXXXXXX")"
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:prime256v1 \
        -out "$stage/private.pem" >/dev/null 2>&1
    issue_leaf "$stage/private.pem" "$ca_key" "$ca_cert" "$stage/leaf.pem"
    public_stage="$(mktemp -d "$public_dir/.${authority}-public.XXXXXXXX")"
    cp "$ca_cert" "$public_stage/ca.pem"
    printf '%s' "$key_id" > "$public_stage/key-id"
    mv "$stage/private.pem" "$private_key"
    mv "$stage/leaf.pem" "$private_cert"
    mv "$public_stage/ca.pem" "$public_ca"
    mv "$public_stage/key-id" "$public_id"
    rm -rf -- "$stage" "$public_stage"
    stage=""
    public_stage=""
    echo "Reissued the ${label} signing leaf from the established Credential Signing CA." >&2
elif [ "$present_legacy" -eq 4 ] && [ ! -e "$private_cert" ] && [ ! -e "$public_ca" ]; then
    LC_ALL=C awk '
        NR == 1 { if ($0 != "-----BEGIN PRIVATE KEY-----") exit 1; next }
        $0 == "-----END PRIVATE KEY-----" { if (closed) exit 1; closed = 1; next }
        closed || $0 !~ /^[A-Za-z0-9+\/=]+$/ { exit 1 }
        { body = 1 }
        END { if (!closed || !body) exit 1 }
    ' "$private_key" || {
        echo "${label} signing key must contain exactly one unencrypted PKCS#8 PRIVATE KEY PEM block" >&2
        exit 1
    }
    stage="$(mktemp -d "$private_dir/.${authority}-init.XXXXXXXX")"
    issue_leaf "$private_key" "$ca_key" "$ca_cert" "$stage/leaf.pem"
    public_stage="$(mktemp -d "$public_dir/.${authority}-public.XXXXXXXX")"
    cp "$ca_cert" "$public_stage/ca.pem"
    mv "$stage/leaf.pem" "$private_cert"
    mv "$public_stage/ca.pem" "$public_ca"
    rm -f -- "$legacy_public"
    rm -rf -- "$stage" "$public_stage"
    stage=""
    public_stage=""
    echo "Upgraded the existing ${label} signing key with a Credential Signing CA and leaf." >&2
elif [ "$present_new" -ne 5 ]; then
    echo "Partial ${label} signing key fixture; restore the original volumes; refusing regeneration" >&2
    exit 1
fi

[ "$(cat "$private_id")" = "$key_id" ] && [ "$(cat "$public_id")" = "$key_id" ] || {
    echo "${label} key ID does not match persisted signing identity; refusing implicit rotation" >&2
    exit 1
}
# The JVM loader expects one unencrypted PKCS#8 PEM block. OpenSSL may
# silently accept the first block in a concatenated PEM that Java rejects.
LC_ALL=C awk '
    NR == 1 { if ($0 != "-----BEGIN PRIVATE KEY-----") exit 1; next }
    $0 == "-----END PRIVATE KEY-----" { if (closed) exit 1; closed = 1; next }
    closed || $0 !~ /^[A-Za-z0-9+\/=]+$/ { exit 1 }
    { body = 1 }
    END { if (!closed || !body) exit 1 }
' "$private_key" || {
    echo "${label} signing key must contain exactly one unencrypted PKCS#8 PRIVATE KEY PEM block" >&2
    exit 1
}
openssl pkey -in "$private_key" -noout -text 2>/dev/null | grep -q 'ASN1 OID: prime256v1' || {
    echo "${label} signing key must be an unencrypted EC P-256 private key" >&2; exit 1;
}
openssl x509 -in "$private_cert" -noout >/dev/null 2>&1 || {
    echo "Invalid ${label} signing certificate" >&2; exit 1;
}
openssl x509 -in "$public_ca" -noout >/dev/null 2>&1 || {
    echo "Invalid ${label} trust anchor" >&2; exit 1;
}
grep -q "BEGIN PRIVATE KEY" "$public_ca" && {
    echo "${label} trust anchor must not contain private material" >&2; exit 1;
}
cmp -s "$public_ca" "$ca_cert" || {
    echo "${label} public trust anchor is not the shared Credential Signing CA; run reissue" >&2
    exit 1
}
openssl verify -CAfile "$public_ca" "$private_cert" >/dev/null 2>&1 || {
    echo "${label} signing certificate is not anchored in the configured CA" >&2; exit 1;
}
from_cert="$(openssl x509 -in "$private_cert" -noout -pubkey 2>/dev/null || true)"
from_key="$(openssl pkey -in "$private_key" -pubout 2>/dev/null || true)"
[ -n "$from_cert" ] && [ "$from_cert" = "$from_key" ] || {
    echo "${label} signing certificate does not match the private key; refusing startup" >&2; exit 1;
}
openssl x509 -in "$private_cert" -noout -text 2>/dev/null | grep -F "$san" >/dev/null || {
    echo "${label} signing certificate SAN does not match ${san}" >&2; exit 1;
}
# Backend image runs as UID/GID 10001. Root owns the volume and key files;
# backend gets only group read/traverse access, never write access.
chown 0:10001 "$private_dir" "$private_key" "$private_id" "$private_cert"
chmod 0750 "$private_dir"
chmod 0440 "$private_key" "$private_id" "$private_cert"
chown 0:0 "$public_dir" "$public_ca" "$public_id"
chmod 0755 "$public_dir"
chmod 0444 "$public_ca" "$public_id"
printf "${label} signing identity ready (kid=%s); private key retained in private volume.\n" "$key_id" >&2
