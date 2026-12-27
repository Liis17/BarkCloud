#!/bin/bash
# Only the transport runs outside Rattle. No password or message in argv or log output.
set -eu
umask 077
server=
child=
stopping=0
# Do not exit between starting a child and saving its PID.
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
    IFS= read -r -d '' mode <&3
    IFS= read -r -d '' sender <&3
    IFS= read -r -d '' recipient <&3
    IFS= read -r -d '' credentials <&3
    IFS= read -r -d '' message <&3
    tls=(--ssl-reqd)
    if [[ $mode == optional ]]; then tls+=(--insecure); fi
    while true; do
        trap 'stopping=1' INT TERM
        exec 5< <(exec curl -q --silent --show-error --proto '=smtp,smtps' --noproxy '*' --globoff \
            --connect-timeout 30 --max-time 120 "${tls[@]}" --url "$url" \
            --login-options 'AUTH=PLAIN;AUTH=LOGIN' \
            --config <(printf 'user = "%s"\nmail-from = "%s"\nmail-rcpt = "%s"\n' "$credentials" "$sender" "$recipient") \
            --upload-file - < <(printf '%s' "$message") 2>&1 >/dev/null 3<&- 4>&-)
        child=$!
        armed
        IFS= read -r diagnostic <&5 || true
        exec 5<&-
        result=0
        wait "$child" || result=$?
        child=
        # curl --ssl also sends credentials after a 454. Only retry when STARTTLS was absent.
        if [[ $mode == optional && $url == smtp://* && $result == 64 && $diagnostic == 'curl: (64) STARTTLS not supported.' ]]; then
            mode=plain
            tls=()
            continue
        fi
        break
    done
    unset credentials message
    printf '%s\n' "$result" >&4
done
wait "$server"
