#!/bin/sh
# Builds iDroid Ultra APK from app/ and prebuilt native assets in build/.
set -e
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-/home/user/hyperglass/android-sdk}"
BT="$SDK/build-tools/37.0.0"
JAR="$SDK/platforms/android-37.0/android.jar"
O=build/apk
rm -rf "$O" && mkdir -p "$O/classes" "$O/hidden-classes" "$O/dex" "$O/gen" "$O/lib/arm64-v8a"
"$BT/aapt2" compile --dir app/res -o "$O/res.zip"
"$BT/aapt2" link --debug-mode -o "$O/base.apk" -I "$JAR" --manifest app/AndroidManifest.xml --java "$O/gen" \
  --version-code "${VERSION_CODE:-20261237}" --version-name "${VERSION_NAME:-1.0.0}" "$O/res.zip"
if [ -d app/hidden-api ]; then
  javac --release 8 -Xlint:-options -cp "$JAR" -d "$O/hidden-classes" $(find app/hidden-api -name '*.java')
fi
RUNTIME_JARS="$(ls app/libs/runtime/*.jar 2>/dev/null || true)"
JAVAC_CP="$JAR:$O/hidden-classes"
[ -f app/libs/xposed-api-82.jar ] && JAVAC_CP="$JAVAC_CP:app/libs/xposed-api-82.jar"
for rj in $RUNTIME_JARS; do JAVAC_CP="$JAVAC_CP:$rj"; done
javac --release 8 -Xlint:-options -cp "$JAVAC_CP" -d "$O/classes" $(find app/src "$O/gen" -name '*.java')
find "$O/classes" -name '*.class' > "$O/dex-args.txt"
for rj in $RUNTIME_JARS; do printf '%s\n' "$rj" >> "$O/dex-args.txt"; done
"$BT/d8" --lib "$JAR" --min-api 26 --output "$O/dex" "@$O/dex-args.txt"
(cd "$O/dex" && zip -q -j ../base.apk classes.dex)

# Native executables and libraries
cp "${IKERNEL:-build/android/ikernel}" "$O/lib/arm64-v8a/libikernel.so"
cp build/android/fwprep "$O/lib/arm64-v8a/libfwprep.so"
NDK="${ANDROID_NDK:-/home/user/hyperglass/android-ndk-r28c}"
CC="$NDK/toolchains/llvm/prebuilt/$(ls "$NDK/toolchains/llvm/prebuilt" | head -1)/bin/aarch64-linux-android29-clang"
"$CC" -O2 -Wall -Wextra -shared -fPIC -o "$O/lib/arm64-v8a/libidroidpanel.so" app/jni/display.c app/jni/video.c \
  -landroid -lnativewindow -llog -ldl
"$CC" -O2 -Wall -Wextra -fPIE -pie -o "$O/lib/arm64-v8a/libidroidrelay.so" tools/display-relay.c
for f in build/libs/*.so; do
  b="$(basename "$f")"
  case "$b" in
    libikernel.so|libfwprep.so|libidroidpanel.so|libidroidrelay.so) ;;
    *) cp "$f" "$O/lib/arm64-v8a/$b" ;;
  esac
done
(cd "$O" && zip -q base.apk lib/arm64-v8a/*.so)

# Complete assets assembled from the 0.10-compatible baseline plus author store daemons
cp -a build/assets "$O/assets"
if [ -d app/assets ]; then cp -a app/assets/. "$O/assets/"; fi
(cd "$O" && zip -q -r base.apk assets)

"$BT/zipalign" -f 4 "$O/base.apk" "$O/aligned.apk"
KS=build/ultra.keystore
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias ultra -keyalg RSA \
  -keysize 2048 -validity 10000 -dname "CN=iDroid debug" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --out "$O/idroid-ultra.apk" "$O/aligned.apk"
ls -l "$O/idroid-ultra.apk"
echo "build-ultra-apk: version $VERSION_NAME"