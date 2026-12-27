#!/usr/bin/env bash
set -euo pipefail
sdk=$(mktemp -d)
trap 'rm -rf "$sdk"' EXIT
mkdir -p "$sdk/build" publish
xz -dc .github/rattle/compiler.xz > "$sdk/build/rattle"
sha256sum -c <<EOF
3afba12bb911d5190573d1c0f68495464d0339aaf7f8f4f2093ca90cd20c286c  $sdk/build/rattle
94776ed5dccc97dcf5466286a06589ba72de6e808fc03eb87bdc92a75604d556  .github/rattle/library.tar.gz
EOF
chmod +x "$sdk/build/rattle"
tar -xzf .github/rattle/library.tar.gz -C "$sdk"
bash "$1" "$sdk" "$sdk/service" -O3 --whole-program
if [[ -n ${2:-} ]]; then
  bash "$2" "$sdk"
fi
install -m 755 "$sdk/service" publish/service
cp .github/rattle/{LICENSE,NOTICE,NOTICE.rattle} publish/
