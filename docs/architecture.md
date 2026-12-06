# Architecture

## Sync model

Every message has a client-generated UUID and keeps its `created_at`. An edit changes the text or
name in place, stamps `edited_at`, and gets a new `seq` so every client picks it up (the latest edit
wins). A delete leaves a tombstone. The server numbers every change with an increasing `seq`, and
each client remembers the last `seq` it has seen, so there are no merge conflicts and no per-client
state on the server.

**Phone.** Local changes go to an outbox and are pushed first, then the server's changes are
pulled. While the app is open an SSE connection gives instant updates; a background job catches up
about every 15 minutes. Images are downloaded when you scroll to them, other files when you tap them.

**Web page.** It keeps its message cards between updates and only adds, replaces or removes the
ones that changed, so images do not reload or flicker when something new arrives.

## HTTP API

| Endpoint | |
|---|---|
| `POST /api/login` / `POST /api/logout` | Sets / clears the cookie used by the web page |
| `GET /api/changes?since=N` | New items and tombstones after `seq` N |
| `POST /api/items` | Add an item (text, or a file already uploaded); idempotent on the id |
| `PUT /api/items/<id>` | Edit the text and/or name (`{"text", "name", "edited_at"}`) |
| `DELETE /api/items/<id>` | Delete an item |
| `PUT /api/blobs/<sha256>` | Upload file contents, verified against the hash |
| `GET /api/blobs/<sha256>` | Download (supports Range, so videos stream) |
| `GET /api/events` | Server-Sent Events: `data: {"seq": N}` whenever something changes |

Auth is `Authorization: Bearer <token>` or the `sp_token` cookie. Files are stored by their sha256
and limited to 100 MB (`SP_MAX_MB`).

## Encrypted messages

Encryption happens in the clients; the server just stores the `text` field, which then looks like

```
sp-enc1:<base64( salt[16] | iv[12] | ciphertext + tag[16] )>
```

* key: PBKDF2-HMAC-SHA256 of the password (Unicode NFC, UTF-8), the salt, 200000 iterations, 32 bytes
* cipher: AES-256-GCM, no additional data, 12-byte random IV per message, the 16-byte tag at the end of the ciphertext
* each device uses one random salt for all its messages (so it derives one key, not one per message); the salt
  travels inside the message, so a message can be decrypted from its own text and the password alone
* a wrong password or damaged text fails the GCM check, and the client shows a locked placeholder
* the clients decrypt for display and search only; the local database, the outbox and the server keep ciphertext

### Encrypted files

An encrypted image or document is an ordinary file item whose stored blob is

```
SPF1 | salt[16] | iv[12] | AES-256-GCM ciphertext + tag[16]        (same key derivation as above)
```

and whose item the server sees as `name: "encrypted"`, `mime: application/octet-stream`, `size` of the blob, `sha256`
of the blob (so the server's hash check and dedup work as usual). The real details are in the item's `text`:
`sp-encf1:<base64(sealed JSON {"name", "mime", "size", "note"?})>`. (A file whose `text` starts with `sp-enc1:` is an
older kind: a plain file with an encrypted note.) The server needs no changes. Converting an existing file makes a new
item (new id, same `created_at`) and deletes the old one, since the contents change.

* Android: `ensureBlob` decrypts to `cache/plain/<sha>`, which is deleted on lock and at startup (as is `cache/exports`);
  a concealed image is shown from a ~20 px shrunk copy, scaled up by the display.
* Web: decrypted bytes live in memory; images become object URLs used only as `<img>` sources and are revoked on hide;
  documents are downloaded as `application/octet-stream` and never opened as pages.
* Offline: `sp-decrypt.py --file BLOB 'sp-encf1:...' [OUTDIR]` writes the original file under its real name.

Code: `Crypto.kt` (Android), the "encryption" section of `index.html` (web), `web-app/tools/sp-decrypt.py` (offline).

## Storage

`$SP_DATA/items.db` (SQLite, WAL mode), `$SP_DATA/blobs/<ab>/<sha256>` for file contents, and
`$SP_DATA/token`. Blobs are immutable and content-addressed.

## Code layout

```
web-app/
  server/server.py        the server (also serves the web UI)
  server/snapshot.py      writes a consistent export of the data for backups
  static/                 the web UI (index.html, PWA manifest)
  tests/                  server and snapshot tests
  tools/                  install-server.sh, make-installer.sh, backup.sh, deploy.sh, systemd units
android-app/
  app/src/main/java/com/dovgro/scratchpad/
    data/                 API client, SQLite, sync (Repo), background worker, search, Markdown,
                          photo crop/resize (Photo, PhotoMath), location (Locator), encryption (Crypto)
    ui/                   Compose screens: chat, bubbles, image viewer, camera and crop, voice, media
  tools/                  build.sh, create-env.sh (release signing)
```

## Tests

```sh
python3 -m unittest discover -s web-app/tests    # server and snapshot tests
cd android-app && ./gradlew testDebugUnitTest     # protocol, Markdown, search, crop math
```

The Android protocol tests start the real `web-app/server/server.py`, so keep both directories together.
