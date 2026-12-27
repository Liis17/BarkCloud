#!/usr/bin/env bash
# Linux, Rattle SDK and a disposable PostgreSQL database. No migrations or service startup.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${BARKCLOUD_TEST_POSTGRES:?Set a test Npgsql connection string}"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -r src build.sh "$work/"
sed -i 's/^    fn new() -> Config/    pub fn new() -> Config/' "$work/src/config.rt"
sed -i 's/^struct Wish {/pub struct Wish {/; s/^    fn read(\(.*Option<Wish>.*\)/    pub fn read(\1/' "$work/src/uploads.rt"
sed -i 's/config::load()?/Config::new()/; /^    let app = Arc::new(App {/,/^    });/ { /^    });/q; }' "$work/src/main.rt"
printf '\n    check(&app).map_err(|failure| failure.message())\n}\n' >> "$work/src/main.rt"
cat tests/pool_limits.rt >> "$work/src/main.rt"
bash "$work/build.sh" "$1" "$work/test"
openssl genrsa 2048 2>/dev/null | openssl rsa -pubout -out "$work/public.pem" 2>/dev/null
python3 tests/pool_limits.py "$work/test" "$work/public.pem"
