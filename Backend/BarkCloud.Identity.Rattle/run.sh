#!/bin/bash
# Linux: the helper and Rattle only share the two anonymous pipes.
set -euo pipefail
: "${1:?path to Identity binary}" "${2:?path to published Identity.Crypto executable}"
export JWT_PRIVATE_KEY_FILE="${JWT_PRIVATE_KEY_FILE:-${JwtSettings__PrivateKeyFile:?private key required}}"
export IDENTITY_CRYPTO_PIPE=true
coproc SIGNER { exec "$2"; }
IFS= read -r -t 20 ready <&"${SIGNER[0]}" && [[ $ready == ready ]] || {
    echo "Crypto startup failed" >&2
    exit 1
}
trap '' PIPE
unset JWT_PRIVATE_KEY_FILE JwtSettings__PrivateKeyFile SERVICE_CREDENTIALS ServiceAuth__Credentials
exec "$1" <&"${SIGNER[0]}" >&"${SIGNER[1]}"
