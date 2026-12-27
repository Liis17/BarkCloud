#!/usr/bin/env bash
# The Rattle stdlib has no process API. Only run the two tools, never interpret argument text.
set -eu
export TRANSCODER_RUNTIME
TRANSCODER_RUNTIME=$(mktemp -d)
server=
child=
stopping=0
# Defer termination until the just-started process has a recorded PID.
armed() {
    trap 'exit 143' TERM INT
    if ((stopping)); then exit 143; fi
}
cleanup() {
    trap '' TERM INT
    exec 5>&-
    if [[ -n $child ]]; then kill -KILL "$child" 2>/dev/null || true; fi
    if [[ -n $server ]]; then kill -KILL "$server" 2>/dev/null || true; fi
    wait 2>/dev/null || true
    rm -f "$TRANSCODER_RUNTIME"/{cancel,error}
    rmdir "$TRANSCODER_RUNTIME"
}
trap cleanup EXIT
trap 'stopping=1' TERM INT
coproc API { exec "${1:-/service}"; }
server=$API_PID
armed
exec 3<&"${API[0]}" 4>&"${API[1]}"
while IFS= read -r -d '' tool <&3; do
    case "$tool" in ffprobe|ffmpeg) ;; *) exit 1 ;; esac
    args=()
    while IFS= read -r -d '' arg <&3 && [[ -n $arg ]]; do args+=("$arg"); done
    trap 'stopping=1' TERM INT
    # Keep draining the pipe even if the diagnostic file cannot be opened.
    exec 5> >(
        if [[ ! -L $TRANSCODER_RUNTIME/error ]] && tail -c 16384 > "$TRANSCODER_RUNTIME/error"; then exit 0; fi
        cat >/dev/null
        exit 1
    )
    reader=$!
    "$tool" "${args[@]}" </dev/null >&4 2>&5 3<&- 4>&- 5>&- &
    child=$!
    armed
    exec 5>&-
    while kill -0 "$child" 2>/dev/null; do
        if [[ ! -L $TRANSCODER_RUNTIME/cancel && -f $TRANSCODER_RUNTIME/cancel ]] || ! kill -0 "$server" 2>/dev/null; then
            kill -KILL "$child" 2>/dev/null || true
            break
        fi
        sleep 0.05
    done
    code=0
    wait "$child" || code=$?
    child=
    wait "$reader" || printf '\nstderr=unavailable\n' >&4
    printf '\nexit=%s\n' "$code" >&4
done
wait "$server"
