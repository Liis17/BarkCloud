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
./service &
# Stop the container also when the FIFO worker dies, so Compose can restart both.
wait -n
exit 1
