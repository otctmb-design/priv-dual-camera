#!/bin/sh
# Builds Priv.apk with Ubuntu's Android tools (no Gradle needed).
#   apt install aapt dalvik-exchange android-sdk-build-tools apksigner zipalign openjdk-17-jdk
# Android 14 APIs and resources come from Robolectric's android-all jar (Maven Central):
#   https://repo1.maven.org/maven2/org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar
# Pass its path as the first argument, or put it at /tmp/aall/android-all-14.jar.
set -e
cd "$(dirname "$0")"
JAR=${1:-/tmp/aall/android-all-14.jar}
BT=/usr/lib/android-sdk/build-tools/debian
rm -rf build && mkdir -p build/gen build/classes
aapt package -f -m -J build/gen -M AndroidManifest.xml -S res -I "$JAR" -F build/unsigned.apk
javac -nowarn -Xlint:-options --release 8 -classpath "$JAR" -d build/classes \
  $(find src build/gen -name '*.java')
"$BT/dx" --dex --min-sdk-version=26 --output=build/classes.dex build/classes
cp build/classes.dex classes.dex
aapt add build/unsigned.apk classes.dex
rm classes.dex
zipalign -f -p 4 build/unsigned.apk build/aligned.apk
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias bothcam -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=BothCam"
fi
apksigner sign --v2-signing-enabled true --v3-signing-enabled true --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out Priv.apk build/aligned.apk
apksigner verify --print-certs Priv.apk | head -3
echo "Built Priv.apk"
