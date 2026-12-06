#!/bin/bash
# One-time setup of Dov Scratchpad on frogbox. Run it yourself with sudo:
#     sudo ~/scratchpad-sudo-setup.sh
# It (1) lets user services keep running after you log out (loginctl linger), and
# (2) adds an nginx location /scratchpad/ to the dovgro.duckdns.org site that proxies to the
# Dov Scratchpad server on 127.0.0.1:3150. Safe to run more than once; rolls back if nginx -t fails.
set -e
[ "$(id -u)" = 0 ] || { echo "Run with sudo" >&2; exit 1; }
USER_NAME=${SUDO_USER:-dov}
SITE=/etc/nginx/sites-available/dovgro.duckdns.org
SNIPPET=/etc/nginx/snippets/scratchpad.conf
INCLUDE="include snippets/scratchpad.conf;"

loginctl enable-linger "$USER_NAME"

cat > "$SNIPPET" <<'NGINX'
# Dov Scratchpad (managed by scratchpad-sudo-setup.sh)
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
NGINX

if ! grep -qF "$INCLUDE" "$SITE"; then
    cp "$SITE" "$SITE.bak.scratchpad"
    # Insert the include right after the first "index index.html;" (inside the 443 server block).
    awk -v inc="    $INCLUDE" '{print} !done && /^[[:space:]]*index index.html;/ {print ""; print inc; done=1}' \
        "$SITE.bak.scratchpad" > "$SITE"
fi
if nginx -t; then
    systemctl reload nginx
    echo "OK: https://dovgro.duckdns.org/scratchpad/ is wired to 127.0.0.1:3150"
else
    [ -f "$SITE.bak.scratchpad" ] && cp "$SITE.bak.scratchpad" "$SITE"
    nginx -t || true
    echo "nginx -t failed; restored the original site config." >&2
    exit 1
fi
