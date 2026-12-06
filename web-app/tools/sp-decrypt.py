#!/usr/bin/env python3
"""Decrypts Dov Scratchpad 🔒 messages offline (for when the app is not at hand).

    sp-decrypt.py 'sp-enc1:...'             # the message text on the command line
    sp-decrypt.py < messages.txt            # or one message per line on stdin
    SP_PASSWORD=... sp-decrypt.py ...       # otherwise the password is asked for

    sp-decrypt.py --file BLOB 'sp-encf1:...' [OUTDIR]
        # an encrypted image or document: BLOB is the stored file (blobs/<ab>/<sha256> on the server, or downloaded from
        # api/blobs/<sha256>), the text is the item's "text" field; writes the original file, under its real name, to OUTDIR

Needs the "cryptography" package (pip install cryptography). The format is described in docs/architecture.md.
"""
import base64, getpass, hashlib, json, os, sys, unicodedata
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

PREFIX = "sp-enc1:"
ITERATIONS = 200_000


def open_sealed(raw: bytes, password: str) -> bytes:
    salt, iv, body = raw[:16], raw[16:28], raw[28:]
    key = hashlib.pbkdf2_hmac("sha256", unicodedata.normalize("NFC", password).encode(), salt, ITERATIONS, 32)
    return AESGCM(key).decrypt(iv, body, None)


def decrypt(stored: str, password: str) -> str:
    return open_sealed(base64.b64decode(stored.strip().split(":", 1)[1]), password).decode()


def decrypt_file(blob: bytes, details: str, password: str, outdir: str) -> str:
    if blob[:4] != b"SPF1":
        raise ValueError("not an encrypted file")
    meta = json.loads(decrypt(details, password))
    name = os.path.basename(meta.get("name") or "file") or "file"
    path = os.path.join(outdir, name)
    if os.path.exists(path):
        raise ValueError(path + " exists already")
    with open(path, "wb") as f:
        f.write(open_sealed(blob[4:], password))
    return path


def main():
    if sys.argv[1:2] == ["--file"]:
        if len(sys.argv) < 4:
            sys.exit(__doc__)
        password = os.environ.get("SP_PASSWORD") or getpass.getpass("Encryption password: ")
        try:
            with open(sys.argv[2], "rb") as f:
                print(decrypt_file(f.read(), sys.argv[3], password, sys.argv[4] if len(sys.argv) > 4 else "."))
        except (InvalidTag, ValueError) as e:
            sys.exit("cannot decrypt: " + (str(e) or "wrong password or damaged data"))
        return
    lines = sys.argv[1:] or [l for l in sys.stdin.read().splitlines() if l.strip()]
    password = os.environ.get("SP_PASSWORD") or getpass.getpass("Encryption password: ")
    status = 0
    for line in lines:
        try:
            print(decrypt(line, password))
        except (InvalidTag, ValueError):
            print("(cannot decrypt: wrong password or damaged text)", file=sys.stderr)
            status = 1
    sys.exit(status)


if __name__ == "__main__":
    main()
