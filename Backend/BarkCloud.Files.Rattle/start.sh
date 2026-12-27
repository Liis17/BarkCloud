#!/usr/bin/env bash
set -eu
TOOLS_FOLDER=$(mktemp -d)
export TOOLS_FOLDER Tools__Folder="$TOOLS_FOLDER"
sh tools.sh &
helper=$!
until [[ -p "$TOOLS_FOLDER/requests" ]]; do
    kill -0 "$helper"
    sleep 0.05
done
python3 -I tls.py "$TOOLS_FOLDER/tls-port" &
tls=$!
until [[ -s "$TOOLS_FOLDER/tls-port" ]]; do
    kill -0 "$tls"
    sleep 0.05
done
export FILES_TLS_PORT=$(<"$TOOLS_FOLDER/tls-port")
./service &
# Stop the container also when either worker dies, so Compose can restart both.
wait -n
exit 1
