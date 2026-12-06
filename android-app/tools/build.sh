#!/bin/bash
# Builds Dov Scratchpad (com.dovgro.dovscratchpad): debug APK, signed release APK and signed
# release bundle (.aab). Run with --help for usage.
usage() {
    cat <<'EOF'
Usage: tools/build.sh [--debug] [--release] [adb-serial]
       tools/build.sh -h | --help

Builds the debug APK (debug key), the release APK (zipaligned, signed with
the release keystore) and the release bundle (.aab for Google Play, signed
with the same key).

If a device is connected, installs the debug APK on it, or the release APK
with --release. With several devices, pass the adb serial.

Options:
  --debug     build and install only the debug APK (no keystore needed)
  --release   install the release APK instead of the debug one
  -h, --help  show this help

Release signing (override via the environment):
  RELEASE_KEYSTORE   keystore path      (default ~/keys/scratchpad-release.jks)
  RELEASE_KEY_ALIAS  key alias          (default scratchpad)
  RELEASE_KS_PASS    keystore password  (default: RELEASE_KS_PASS=... from
                                         .env in the project root, else
                                         apksigner prompts)
  BUILD_JAVA_HOME    JDK for Gradle     (default /usr/lib/jvm/java-25-openjdk)

Create the keystore and .env once with tools/create-env.sh.
EOF
}
set -e
RELEASE=0
DEBUG_ONLY=0
while [ "${1#-}" != "$1" ]; do
    case "$1" in
        --release) RELEASE=1 ;;
        --debug) DEBUG_ONLY=1 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "build.sh: unknown option $1" >&2; exit 1 ;;
    esac
    shift
done
SERIAL=$1
cd "$(dirname "$0")/.."
# Load the release keystore password from .env (git-ignored) unless already set.
if [ -z "$RELEASE_KS_PASS" ] && [ -f .env ]; then
    export RELEASE_KS_PASS=$(sed -n 's/^RELEASE_KS_PASS=//p' .env | tail -n1)
fi
# An inherited GRADLE_USER_HOME that cannot be created (e.g. a stale /space/... path from
# an IDE environment) breaks the wrapper: fall back to the default.
if [ -n "$GRADLE_USER_HOME" ] && ! mkdir -p "$GRADLE_USER_HOME" 2>/dev/null; then
    echo "build.sh: cannot use GRADLE_USER_HOME=$GRADLE_USER_HOME, using ~/.gradle" >&2
    export GRADLE_USER_HOME="$HOME/.gradle"
fi
# Gradle here needs JDK 25 (an inherited JAVA_HOME such as JDK 27 breaks it); override with BUILD_JAVA_HOME.
export JAVA_HOME=${BUILD_JAVA_HOME:-/usr/lib/jvm/java-25-openjdk}
# JDK 24+ warns when Gradle's native-platform library calls System.load; allow it (the daemon gets the
# same flag from org.gradle.jvmargs in gradle.properties).
export GRADLE_OPTS="${GRADLE_OPTS:+$GRADLE_OPTS }--enable-native-access=ALL-UNNAMED"
if [ "$DEBUG_ONLY" = 1 ]; then
    ./gradlew assembleDebug
    DEBUG_APK=app/build/outputs/apk/debug/app-debug.apk
    echo "Debug APK:   $DEBUG_APK"
    SKIP_RELEASE=1
else
    ./gradlew assembleDebug assembleRelease bundleRelease
fi

if [ -z "$SKIP_RELEASE" ]; then
KEYSTORE=${RELEASE_KEYSTORE:-$HOME/keys/scratchpad-release.jks}
KEY_ALIAS=${RELEASE_KEY_ALIAS:-scratchpad}
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
# An inherited ANDROID_HOME that does not exist (e.g. a stale path from an IDE environment): use the
# sdk.dir Gradle itself uses (local.properties), else the default location.
if [ ! -d "$SDK/build-tools" ]; then
    LOCAL_SDK=$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null | tail -n1)
    for CAND in "$LOCAL_SDK" "$HOME/Android/Sdk"; do
        if [ -n "$CAND" ] && [ -d "$CAND/build-tools" ]; then
            echo "build.sh: no build-tools under $SDK, using $CAND" >&2
            SDK=$CAND
            break
        fi
    done
fi
BT=$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -n1)
if [ -z "$BT" ] || [ ! -x "${BT}apksigner" ]; then
    echo "build.sh: no Android build-tools (apksigner) found under $SDK" >&2
    exit 1
fi
if [ ! -f "$KEYSTORE" ]; then
    echo "build.sh: release keystore $KEYSTORE not found" >&2
    exit 1
fi
PASS_ARGS=()
[ -n "$RELEASE_KS_PASS" ] && PASS_ARGS=(--ks-pass env:RELEASE_KS_PASS)
STOREPASS_ARGS=()
[ -n "$RELEASE_KS_PASS" ] && STOREPASS_ARGS=(-storepass:env RELEASE_KS_PASS)
JARSIGNER=${JAVA_HOME}/bin/jarsigner

OUT=app/build/outputs
DEBUG_APK=$OUT/apk/debug/app-debug.apk
echo "Debug APK:   $DEBUG_APK"

# Align and sign the release APK.
UNSIGNED=$OUT/apk/release/app-release-unsigned.apk
RELEASE_APK=$OUT/apk/release/DovScratchpad-release.apk
ALIGNED=$OUT/apk/release/app-release-aligned.apk
rm -f "$RELEASE_APK" "$RELEASE_APK.idsig" "$ALIGNED"
"${BT}zipalign" -p 4 "$UNSIGNED" "$ALIGNED"
"${BT}apksigner" -J-enable-native-access=ALL-UNNAMED sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" "${PASS_ARGS[@]}" \
    --out "$RELEASE_APK" "$ALIGNED"
rm -f "$ALIGNED"
"${BT}apksigner" -J-enable-native-access=ALL-UNNAMED verify "$RELEASE_APK"
echo "Release APK: $RELEASE_APK (signed)"

# Sign the app bundle (Play takes .aab files signed with jarsigner).
AAB=$OUT/bundle/release/DovScratchpad-release.aab
cp $OUT/bundle/release/app-release.aab "$AAB"
"$JARSIGNER" -keystore "$KEYSTORE" "${STOREPASS_ARGS[@]}" -sigalg SHA256withRSA \
    -digestalg SHA-256 "$AAB" "$KEY_ALIAS" >/dev/null
"$JARSIGNER" -verify "$AAB" | head -n1
echo "Release AAB: $AAB (signed)"
fi

OUT=app/build/outputs
DEBUG_APK=$OUT/apk/debug/app-debug.apk
RELEASE_APK=$OUT/apk/release/DovScratchpad-release.apk
# Install the debug build (or the release build with --release) if a device is connected.
if [ -z "$SERIAL" ]; then
    DEVICES=$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1}')
    N=$(echo "$DEVICES" | grep -c . || true)
    if [ "$N" -eq 0 ]; then
        echo "No device connected; skipping install."
        exit 0
    elif [ "$N" -gt 1 ]; then
        echo "Several devices connected ($(echo $DEVICES)); pass a serial as argument." >&2
        exit 1
    fi
    SERIAL=$DEVICES
fi
if [ "$RELEASE" = 1 ]; then
    APK=$RELEASE_APK
else
    APK=$DEBUG_APK
fi
adb -s "$SERIAL" install -r "$APK"
