# Scratch Pad

A private "Saved Messages" for your own server: notes, links, photos and files that sync between
your phones and your desktop browser. Add a message on one device and it shows up on the others;
delete it and it disappears everywhere.

* **Android app** (Kotlin, Jetpack Compose) with a *Share to Scratch Pad* target
* **Web app** (single static page) with paste and drag-and-drop
* **Server**: one Python file, standard library only, SQLite + files on disk
* Per-paragraph text direction (first strong character), so Hebrew/Arabic and English mix correctly
* Works offline on the phone: messages and deletes queue up and sync when the network returns
* One user, one access token, HTTPS only

## How it works

Every message is immutable and has a client-generated UUID. A delete leaves a tombstone. The server
numbers every change with an increasing `seq`, and each client remembers the last `seq` it has seen,
so there are no merge conflicts and no per-client state on the server.

| Endpoint | |
|---|---|
| `POST /api/login` / `POST /api/logout` | Sets / clears the cookie used by the web page |
| `GET /api/changes?since=N` | New items and tombstones after `seq` N |
| `POST /api/items` | Add an item (text, or a file already uploaded); idempotent on the id |
| `DELETE /api/items/<id>` | Delete an item |
| `PUT /api/blobs/<sha256>` | Upload file contents, verified against the hash |
| `GET /api/blobs/<sha256>` | Download (supports Range, so videos stream) |
| `GET /api/events` | Server-Sent Events: `data: {"seq": N}` whenever something changes |

Auth is `Authorization: Bearer <token>` or the `sp_token` cookie. Files are stored by their sha256
and limited to 100 MB (`SP_MAX_MB`).

**Sync on the phone:** local changes go to an outbox and are pushed first, then the server's changes
are pulled. While the app is open an SSE connection gives instant updates; a background job
catches up about every 15 minutes. Images are downloaded when you scroll to them, other files when
you tap them.

## Layout

```
web-app/
  server/server.py        the server (also serves the web UI)
  static/                 the web UI (index.html, PWA manifest)
  tests/                  server tests
  tools/                  deploy.sh, systemd unit, one-time nginx/sudo setup
android-app/
  app/src/main/java/com/dovgro/scratchpad/
    data/                 API client, SQLite, sync (Repo), background worker
    ui/                   Compose screens
  tools/                  build.sh, create-env.sh (release signing)
```

## Running the server

Requires Python 3.9+. No packages to install.

```sh
SP_DATA=./data SP_PORT=3150 python3 web-app/server/server.py
```

On first start it creates `$SP_DATA/token`, the access token you paste into the web page and the app.
Open `http://localhost:3150/`.

| Variable | Default | |
|---|---|---|
| `SP_DATA` | `./data` | database, files and token |
| `SP_PORT` / `SP_HOST` | `3150` / `127.0.0.1` | listen address |
| `SP_TOKEN` | contents of `$SP_DATA/token` | access token |
| `SP_MAX_MB` | `100` | largest file |

```sh
python3 -m unittest discover -s web-app/tests    # server tests
```

### Deploying behind nginx

`web-app/tools/deploy.sh [host]` copies the server and UI to `~/scratchpad` on the host over ssh and
runs it as a systemd *user* service (`scratchpad.service`). It also leaves
`~/scratchpad-sudo-setup.sh` on the host; run it once with `sudo`. It enables lingering for the user
and adds a `/scratchpad/` proxy location to the site config (the host name and site file are at the top
of the script). The proxy block turns off buffering, which Server-Sent Events and video streaming need,
and allows 110 MB request bodies.

The server only speaks plain HTTP on localhost, so put it behind HTTPS. The Android app refuses cleartext.

## Building the Android app

Requirements: JDK 21+ (the scripts default to `/usr/lib/jvm/java-25-openjdk`, override with
`BUILD_JAVA_HOME`), Android SDK platform 36. minSdk is 26.

The server address is `Config.DEFAULT_SERVER` in `android-app/app/src/main/java/com/dovgro/scratchpad/Config.kt`;
change it there, or in the app's settings (⚙). The access token is entered in the app on first start.

```sh
cd android-app
tools/build.sh --debug          # debug APK, installed if a phone is connected
./gradlew testDebugUnitTest     # protocol tests; they start the real server.py
```

The tests need `python3` and run the server from `web-app/server/server.py`, so keep both directories together.

For release builds:

```sh
tools/create-env.sh   # once: creates ~/keys/scratchpad-release.jks and a git-ignored .env
tools/build.sh        # debug APK + signed release APK + signed bundle (.aab)
```

**Back up the keystore and `.env`**: without them you cannot publish updates of the app.

## Not included

Editing messages, end-to-end encryption, several users, and notifications while the app is closed
(Android stops idle background connections; this would need a foreground service or a push service).

## License

[MIT](LICENSE)
