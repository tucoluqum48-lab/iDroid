#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# iDroid Ultra: cross-compile the guest injection dylibs (lock / phone) with the
# Android NDK against the bundled link stubs, then arm64e-patch + ad-hoc re-sign
# and stage them into build/assets/daemons for scripts/build-ultra-apk.sh.
#
# Usage: ANDROID_NDK=/path/to/ndk sh scripts/build-ultra-guest.sh
set -e
cd "$(dirname "$0")/.."
NDK="${ANDROID_NDK:-/home/user/hyperglass/android-ndk-r28c}"
HN="$(uname -s | tr 'A-Z' 'a-z')-x86_64"
CLANG="$NDK/toolchains/llvm/prebuilt/$HN/bin/clang"
[ -x "$CLANG" ] || CLANG="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
[ -x "$CLANG" ] || CLANG="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/clang"
[ -x "$CLANG" ] || { echo "clang not found: $CLANG (set ANDROID_NDK)" >&2; exit 1; }
S="$PWD/guest/lock/stubs"
OUT="$PWD/build/assets/daemons"
mkdir -p "$OUT"

build_one() {
  name="$1"; extra="$2"
  # shellcheck disable=SC2086
  "$CLANG" -target arm64-apple-ios16.0 -O2 -ffreestanding -fno-builtin -dynamiclib -nostdlib -fuse-ld=lld \
    -Wl,-fixup_chains -Wl,-adhoc_codesign \
    -Wl,-install_name,/usr/libexec/libidroid_${name}.dylib \
    -Wl,-needed_library,$S/libSystem.B.dylib \
    -Wl,-needed_library,$S/libobjc.A.dylib \
    $extra \
    "guest/${name}/idroid-${name}.c" -o "$OUT/libidroid_${name}.dylib"
  python3 - "$OUT/libidroid_${name}.dylib" <<'PY'
import struct, sys
p = sys.argv[1]
b = bytearray(open(p, 'rb').read())
struct.pack_into('<I', b, 8, 0x80000002)   # CPU_SUBTYPE_ARM64E
open(p, 'wb').write(b)
PY
  "$S/resign_adhoc" "$OUT/libidroid_${name}.dylib" "libidroid_${name}.dylib"
  echo "staged $OUT/libidroid_${name}.dylib"
}

build_one lock  "-Wl,-needed_library,$S/libdispatch.dylib -Wl,-needed_library,$S/Foundation"
cp prebuilt/libidroid_lock.dylib "$OUT/libidroid_lock.dylib"   # FruitFrame 1.2.0 lock dylib (LAContext host face match, PABS) prebuilt
build_one phone ""
cp prebuilt/libidroid_phone.dylib "$OUT/libidroid_phone.dylib"   # + FFCALL01/FFNTF001 haptic tags (Linux cross-build)
build_one photo ""
build_one locspoof "-Wl,-undefined,dynamic_lookup"
cp prebuilt/libidroid_haptic.dylib "$OUT/libidroid_haptic.dylib"   # FruitFrame 1.1.0 prebuilt (arm64e, ad-hoc signed)
if [ -f build/guest-store/libidroid_store.dylib ]; then cp build/guest-store/libidroid_store.dylib "$OUT/libidroid_store.dylib"; else cp prebuilt/libidroid_store.dylib "$OUT/libidroid_store.dylib"; fi     # fork store + AMS biometrics diagnostic dump (Linux cross-build)
# Ultra: QQ / QQ camera crash: -[RgfxTexture canGenerateMipmapLevels] is missing from the kept
# reims-graphics Metal bundle. Add it at runtime with the objc runtime when the bundle loads.
"$CLANG" -target arm64-apple-ios16.0 -O2 -ffreestanding -fno-builtin -dynamiclib -nostdlib -fuse-ld=lld \
  -Wl,-fixup_chains -Wl,-adhoc_codesign \
  -Wl,-install_name,/usr/libexec/libidroid_gpufix.dylib \
  -Wl,-needed_library,$S/libSystem.B.dylib \
  -Wl,-needed_library,$S/libobjc.A.dylib \
  -Wl,-undefined,dynamic_lookup \
  "$PWD/tools/ultra/gpufix.c" -o "$OUT/libidroid_gpufix.dylib"
python3 - "$OUT/libidroid_gpufix.dylib" <<'PATCHEND'
import struct, sys
p = sys.argv[1]
b = bytearray(open(p, 'rb').read())
struct.pack_into('<I', b, 8, 0x80000002)   # CPU_SUBTYPE_ARM64E
open(p, 'wb').write(b)
PATCHEND
"$S/resign_adhoc" "$OUT/libidroid_gpufix.dylib" "libidroid_gpufix.dylib"
echo "staged $OUT/libidroid_gpufix.dylib"
cp guest/store/idroid-inject.conf "$OUT/idroid-inject.conf"
# Keyboard / system haptic feedback library in apps, keyboard extensions (the * rule) and SpringBoard.
# Appended here rather than in the tracked conf: guest/ is part of the iOS-build cache key.
cat >> "$OUT/idroid-inject.conf" <<'EOF'

*=/usr/libexec/libidroid_haptic.dylib
SpringBoard=/usr/libexec/libidroid_haptic.dylib
*=/usr/libexec/libidroid_gpufix.dylib
EOF
echo "ULTRA_GUEST_DYLIBS_OK"