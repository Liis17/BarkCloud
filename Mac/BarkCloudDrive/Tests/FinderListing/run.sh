#!/usr/bin/env bash
# Run from any directory. SWIFTC can select a non-system toolchain.
set -eu
here="$(cd "$(dirname "$0")" && pwd)"
fs="$here/../../BarkCloudFS"
build="$(mktemp -d)"
trap 'rm -rf "$build"' EXIT
swiftc="${SWIFTC:-swiftc}"
modules=(BarkCloudKit); flags=(-swift-version 5 -O); libs=(-lBarkCloudKit)
if [[ "$(uname -s)" == Darwin ]]; then
    suffix=dylib; flags+=(-target "$(uname -m)-apple-macos15.4")
    libs+=(-framework FileProvider -framework UniformTypeIdentifiers)
else
    suffix=so; modules+=(FileProvider UniformTypeIdentifiers); libs+=(-lFileProvider -lUniformTypeIdentifiers)
fi
for m in "${modules[@]}"; do
    "$swiftc" "${flags[@]}" -emit-library -emit-module -module-name "$m" \
        -emit-module-path "$build/$m.swiftmodule" "$here/$m.swift" -o "$build/lib$m.$suffix"
done
extra=(-module-name FinderListingTestHost)
if [[ ${1:-} == --bench ]]; then
    file=Mac/BarkCloudDrive/BarkCloudFS/BarkCloudEnumerator.swift
    git -C "$here" show "${FINDER_BASE:-dbaf8d5791f277a551a8462bcf571485247db676}:$file" > "$build/orig.swift"
    { head -n 3 "$build/orig.swift"
      sed -n '/^final class BarkCloudEnumerator:/,/^}/p' "$build/orig.swift" | sed 's/^final class BarkCloudEnumerator:/final class BeforeEnumerator:/'
    } > "$build/Before.swift"
    extra+=(-D FINDER_BENCH "$build/Before.swift")
fi
"$swiftc" "${flags[@]}" -I "$build" -L "$build" "${libs[@]}" -Xlinker -rpath -Xlinker "$build" \
    "$fs/BarkCloudItemCache.swift" "$fs/BarkCloudEnumerator.swift" "$fs/BarkCloudFileProviderItem.swift" \
    "${extra[@]}" "$here/FinderListingTests.swift" -o "$build/FinderListingTests"
"$build/FinderListingTests" "$@"
