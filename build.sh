#!/bin/sh
# Debian/Ubuntu: sudo apt install aapt apksigner zipalign dalvik-exchange android-sdk-platform-23 default-jdk-headless
set -e
cd "$(dirname "$0")"
J=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
rm -rf build && mkdir -p build/stubs build/classes
# stubs: compile-time only stand-ins for Bluetooth HID classes (API 28), not packaged in the APK
javac --release 8 -Xlint:-options -d build/stubs -cp "$J" stub/android/bluetooth/*.java
javac -encoding utf8 --release 8 -Xlint:-options -nowarn -d build/classes -cp "build/stubs:$J" src/com/pad/kb/*.java
dalvik-exchange --dex --output=build/classes.dex build/classes
# -0 arsc: Android 11+ refuses to install apps whose resources.arsc is compressed
aapt package -f -0 arsc -M AndroidManifest.xml -S res -I "$J" -F build/unsigned.apk
(cd build && aapt add unsigned.apk classes.dex >/dev/null)
zipalign -f 4 build/unsigned.apk build/aligned.apk
[ -f debug.jks ] || keytool -genkeypair -keystore debug.jks -storepass android -keypass android -alias a -keyalg RSA -validity 3650 -dname CN=debug
apksigner sign --ks debug.jks --ks-pass pass:android --out build/efootball-google-book-controller.apk build/aligned.apk
echo "Built build/efootball-google-book-controller.apk"
