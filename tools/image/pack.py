#!/usr/bin/python3
"""Writes a folder as a LinDeck installation export (InstallationArchive) to standard output, as an
uncompressed tar: the manifest, the files under rootfs/, and the trailer with the number of entries.

The manifest is that of a proot installation of Arch Linux ARM ("arch"), with LinDeck's desktop and
LINDA as its settings. Files are written as a proot installation has them: hard links as copies, the
owner's read and write permission on every file and folder, no devices, FIFOs or sockets, and empty
/dev, /proc, /sys, /run and /tmp.

Usage: pack.py ROOT | zstd > archive.tar.zst
"""
import io
import json
import os
import stat
import sys
import tarfile
import time

INSTALLATION = "arch"
LABEL = "Arch Linux ARM"
SETTINGS = {"session_type": "desktop", "desktop": "mate", "screen_reader": "linda"}
#: Folders whose contents the phone provides or that hold only files of programs that ran.
EMPTY = {"dev", "proc", "sys", "run", "tmp", "var/tmp"}


def walk(root):
	"""(relative path, lstat) of each entry, folders before their contents."""
	def visit(rel):
		path = os.path.join(root, rel) if rel else root
		st = os.lstat(path)
		yield rel, st
		if not stat.S_ISDIR(st.st_mode) or rel in EMPTY:
			return
		for name in sorted(os.listdir(path)):
			yield from visit(f"{rel}/{name}" if rel else name)
	yield from visit("")


def kept(st):
	return stat.S_ISDIR(st.st_mode) or stat.S_ISLNK(st.st_mode) or stat.S_ISREG(st.st_mode)


def entry(name, st):
	info = tarfile.TarInfo(name)
	info.mtime = int(st.st_mtime)
	info.uid = info.gid = 0
	info.uname = info.gname = "root"
	mode = stat.S_IMODE(st.st_mode)
	if stat.S_ISDIR(st.st_mode):
		info.type = tarfile.DIRTYPE
		info.mode = mode | 0o700
	elif stat.S_ISLNK(st.st_mode):
		info.type = tarfile.SYMTYPE
		info.mode = 0o777
	else:
		info.type = tarfile.REGTYPE
		info.mode = mode | 0o600
		info.size = st.st_size
	return info


def put_json(tar, name, value):
	data = json.dumps(value).encode()
	info = tarfile.TarInfo(name)
	info.size = len(data)
	info.mode = 0o644
	info.mtime = int(time.time())
	tar.addfile(info, io.BytesIO(data))


def main():
	root = os.path.realpath(sys.argv[1])
	total_bytes = entries = 0
	for _, st in walk(root):
		if kept(st):
			entries += 1
			if stat.S_ISREG(st.st_mode):
				total_bytes += st.st_size
	manifest = {
		"format": 1,
		"app": "image",
		"installation": INSTALLATION,
		"label": LABEL,
		"created": int(time.time() * 1000),
		# No exporting app: no owners or symlinks to change on import.
		"rootfs": "",
		"rootfsCanonical": "",
		"uid": -1,
		"gid": -1,
		"bytes": total_bytes,
		"entries": entries,
		"settings": SETTINGS,
	}
	written = skipped = 0
	with tarfile.open(fileobj=sys.stdout.buffer, mode="w|", format=tarfile.PAX_FORMAT) as tar:
		put_json(tar, "lindeck-export.json", manifest)
		for rel, st in walk(root):
			if not kept(st):
				skipped += 1
				continue
			info = entry("rootfs/" + rel if rel else "rootfs/", st)
			path = os.path.join(root, rel) if rel else root
			if info.type == tarfile.SYMTYPE:
				info.linkname = os.readlink(path)
				tar.addfile(info)
			elif info.type == tarfile.REGTYPE:
				with open(path, "rb") as f:
					tar.addfile(info, f)
			else:
				tar.addfile(info)
			written += 1
		if written != entries:
			sys.exit(f"{written} entries written, {entries} counted: the folder changed while it was packed")
		put_json(tar, "lindeck-export-end.json", {"entries": written, "skipped": skipped})
	print(f"{written} entries, {total_bytes} bytes, {skipped} left out", file=sys.stderr)


if __name__ == "__main__":
	main()
