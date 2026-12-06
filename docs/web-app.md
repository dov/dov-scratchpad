# Setting up the web app and server

The server is one Python file (`web-app/server/server.py`, standard library only) that also serves
the web UI from `web-app/static/`. Data lives in a directory: an SQLite database, the uploaded
files and the access token. There are three ways to run it.

| | For |
|---|---|
| [Locally](#1-run-it-locally) | trying it out, development |
| [The installer](#2-install-on-a-new-server) | a fresh Ubuntu/Debian server with a domain name (recommended) |
| [Manual deploy](#3-deploy-to-an-existing-host) | a host you already run, as a systemd user service behind your own nginx |

## Configuration

| Variable | Default | |
|---|---|---|
| `SP_DATA` | `./data` | database, files and token |
| `SP_PORT` / `SP_HOST` | `3150` / `127.0.0.1` | listen address |
| `SP_TOKEN` | contents of `$SP_DATA/token` | access token |
| `SP_MAX_MB` | `100` | largest file |

On first start the server creates `$SP_DATA/token`, a random access token. Paste it into the web
page and the Android app. To rotate it, replace the file's contents and restart the server (every
device then has to log in again). There is one user and one token.

The server only speaks plain HTTP and defaults to localhost. Always put it behind HTTPS; the
Android app refuses cleartext.

## 1. Run it locally

Requires Python 3.9+.

```sh
SP_DATA=./data SP_PORT=3150 python3 web-app/server/server.py
```

Open <http://localhost:3150/> and paste the token from `data/token`. Run the tests with:

```sh
python3 -m unittest discover -s web-app/tests
```

## 2. Install on a new server

`install-server.sh` sets up a fresh Ubuntu/Debian machine:

* the Python server as a hardened systemd service (`scratchpad.service`) under its own `scratchpad` user
* nginx in front, with buffering off (needed for Server-Sent Events and video streaming) and
  request bodies up to `SP_MAX_MB` + 10 MB
* a Let's Encrypt certificate via certbot, renewed automatically
* an hourly backup snapshot timer (see [backup.md](backup.md))

Before you start, point a DNS record (A and AAAA) for your domain at the machine and open ports
22, 80 and 443. Then, from a checkout:

```sh
web-app/tools/make-installer.sh                      # writes web-app/dist/scratchpad-install.sh
scp web-app/dist/scratchpad-install.sh newbox:
ssh -t newbox sudo ./scratchpad-install.sh --domain notes.example.org --email you@example.org
```

`make-installer.sh` builds one self-extracting file: the installer with the server and UI appended.
You can also run `web-app/tools/install-server.sh` straight from a checkout on the target machine,
and it uses the code next to it.

When it finishes it prints the address and the access token for the app.

| Option | |
|---|---|
| `--domain NAME` | public host name (required unless `--no-tls`) |
| `--email ADDR` | address for Let's Encrypt expiry notices |
| `--backup-user USER` | login that may read the backup export over ssh (default: the sudo user) |
| `--port N` | local port of the Python server (default 3150) |
| `--max-mb N` | largest file accepted (default 100) |
| `--no-tls` | plain HTTP on port 80 only, for testing or an existing TLS proxy |

**Layout on the server**

| Path | |
|---|---|
| `/opt/scratchpad` | the code |
| `/var/lib/scratchpad/data` | database, files and token (private to the `scratchpad` user) |
| `/var/lib/scratchpad/export` | the consistent copy that backups pull |
| `/etc/nginx/sites-available/scratchpad.conf` | the nginx site |

**Upgrading.** Rebuild the installer and run it again. Code is replaced; data, token and the nginx
site are kept (delete the site file and re-run to regenerate it).

**Operating it**

```sh
systemctl status scratchpad
journalctl -u scratchpad -f
sudo systemctl restart scratchpad
```

If the certificate step fails, the site stays on plain HTTP and the script exits non-zero. Check the
DNS record and that ports 80/443 are reachable, then run it again.

## 3. Deploy to an existing host

`web-app/tools/deploy.sh [host]` copies the server and UI to `~/scratchpad` on the host over ssh
and runs it as a systemd *user* service (`scratchpad.service`, data in `~/scratchpad-data`). It also
installs the snapshot timer, and prints the access token.

```sh
web-app/tools/deploy.sh myhost
```

The script also leaves `~/scratchpad-sudo-setup.sh` on the host. Run it once with `sudo`: it enables
lingering for the user (so the service survives logout) and adds a `/scratchpad/` proxy location to
the nginx site. The host name and site file are set at the top of `web-app/tools/frogbox-sudo-setup.sh`;
edit them for your host before deploying.

The proxy block it installs is the part to copy if you configure nginx yourself:

```nginx
location = /scratchpad { return 301 /scratchpad/; }
location /scratchpad/ {
    proxy_pass http://127.0.0.1:3150/;
    proxy_http_version 1.1;
    proxy_set_header Connection "";
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_buffering off;            # Server-Sent Events and video streaming
    proxy_request_buffering off;    # stream big uploads straight through
    proxy_read_timeout 1h;
    client_max_body_size 110m;
}
```

Day to day: `systemctl --user status scratchpad`, `journalctl --user -u scratchpad -f`.

## Using the web app

Open the site, paste the token once (it is stored in a cookie), then type, paste or drag files in.
It can be installed to the home screen as a PWA. The Android app connects to the same address
(set it in the app's settings) with the same token.
