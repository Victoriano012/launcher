#!/usr/bin/env bash
# No-Gradle build: aapt2 -> javac -> d8 -> zipalign -> apksigner.
#   ./build.sh            build/launcher.apk
#   ./build.sh install    also adb install -r on the attached device
# Env: ANDROID_HOME or ANDROID_SDK_ROOT, KEYSTORE (keystore/release.jks), KEYSTORE_PASS (android).
set -euo pipefail
cd "$(dirname "$0")"
die() { echo "build.sh: $*" >&2; exit 1; }

# Android SDK: highest build-tools, platform android-36.
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
for d in /opt/homebrew/share/android-commandlinetools "$HOME/Library/Android/sdk"; do
  if [[ -z $SDK && -d $d ]]; then SDK=$d; fi
done
JAR=$SDK/platforms/android-36/android.jar
BT=$SDK/build-tools/$(ls "$SDK/build-tools" 2>/dev/null | sort -t. -k1,1n -k2,2n -k3,3n | tail -1 || true)
[[ -f $JAR && -x $BT/aapt2 ]] \
  || die "Android SDK not found at '$SDK' (needs platforms;android-36 and build-tools): set ANDROID_HOME"

# JDK on PATH (d8 and apksigner are scripts that call java). macOS /usr/bin/javac is a stub that fails without a JDK.
if ! javac -version >/dev/null 2>&1; then
  for d in /opt/homebrew/opt/openjdk@21/bin /opt/homebrew/opt/openjdk/bin; do
    if [[ -x $d/javac ]]; then PATH=$d:$PATH; break; fi
  done
  javac -version >/dev/null 2>&1 || die "JDK not found: brew install openjdk@21"
fi

CODE=$(( ($(date +%s) - 1798761600) / 60 ))   # minutes since 2027-01-01 UTC: always increasing
NAME=1.0.$CODE

rm -rf build
mkdir -p build/gen build/classes build/dex

# Resources
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$JAR" --manifest AndroidManifest.xml --java build/gen \
  --min-sdk-version 31 --target-sdk-version 36 \
  --version-code "$CODE" --version-name "$NAME" --replace-version build/res.zip

# Compile + dex
find src build/gen -name '*.java' > build/sources.txt
LIBS=(libs/*.jar)   # Shizuku client (MIT), from Maven Central dev.rikka.shizuku:{api,provider,shared,aidl}:13.1.5
javac -nowarn -Xlint:-options -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$JAR:$BT/core-lambda-stubs.jar" -cp "$(IFS=:; echo "${LIBS[*]}")" -d build/classes @build/sources.txt
jar cf build/classes.jar -C build/classes .
"$BT/d8" --release --min-api 31 --lib "$JAR" --output build/dex build/classes.jar "${LIBS[@]}"

# Package + sign
zip -q -j build/unsigned.apk build/dex/classes.dex
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
# Updates must be signed with the same key: the keystore is only created when missing, and is not in git.
KS=${KEYSTORE:-keystore/release.jks}
export KEYSTORE_PASS=${KEYSTORE_PASS:-android}
if [[ ! -f $KS ]]; then
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -keystore "$KS" -storepass:env KEYSTORE_PASS -keypass:env KEYSTORE_PASS \
    -alias launcher -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=launcher"
fi
"$BT/apksigner" sign --ks "$KS" --ks-key-alias launcher \
  --ks-pass env:KEYSTORE_PASS --key-pass env:KEYSTORE_PASS --out build/launcher.apk build/aligned.apk
echo "$NAME" > build/version.txt

if [[ ${1:-} == install ]]; then
  ADB=$SDK/platform-tools/adb
  [[ -x $ADB ]] || ADB=adb
  "$ADB" install -r build/launcher.apk
fi
echo "version=$NAME"
