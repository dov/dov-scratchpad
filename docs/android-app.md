# Android app

Requirements: JDK 21+ (the scripts default to `/usr/lib/jvm/java-25-openjdk`, override with
`BUILD_JAVA_HOME`) and Android SDK platform 36. minSdk is 26. The camera uses CameraX; the app asks
for the camera, microphone and location permissions only when you use those features.

## Server address and token

The default server address is `Config.DEFAULT_SERVER` in
`android-app/app/src/main/java/com/dovgro/scratchpad/Config.kt`; change it there, or in the app's
settings (⚙). The access token is entered in the app on first start. The app refuses cleartext
HTTP, so the server must be behind HTTPS (see [web-app.md](web-app.md)).

## Build

```sh
cd android-app
tools/build.sh --debug          # debug APK, installed if a phone is connected
./gradlew testDebugUnitTest     # protocol tests (they start the real server.py), search, crop math
```

The tests need `python3` and run the server from `web-app/server/server.py`.

## Release builds

```sh
tools/create-env.sh   # once: creates ~/keys/scratchpad-release.jks and a git-ignored .env
tools/build.sh        # debug APK + signed release APK + signed bundle (.aab)
```

`tools/build.sh --release` installs the release APK instead of the debug one. Signing can be
overridden with `RELEASE_KEYSTORE`, `RELEASE_KEY_ALIAS` and `RELEASE_KS_PASS`.

**Back up the keystore and `.env`**: without them you cannot publish updates of the app.
