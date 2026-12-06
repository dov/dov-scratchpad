# Scratch Pad

A private "Saved Messages" for your own server: notes, links, photos, voice messages and files that
sync between your phones and your desktop browser. Add a message on one device and it shows up on the
others; delete it and it disappears everywhere.

* **Android app** (Kotlin, Jetpack Compose) with a *Share to Scratch Pad* target
* **Web app**: a single static page with paste and drag-and-drop
* **Server**: one Python file, standard library only, SQLite + files on disk
* **Yours**: one user, one access token, HTTPS only, no cloud service in between

<p align="center">
  <img src="docs/images/android-top.png" width="240" alt="Android app: Markdown, Hebrew and an image">
  <img src="docs/images/android-bottom.png" width="240" alt="Android app: image, voice message, location and a list">
</p>

<p align="center">
  <img src="docs/images/web.png" width="520" alt="The web app">
</p>

## Features

* Markdown messages, with per-paragraph text direction so Hebrew/Arabic and English mix correctly
* Photos from a built-in camera (front or back) with crop and Full / Medium / Low resolution
* Voice messages, video and audio playback, a swipeable full-screen image viewer
* Location messages (coordinates and a maps link, no Google Play services needed)
* Search that ignores case, accents and Hebrew niqqud
* Edit and delete; edits and deletes propagate to every device
* Works offline on the phone: changes queue up and sync when the network returns
* Live updates over Server-Sent Events

| | Android | Web |
|---|---|---|
| Notes, links, files | yes | yes |
| Add from other apps | *Share to Scratch Pad* | paste and drag-and-drop |
| Photos | camera, crop, resize | paste or attach |
| Voice message, location | yes | |
| Search, edit, delete | yes | yes |

See [docs/features.md](docs/features.md) for the details.

## Quick start

1. **Server**: run `SP_DATA=./data python3 web-app/server/server.py` and open <http://localhost:3150/>
   (that is also the web app), or use the one-script installer for a server with a domain name.
2. **Android app**: no prebuilt APK yet; build it with `android-app/tools/build.sh --debug`,
   enter your server's address and access token in the app.

Full steps, requirements and the HTTPS note for the app: [docs/quick-start.md](docs/quick-start.md).

## Documentation

| | |
|---|---|
| [docs/quick-start.md](docs/quick-start.md) | Server, Android app and web app in a few steps |
| [docs/web-app.md](docs/web-app.md) | Setting up the server and web app: local, installer, manual deploy, nginx, configuration |
| [docs/backup.md](docs/backup.md) | Backing up and restoring |
| [docs/features.md](docs/features.md) | What each app can do, Markdown, search, camera, location |
| [docs/architecture.md](docs/architecture.md) | Sync model, HTTP API, code layout |
| [docs/android-app.md](docs/android-app.md) | Building, testing and signing the Android app |

## Repository layout

```
web-app/       server (server/), web UI (static/), tests, install and backup tools (tools/)
android-app/   the Android app and its build scripts
docs/          documentation
```

## Not included

End-to-end encryption, several users, video recording, and notifications while the app is closed
(Android stops idle background connections; this would need a foreground service or a push service).

## License

[MIT](LICENSE)
