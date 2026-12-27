#!/bin/sh
set -e
cd "$(dirname "$0")/.."
BT=/home/user/hyperglass/android-sdk/build-tools/37.0.0
JAR=/home/user/hyperglass/android-sdk/platforms/android-37.0/android.jar
O=build/overlay
rm -rf "$O" && mkdir -p "$O"
"$BT/aapt2" compile --dir overlay/res -o "$O/res.zip"
"$BT/aapt2" link -o "$O/unsigned.apk" -I "$JAR" --manifest overlay/AndroidManifest.xml "$O/res.zip"
"$BT/zipalign" -f 4 "$O/unsigned.apk" "$O/aligned.apk"
"$BT/apksigner" sign --ks build/ultra.keystore --ks-pass pass:android --key-pass pass:android --out build/assets/ultra/privacy-overlay.apk "$O/aligned.apk"
ls -lh build/assets/ultra/privacy-overlay.apk
