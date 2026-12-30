#!/usr/bin/env bash
set -euo pipefail
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
test -n "$SDK"
if [[ ! -f "$SDK/platforms/android-34/android.jar" || ! -x "$SDK/build-tools/34.0.0/aapt2" ]]; then
  sdkmanager "platforms;android-34" "build-tools;34.0.0"
fi
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
mkdir -p out/{classes,dex,test}
javac -encoding UTF-8 -source 8 -target 8 -d out/test src/hu/velociraptor/gpslogger/CsvLog.java CsvLogTest.java
java -cp out/test hu.velociraptor.gpslogger.CsvLogTest
javac -encoding UTF-8 -source 8 -target 8 -classpath "$JAR" -d out/classes $(find src -name '*.java')
"$BT/d8" --min-api 24 --lib "$JAR" --output out/dex $(find out/classes -name '*.class')
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -o out/unsigned.apk
zip -j out/unsigned.apk out/dex/classes.dex
"$BT/zipalign" -f 4 out/unsigned.apk out/aligned.apk
KEY="$(mktemp -d)/gpslogger.p12"
trap 'rm -rf "$(dirname "$KEY")"' EXIT
keytool -genkeypair -keystore "$KEY" -storetype PKCS12 -storepass gpslogger-debug -keypass gpslogger-debug -alias gpslogger -dname "CN=Velociraptor GPS Logger Test" -keyalg RSA -keysize 2048 -validity 3650
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:gpslogger-debug --key-pass pass:gpslogger-debug --out out/Velociraptor-GPS-Logger-v1.0.apk out/aligned.apk
"$BT/apksigner" verify --verbose out/Velociraptor-GPS-Logger-v1.0.apk
"$BT/aapt2" dump badging out/Velociraptor-GPS-Logger-v1.0.apk
