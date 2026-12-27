#!/usr/bin/env bash
# Linux, Rattle SDK, RabbitMQ server (unwrapped sbin), epmd, Python 3 with pika.
# bash tests/rabbitmq_acl.sh /path/to/rattle
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -r src build.sh "$work/"
sed -i 's/^    fn new() -> Config/    pub fn new() -> Config/' "$work/src/config.rt"
cat tests/rabbitmq_acl.rt >> "$work/src/bus.rt"
sed -i '/^fn run() /,/^}/c\fn run() -> Result<(), String> { bus::test_acl().map_err(|failure| failure.message()) }' "$work/src/main.rt"
bash "$work/build.sh" "$1" "$work/test"

# Expand only the Files permissions from provisioning. Never run rabbitmqctl against a host node.
configure_user() {
    [[ "$1" == barkcloud_files ]]
    export ACL_CONFIGURE="$3" ACL_WRITE="$4" ACL_READ="$5"
}
RABBITMQ_FILES_PASSWORD=unused
source <(sed -n '/^users_bus=/,/^$/p; /^user_events=/,/^$/p; /^configure_user barkcloud_files /,/^$/p' ../provision-rabbitmq.sh)
python3 tests/rabbitmq_acl.py "$work"
