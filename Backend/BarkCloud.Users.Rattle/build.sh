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

# Stage the shared native drivers without writing into either source tree.
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
cp src/*.rt src/schema.sql src/descriptors.txt "$stage/"
shared=../BarkCloud.Files.Rattle/src
cp "$shared"/{amqp,bytes,clock,crypto,failure,frames,hpack,http2,id,json,jwt,proto,rpc,text,uri}.rt "$stage/"
for module in pg log metrics; do
  sed 's/BarkCloud[.]Files/BarkCloud.Users/g' "$shared/$module.rt" > "$stage/$module.rt"
done
# The idle socket check needs access to Connection's private stream.
cat src/pg_idle.rt >> "$stage/pg.rt"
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
