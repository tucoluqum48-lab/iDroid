#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later

# Builds the App Store / iCloud / Anisette / FairPlay guest components (guest/store,
# arm64e, iOS SDK) into build/guest-store/:
#   redwood_anisetted, redwood_fpdec, redwood_bio_ctl, libidroid_store.dylib,
#   idroid-inject.conf.
# Clones and caches apple-auth + mbedtls into work/src/ and cross-compiles them
# statically for arm64e iOS.
set -eu
cd "$(dirname "$0")/.."

APPLE_AUTH_URL="https://github.com/apple-auth/apple-auth.git"
APPLE_AUTH_REV="e8d4002c6eb51944d5aa05b0f45d035205939e0b"
MBEDTLS_URL="https://github.com/Mbed-TLS/mbedtls.git"
MBEDTLS_REV="107ea89daaefb9867ea9121002fbbdf926780e98"

SRC_ROOT="work/src"
APPLE_AUTH_DIR="$SRC_ROOT/apple-auth"
MBEDTLS_DIR="$SRC_ROOT/mbedtls"
PATCH_FILE="$PWD/guest/store/apple-auth-store-v1-md.patch"

O="build/guest-store"
OBJ="$O/obj"
mkdir -p "$SRC_ROOT" "$OBJ/mbedtls" "$OBJ/apple-auth" "$O/aa_inc/apple_auth"

sync_repo() {
  dir="$1"
  url="$2"
  rev="$3"
  if [ ! -d "$dir/.git" ]; then
    mkdir -p "$dir"
    git -C "$dir" init -q
    git -C "$dir" remote add origin "$url"
  fi
  if ! git -C "$dir" cat-file -e "$rev^{commit}" 2>/dev/null; then
    git -C "$dir" fetch -q --depth 1 origin "$rev"
  fi
  if [ "$(git -C "$dir" rev-parse -q --verify HEAD 2>/dev/null || true)" != "$rev" ]; then
    git -C "$dir" checkout -q -f --detach "$rev"
    git -C "$dir" clean -fdq
  fi
}

sync_repo "$MBEDTLS_DIR" "$MBEDTLS_URL" "$MBEDTLS_REV"
if ! git -C "$MBEDTLS_DIR" diff --quiet; then
  git -C "$MBEDTLS_DIR" checkout -q -- .
  git -C "$MBEDTLS_DIR" clean -fdq
fi

sync_repo "$APPLE_AUTH_DIR" "$APPLE_AUTH_URL" "$APPLE_AUTH_REV"
if [ -n "$(git -C "$APPLE_AUTH_DIR" status --porcelain)" ]; then
  if ! git -C "$APPLE_AUTH_DIR" apply --reverse --check "$PATCH_FILE" >/dev/null 2>&1; then
    git -C "$APPLE_AUTH_DIR" checkout -q -- .
    git -C "$APPLE_AUTH_DIR" clean -fdq
    git -C "$APPLE_AUTH_DIR" apply "$PATCH_FILE"
  fi
else
  git -C "$APPLE_AUTH_DIR" apply "$PATCH_FILE"
fi

SDK_FLAGS="-arch arm64e -miphoneos-version-min=27.0"
CC="xcrun -sdk iphoneos clang $SDK_FLAGS"
CXX="xcrun -sdk iphoneos clang++ $SDK_FLAGS"
AR="$(xcrun -sdk iphoneos -f ar)"
RANLIB="$(xcrun -sdk iphoneos -f ranlib)"
JOBS="${JOBS:-$(sysctl -n hw.ncpu 2>/dev/null || nproc 2>/dev/null || echo 4)}"

# Static export header for apple-auth (replaces CMake generate_export_header).
cat > "$O/aa_inc/apple_auth/export.h" <<'EOF'
#pragma once
#define APPLE_AUTH_EXPORT
#define APPLE_AUTH_NO_EXPORT
EOF

# Cross-compile MbedTLS (crypto + x509 + tls) into a static archive.
MBED_LIB="$O/libmbedtls_all.a"
rm -f "$MBED_LIB"
MBED_OBJS=""
MBED_PIDS=""
MBED_N=0
for src in "$MBEDTLS_DIR"/library/*.c; do
  base="$(basename "$src" .c)"
  obj="$OBJ/mbedtls/$base.o"
  MBED_OBJS="$MBED_OBJS $obj"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ]; then
    $CC -Os -I"$MBEDTLS_DIR/include" -I"$MBEDTLS_DIR/library" -c "$src" -o "$obj" &
    MBED_PIDS="$MBED_PIDS $!"
    MBED_N=$((MBED_N + 1))
    if [ "$MBED_N" -ge "$JOBS" ]; then
      for pid in $MBED_PIDS; do wait "$pid"; done
      MBED_PIDS=""
      MBED_N=0
    fi
  fi
done
for pid in $MBED_PIDS; do wait "$pid"; done
"$AR" rcs "$MBED_LIB" $MBED_OBJS
"$RANLIB" -no_warning_for_no_symbols "$MBED_LIB"

# Cross-compile apple-auth core + store_core into a static archive.
AA_LIB="$O/libapple_auth.a"
rm -f "$AA_LIB"
AA_SRCS="
  src/adi/core.cpp
  src/adi/ios.cpp
  src/adi/key_derivation.cpp
  src/adi/file_key/mutation.cpp
  src/adi/state.cpp
  src/adi/otp.cpp
  src/adi/mac.cpp
  src/adi/android.cpp
  src/adi/parameters.cpp
  src/adi/provisioning.cpp
  src/adi/provisioning/mixer.cpp
  src/adi/provisioning/seed.cpp
  src/api/c_api.cpp
  src/crypto/crypto.cpp
  src/crypto/session_crypto.cpp
  src/crypto/srp.cpp
  src/sap/session.cpp
  src/sap/certificate.cpp
  src/store/core.cpp
"
AA_OBJS=""
AA_PIDS=""
AA_N=0
for rel in $AA_SRCS; do
  src="$APPLE_AUTH_DIR/$rel"
  tag="$(echo "$rel" | tr '/.' '__')"
  obj="$OBJ/apple-auth/$tag.o"
  AA_OBJS="$AA_OBJS $obj"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ] || [ "$PATCH_FILE" -nt "$obj" ]; then
    $CXX -std=c++20 -Os -DAPPLE_AUTH_STATIC_DEFINE \
      -I"$APPLE_AUTH_DIR/include" -I"$APPLE_AUTH_DIR/src" \
      -I"$O/aa_inc" -I"$MBEDTLS_DIR/include" \
      -c "$src" -o "$obj" &
    AA_PIDS="$AA_PIDS $!"
    AA_N=$((AA_N + 1))
    if [ "$AA_N" -ge "$JOBS" ]; then
      for pid in $AA_PIDS; do wait "$pid"; done
      AA_PIDS=""
      AA_N=0
    fi
  fi
done
for pid in $AA_PIDS; do wait "$pid"; done
"$AR" rcs "$AA_LIB" $AA_OBJS
"$RANLIB" -no_warning_for_no_symbols "$AA_LIB"

# Build guest binaries and dylib into build/guest-store/.
$CXX -std=c++20 -Os -Wall -fobjc-arc \
  -Iguest/store -I"$APPLE_AUTH_DIR/include" -I"$O/aa_inc" -I"$MBEDTLS_DIR/include" \
  guest/store/redwood_anisetted.mm guest/store/redwood_fp_enroll.cpp guest/store/redwood_fp_f2.c "$AA_LIB" "$MBED_LIB" \
  -framework Foundation -framework Security -framework CoreFoundation -framework Network \
  -o "$O/redwood_anisetted"
codesign -f -s - "$O/redwood_anisetted"

$CC -Os -Wall -Iguest/installer -Iguest/store \
  -framework Foundation -framework Security \
  guest/store/redwood_fpdec.c -o "$O/redwood_fpdec"
codesign -f -s - "$O/redwood_fpdec"

$CC -Os -Wall -Iguest/store \
  -framework Foundation \
  guest/store/redwood_bio_ctl.c -o "$O/redwood_bio_ctl"
codesign -f -s - "$O/redwood_bio_ctl"

$CC -dynamiclib -Wl,-not_for_dyld_shared_cache -Wl,-install_name,/usr/libexec/libidroid_store.dylib \
  -Os -Wall -fobjc-arc -Iguest/store \
  -framework Foundation -framework CoreFoundation -framework Security -lobjc \
  -Wl,-U,_bootstrap_look_up -Wl,-U,_bootstrap_look_up2 \
  -Wl,-U,_xpc_connection_create_mach_service \
  -Wl,-U,_MGCopyAnswer -Wl,-U,_MobileInstallationCheckCapabilitiesMatch \
  guest/store/inject_store26.m guest/store/fishhook.c \
  -o "$O/libidroid_store.dylib"
codesign -f -s - "$O/libidroid_store.dylib"


# ---- zero-VM NAC daemon (redwood_nacd): libunicorn_arm64.a + libipa_nac_ios.a ----
UNICORN_SHA="d568885d64c89db5b9a722f0c1bef05aa92f84ca"
IOSSTORE_SHA="9883225cbacb7af257477d009eaa2ef1dda2abba"
UNICORN_DIR="$SRC_ROOT/unicorn"
IOSSTORE_DIR="$SRC_ROOT/iOSStore"
SDK_PATH="$(xcrun --sdk iphoneos --show-sdk-path)"
sync_repo "$UNICORN_DIR" "https://github.com/unicorn-engine/unicorn.git" "$UNICORN_SHA"
sync_repo "$IOSSTORE_DIR" "https://github.com/WindySha/iOSStore.git" "$IOSSTORE_SHA"

python3 - "$UNICORN_DIR" <<'PYWX'
import pathlib, sys
p = pathlib.Path(sys.argv[1]) / "qemu/accel/tcg/translate-all.c"
if p.exists():
    t = p.read_text(encoding="utf-8")
    if "RW_IOS_STRICT_WX_PATCHED" not in t:
        t = t.replace("PROT_READ | PROT_WRITE | PROT_EXEC",
                      "PROT_READ | PROT_WRITE /* RW_IOS_STRICT_WX_PATCHED */")
        p.write_text(t, encoding="utf-8")
PYWX

if [ ! -s "$O/libunicorn_arm64.a" ]; then
  cmake -S "$UNICORN_DIR" -B "$OBJ/unicorn-build" -G Ninja \
    -DCMAKE_SYSTEM_NAME=Darwin \
    -DCMAKE_OSX_ARCHITECTURES=arm64 \
    -DCMAKE_OSX_SYSROOT="$SDK_PATH" \
    -DCMAKE_C_COMPILER="$(xcrun --sdk iphoneos -f clang)" \
    -DCMAKE_CXX_COMPILER="$(xcrun --sdk iphoneos -f clang++)" \
    -DCMAKE_C_FLAGS="-target arm64-apple-ios26.0 -O2" \
    -DCMAKE_CXX_FLAGS="-target arm64-apple-ios26.0 -O2" \
    -DUNICORN_ARCH=aarch64 -DBUILD_SHARED_LIBS=OFF \
    -DUNICORN_BUILD_TESTS=OFF -DUNICORN_INSTALL=OFF
  cmake --build "$OBJ/unicorn-build" --target unicorn -j "$JOBS"
  if [ -f "$OBJ/unicorn-build/libunicorn.a" ]; then cp -f "$OBJ/unicorn-build/libunicorn.a" "$O/libunicorn_arm64.a"; else cp -f "$OBJ/unicorn-build/libunicorn-static.a" "$O/libunicorn_arm64.a"; fi
cp -f "$OBJ/unicorn-build/libunicorn-common.a" "$O/libunicorn_common.a" 2>/dev/null || cp -f "$OBJ/unicorn-build/unicorn-common/libunicorn-common.a" "$O/libunicorn_common.a"
cp -f "$OBJ/unicorn-build/libaarch64-softmmu.a" "$O/libaarch64_softmmu.a"
fi

IOSSTORE_CPP="$IOSSTORE_DIR/app/src/main/cpp"
mkdir -p "$OBJ/ipa_nac"
NAC_OBJS=""
for rel in \
  assets/apfs.cpp assets/decmpfs.cpp assets/dyld_cache.cpp assets/dyld_export.cpp \
  assets/lzbitmap.cpp assets/lzfse.cpp assets/sap_aea.cpp assets/sap_archive.cpp \
  assets/sap_remote.cpp assets/sap_system_os.cpp \
  core/bytes.cpp core/compress.cpp core/crypto.cpp core/crypto_aes.cpp \
  core/crypto_p256.cpp core/crypto_rsa.cpp core/der.cpp core/error.cpp \
  core/fmt.cpp core/fs.cpp core/http.cpp core/io.cpp core/json.cpp \
  core/log.cpp core/operation.cpp core/strings.cpp core/timeutil.cpp \
  core/url.cpp core/zip.cpp \
  emu/unicorn_engine.cpp \
  sap/arm64_compat.cpp sap/machfixups.cpp sap/machimage.cpp \
  sap/sap_images.cpp sap/sap_machine.cpp sap/sap_prelinked.cpp \
  sap/sap_shims.cpp sap/sap_util.cpp ; do
  obj="$OBJ/ipa_nac/$(echo "$rel" | tr '/.' '__').o"
  NAC_OBJS="$NAC_OBJS $obj"
  xcrun --sdk iphoneos clang++ -arch arm64 -miphoneos-version-min=27.0 -isysroot "$SDK_PATH" -std=c++20 -O2 \
    -I"$IOSSTORE_CPP" -isystem "$UNICORN_DIR/include" \
    -c "$IOSSTORE_CPP/$rel" -o "$obj"
done
rm -f "$O/libipa_nac_ios.a"
"$AR" rcs "$O/libipa_nac_ios.a" $NAC_OBJS

xcrun --sdk iphoneos clang++ -arch arm64 -miphoneos-version-min=27.0 \
  -std=c++20 -Os -Wall -fobjc-arc -Iguest/store -I"$UNICORN_DIR/include" -I"$IOSSTORE_CPP" \
  guest/store/redwood_nacd.mm "$O/libipa_nac_ios.a" "$O/libunicorn_arm64.a" "$O/libunicorn_common.a" "$O/libaarch64_softmmu.a" \
  -framework Foundation -framework Security -framework CoreFoundation -lz -lcompression \
  -o "$O/redwood_nacd"
codesign -f -s - "$O/redwood_nacd"

cp guest/store/idroid-inject.conf "$O/idroid-inject.conf"
ls -l "$O/redwood_anisetted" "$O/redwood_fpdec" "$O/redwood_bio_ctl" "$O/libidroid_store.dylib" "$O/redwood_nacd" "$O/idroid-inject.conf"
