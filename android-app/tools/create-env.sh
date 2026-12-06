#!/bin/bash
# Creates the release signing setup for Dov Scratchpad: a new keystore with a random password, and a
# .env file in the project root holding that password (RELEASE_KS_PASS=...), which tools/build.sh reads.
# It refuses to overwrite an existing keystore or .env: losing the key of a published app means it can
# no longer be updated. Back up the keystore and .env somewhere safe after creating them!
# Usage: tools/create-env.sh
# Settings (override via the environment):
#   RELEASE_KEYSTORE  keystore path   (default ~/keys/scratchpad-release.jks)
#   RELEASE_KEY_ALIAS key alias       (default scratchpad)
set -e
cd "$(dirname "$0")/.."
KEYSTORE=${RELEASE_KEYSTORE:-$HOME/keys/scratchpad-release.jks}
KEY_ALIAS=${RELEASE_KEY_ALIAS:-scratchpad}
export JAVA_HOME=${BUILD_JAVA_HOME:-/usr/lib/jvm/java-25-openjdk}

if [ -e .env ]; then
    echo "create-env.sh: WARNING: $PWD/.env already exists; not overwriting it." >&2
    echo "Delete it by hand if you really want to replace it." >&2
    exit 1
fi
if [ -e "$KEYSTORE" ]; then
    echo "create-env.sh: WARNING: keystore $KEYSTORE already exists; not overwriting it." >&2
    echo "If it is the right key, put its password in .env as RELEASE_KS_PASS=... yourself." >&2
    exit 1
fi

PASS=$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)
mkdir -p "$(dirname "$KEYSTORE")"
RELEASE_KS_PASS=$PASS "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -alias "$KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ScratchPad, O=dovgro" \
    -storepass:env RELEASE_KS_PASS -keypass:env RELEASE_KS_PASS
chmod 600 "$KEYSTORE"
( umask 077; echo "RELEASE_KS_PASS=$PASS" > .env )
# Keep the password out of git.
grep -qx '.env' .gitignore 2>/dev/null || echo '.env' >> .gitignore
echo "Created keystore $KEYSTORE (alias $KEY_ALIAS) and .env with its password."
echo "BACK THEM UP: without them you cannot publish updates of the app."
