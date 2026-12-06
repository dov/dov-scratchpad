#!/usr/bin/env python3
"""Writes a consistent copy of the Dov Scratchpad data to an export directory, for backups.

Why: the live data directory is private to the server (mode 700) and its SQLite database is in WAL
mode, so a plain rsync of it can catch a half-written state. A backup computer should pull the
export directory instead. Run it from a timer (see tools/); standard library only.

Environment:
  SP_DATA    data directory          (default ./data)
  SP_EXPORT  export directory        (default $SP_DATA/export)

The export directory holds
  items.db   a consistent snapshot (SQLite online backup API), integrity-checked, replaced atomically
  blobs/     hardlinks to the live blob files, so no extra disk space; a blob whose item was deleted
             disappears from here on the next run (unless the snapshot still references it)
  token      a copy of the access token

Files are created with the caller's umask, so run the service with UMask=0027 to make the export
readable by a backup group.
"""
import os
import shutil
import sqlite3
import sys


def _blob_files(root):
    """Yields (sha, path) for every blob under root/ab/<sha>."""
    try:
        shards = list(os.scandir(root))
    except FileNotFoundError:
        return
    for shard in shards:
        if shard.is_dir():
            for f in os.scandir(shard.path):
                if f.is_file():
                    yield f.name, f.path


def _link(src, dst):
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    try:
        os.link(src, dst)
    except OSError:  # another filesystem: fall back to a copy
        shutil.copy2(src, dst)


def snapshot(data_dir, export_dir):
    """Returns (items, blobs_added, blobs_removed). Raises on a corrupt database."""
    src_blobs = os.path.join(data_dir, "blobs")
    dst_blobs = os.path.join(export_dir, "blobs")
    os.makedirs(dst_blobs, exist_ok=True)

    live = dict(_blob_files(src_blobs))
    have = dict(_blob_files(dst_blobs))
    added = 0

    def link_missing(wanted):
        nonlocal added
        for sha in wanted:
            if sha not in have and sha in live:
                _link(live[sha], os.path.join(dst_blobs, sha[:2], sha))
                have[sha] = True
                added += 1

    # Blobs first: a client uploads the blob before it adds the item, so every item the snapshot
    # below contains already has its blob in this set.
    link_missing(live)

    tmp = os.path.join(export_dir, "items.db.tmp")
    if os.path.exists(tmp):
        os.remove(tmp)
    src = sqlite3.connect("file:%s?mode=ro" % os.path.join(data_dir, "items.db"), uri=True)
    dst = sqlite3.connect(tmp)
    try:
        src.backup(dst)
        check = dst.execute("PRAGMA integrity_check").fetchone()[0]
        if check != "ok":
            raise RuntimeError("snapshot failed integrity_check: " + check)
        items = dst.execute("SELECT COUNT(*) FROM items WHERE deleted=0").fetchone()[0]
        wanted = {r[0] for r in dst.execute(
            "SELECT sha256 FROM items WHERE deleted=0 AND sha256 IS NOT NULL")}
        dst.execute("PRAGMA journal_mode=DELETE")
    finally:
        src.close()
        dst.close()
    os.replace(tmp, os.path.join(export_dir, "items.db"))

    live = dict(_blob_files(src_blobs))  # an upload may have landed while we copied the database
    link_missing(wanted)

    # Mirror deletions, so a deleted photo does not live on in the export. Keep what the snapshot
    # still points at: that item may have been deleted a moment after the snapshot.
    removed = 0
    for sha, path in list(_blob_files(dst_blobs)):
        if sha not in live and sha not in wanted:
            os.remove(path)
            removed += 1

    token = os.path.join(data_dir, "token")
    if os.path.exists(token):
        shutil.copyfile(token, os.path.join(export_dir, "token"))
    return items, added, removed


def main():
    data_dir = os.path.abspath(os.environ.get("SP_DATA", "data"))
    export_dir = os.path.abspath(os.environ.get("SP_EXPORT", os.path.join(data_dir, "export")))
    if not os.path.exists(os.path.join(data_dir, "items.db")):
        sys.exit("no items.db in " + data_dir)
    os.makedirs(export_dir, exist_ok=True)
    items, added, removed = snapshot(data_dir, export_dir)
    print("snapshot: %d items, %d blobs added, %d removed -> %s" % (items, added, removed, export_dir))


if __name__ == "__main__":
    main()
