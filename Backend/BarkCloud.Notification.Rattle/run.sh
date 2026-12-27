#!/bin/bash
# Only the transport runs outside Rattle. No password or message in argv or log output.
set -eu
umask 077
export LC_ALL=C.UTF-8
server=
child=
stopping=0
# Stop immediately when idle. While delivering, drain through the service's ACK marker.
armed() {
    trap 'exit 143' TERM INT
    if ((stopping)); then exit 143; fi
}
cleanup() {
    trap '' TERM INT
    if [[ -n $child ]]; then kill "$child" 2>/dev/null || true; fi
    if [[ -n $server ]]; then kill "$server" 2>/dev/null || true; fi
    wait 2>/dev/null || true
}
trap cleanup EXIT
trap 'stopping=1' INT TERM
coproc API { exec "${1:-/service}"; }
server=$API_PID
armed
exec 3<&"${API[0]}" 4>&"${API[1]}"
while IFS= read -r -d '' url <&3; do
    if [[ -z $url ]]; then
        armed
        continue
    fi
    IFS= read -r -d '' mode <&3
    IFS= read -r -d '' sender <&3
    IFS= read -r -d '' recipient <&3
    IFS= read -r -d '' credentials <&3
    IFS= read -r -d '' message <&3
    trap 'stopping=1' INT TERM
    # Use the same ASCII domain in the envelope and the MIME header, even without SMTPUTF8.
    for field in sender recipient; do
        address=${!field}
        domain=${address#*@}
        if [[ $domain == *[!\ -~]* ]]; then
            if ! ascii=$(idn2 <<< "$domain" 2>/dev/null) || [[ ! $ascii =~ ^[a-zA-Z0-9.-]+$ ]]; then
                unset credentials message
                printf '1\n' >&4
                continue 2
            fi
            encoded="${address%@*}@$ascii"
            message=${message/"<$address>"/"<$encoded>"}
            printf -v "$field" '%s' "$encoded"
        fi
    done
    tls=(--ssl-reqd)
    if [[ $mode == optional ]]; then tls+=(--insecure); fi
    auth='AUTH=PLAIN;AUTH=LOGIN'
    while true; do
        exec 5< <(exec curl -q --silent --proto '=smtp,smtps' --noproxy '*' --globoff \
            --connect-timeout 30 --max-time 120 "${tls[@]}" --url "$url" \
            --login-options "$auth" --write-out '%{stderr}%{exitcode} %{response_code} %{num_certs} %{errormsg}\n' \
            --config <(printf 'user = "%s"\nmail-from = "%s"\nmail-rcpt = "%s"\n' "$credentials" "$sender" "$recipient") \
            --upload-file - < <(printf '%s' "$message") 2>&1 >/dev/null 3<&- 4>&-)
        child=$!
        # curl reports the final DATA result before its potentially lengthy QUIT exchange.
        if ! read -r result code certs diagnostic <&5 || [[ $result == 0 && $code != 250 ]]; then
            result=1
        fi
        status=0
        IFS= read -r -t 1 _ <&5 || status=$?
        if (( status > 128 )); then
            kill "$child" 2>/dev/null || true
        fi
        exec 5<&-
        # A trapped TERM can interrupt wait without reaping the child.
        while ! wait "$child" 2>/dev/null && kill -0 "$child" 2>/dev/null; do :; done
        child=
        # EHLO can also fail after STARTTLS. Never downgrade an established TLS session.
        if [[ $mode == optional && $url == smtp://* && $certs == 0 && $auth != AUTH=LOGIN ]] &&
            { [[ $result == 64 && $diagnostic == 'STARTTLS not supported.' ]] ||
              [[ $result == 9 && $diagnostic =~ ^Remote\ access\ denied:\ (500|502|504)$ ]]; }; then
            mode=plain
            tls=()
            continue
        fi
        if [[ $result == 67 && $auth != AUTH=LOGIN ]]; then
            # LOGIN must use the same TLS policy as the failed authentication attempt.
            auth=AUTH=LOGIN
            continue
        fi
        break
    done
    unset credentials message
    printf '%s\n' "$result" >&4
done
wait "$server"
