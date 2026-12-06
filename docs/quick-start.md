# Quick start

Dov Scratchpad has three parts: the **server** (also serves the web app), the **Android app**, and the
**web app**. Set up the server first; the apps connect to it with its address and access token.
There are no prebuilt APKs yet, so the Android app is built from source.

## 1. The server

Requires Python 3.9+ and nothing else. To try it on your own computer:

```sh
SP_DATA=./data SP_PORT=3150 python3 web-app/server/server.py
```

Open <http://localhost:3150/> (the web app). On first start the server creates `data/token`; paste
its contents into the page to sign in.

For real use, on a machine with a domain name, the installer sets up the service, nginx, a Let's
Encrypt certificate and backups:

```sh
web-app/tools/make-installer.sh
scp web-app/dist/scratchpad-install.sh newbox:
ssh -t newbox sudo ./scratchpad-install.sh --domain notes.example.org --email you@example.org
```

It prints the address and the access token. Details, options and manual deployment:
[web-app.md](web-app.md). Backups: [backup.md](backup.md).

## 2. The Android app

Requires JDK 21+ and the Android SDK (platform 36); the phone runs Android 8.0 (API 26) or newer.

1. Put your server's address in `Config.DEFAULT_SERVER`
   (`android-app/app/src/main/java/com/dovgro/scratchpad/Config.kt`), or skip this and enter it in
   the app's settings later.
2. Build, and install on a connected phone (USB debugging on) or a running emulator:

   ```sh
   cd android-app
   tools/build.sh --debug
   ```

   The APK is `android-app/app/build/outputs/apk/debug/app-debug.apk`; you can also copy it to a
   phone and open it there (allow installing from unknown sources).
3. Open the app, tap ⚙, enter the server address if it is not the default, and paste the access
   token. Messages start syncing at once.

The app only talks HTTPS, so the server has to be reachable over HTTPS (the installer does this);
a plain `http://localhost` server will not work from the app. Signed release builds and tests:
[android-app.md](android-app.md).

## 3. The web app

Nothing to install: open the server's address in a browser and sign in with the same token. It can
be added to the home screen as a PWA.
