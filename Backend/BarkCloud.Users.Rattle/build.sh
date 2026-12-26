#!/bin/bash
# Builds the service without checking its proofs, so Rattle guarantees nothing about it.
#
#   ./build.sh RATTLE OUTPUT [OPTION..]
#
# RATTLE is the folder `rattle` of a checkout of github.com/anthropics/rattle, after its ./bootstrap.sh.
# The options go to the compiler. A release needs `-O3 --whole-program`.

set -euo pipefail

rattle=$(realpath "$1")
output=$(realpath -m "$2")
shift 2
cd "$(dirname "$0")"

# Reuse the existing native transport and PostgreSQL driver without changing Configuration.
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
cp src/*.rt "$stage/"
for module in bytes clock failure http2 log metrics pg proto text; do
  sed 's/BarkCloud[.]Configuration/BarkCloud.Users/g' "../BarkCloud.Configuration.Rattle/src/$module.rt" > "$stage/$module.rt"
done
cp ../BarkCloud.Files.Rattle/src/{crypto,hpack,json,jwt}.rt "$stage/"
library=$rattle/library
"${COMPILER:-$rattle/build/rattle}" build --unproved --crate-name users --output "$output" \
  --library-crates core,os,access,heap,global,alloc,std "$@" \
  "core=$library/core/src/lib.rt" \
  "os=$library/os/src/lib.rt,core" \
  "access=$library/access/src/lib.rt,core,os" \
  "heap=$library/heap/src/lib.rt,core,access,os" \
  "global=$library/global/src/lib.rt,core" \
  "alloc=$library/alloc/src/lib.rt,core,global" \
  "std=$library/std/src/lib.rt,core,access,alloc,global,heap,os" \
  "users=$stage/main.rt,core,std"
