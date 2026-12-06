# Sourced by deployment Bash scripts; not an executable entry point.
# The public hostname is used for TLS SNI, the certificate and the issuer origin,
# and it is substituted into configuration files, so only DNS-style names pass.
valid_public_host() {
    local host="$1"
    [[ "$host" =~ ^[a-zA-Z0-9][a-zA-Z0-9.-]*[a-zA-Z0-9]$ &&
       "$host" != *..* && "$host" != *.-* && "$host" != *-.* ]]
}
