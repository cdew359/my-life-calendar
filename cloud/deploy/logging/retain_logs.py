#!/usr/bin/env python3
"""Retain today and six previous Shanghai calendar dates; preserve active logs."""

import argparse
from datetime import datetime, timedelta
import gzip
import os
from pathlib import Path
import re
import shutil
from zoneinfo import ZoneInfo

DATED_LOG = re.compile(r"^.+[.-](\d{4}-\d{2}-\d{2})(?:\.\d+)?(?:\.log)?(?:\.gz)?$")
SERVICES = {"nacos", "user-service", "calendar-service", "diary-service", "bookkeeping-service"}


def open_files():
    """Identify open files by inode, including descriptors in container mounts."""
    result = set()
    for process in Path("/proc").iterdir():
        if not process.name.isdigit():
            continue
        try:
            for descriptor in (process / "fd").iterdir():
                try:
                    status = descriptor.stat()
                    result.add((status.st_dev, status.st_ino))
                except OSError:
                    pass
        except OSError:
            pass
    return result


def maintain(root, today, dry_run=False):
    """Apply retention only to dated files below explicitly allowed service folders."""
    if root.is_symlink():
        raise ValueError("Log root must not be a symlink")
    root = root.resolve(strict=True)
    cutoff = today - timedelta(days=6)
    opened = open_files()
    removed = compressed = saved = 0
    for service in sorted(SERVICES):
        directory = root / service
        if not directory.exists() or directory.is_symlink():
            continue
        for path in sorted(directory.rglob("*")):
            if path.is_symlink() or not path.is_file() or not path.resolve().is_relative_to(root):
                continue
            match = DATED_LOG.fullmatch(path.name)
            status = path.stat()
            if not match or (status.st_dev, status.st_ino) in opened:
                continue
            try:
                day = datetime.strptime(match[1], "%Y-%m-%d").date()
            except ValueError:
                continue
            if day > today:
                continue
            if day < cutoff:
                size = path.stat().st_size
                if not dry_run:
                    path.unlink()
                removed += 1
                saved += size
            elif day < today and path.suffix != ".gz":
                destination = path.with_name(path.name + ".gz")
                temporary = path.with_name(path.name + ".gz.tmp")
                if destination.exists() or temporary.exists():
                    continue
                if not dry_run:
                    original = path.stat()
                    with path.open("rb") as source, temporary.open("xb") as target:
                        with gzip.GzipFile(
                            filename=path.name,
                            mode="wb",
                            fileobj=target,
                            compresslevel=3,
                            mtime=int(original.st_mtime),
                        ) as archive:
                            shutil.copyfileobj(source, archive, length=1024 * 1024)
                        target.flush()
                        os.fsync(target.fileno())
                    current = path.stat()
                    if (
                        current.st_size != original.st_size
                        or current.st_mtime_ns != original.st_mtime_ns
                    ):
                        temporary.unlink()
                        continue
                    os.chmod(temporary, original.st_mode & 0o777)
                    os.chown(temporary, original.st_uid, original.st_gid)
                    temporary.replace(destination)
                    os.utime(destination, ns=(original.st_atime_ns, original.st_mtime_ns))
                    saved += original.st_size - destination.stat().st_size
                    path.unlink()
                compressed += 1
    return {
        "cutoff": cutoff.isoformat(),
        "removed": removed,
        "compressed": compressed,
        "saved_bytes": saved,
        "dry_run": dry_run,
    }


def main():
    """Run a low-overhead cleanup, with dry-run available before deployment."""
    import fcntl
    import json

    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path("/opt/my-life/calendar-logs"))
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    with Path("/run/lock/miji-log-retention.lock").open("w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        today = datetime.now(ZoneInfo("Asia/Shanghai")).date()
        print(json.dumps(maintain(args.root, today, args.dry_run)))


if __name__ == "__main__":
    main()
