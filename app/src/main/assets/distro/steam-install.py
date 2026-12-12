#!/usr/bin/python3
"""Installs Valve's arm64 Steam client: steam-install.py STEAM_FOLDER [CHANNEL].

The client's packages for arm64 Linux (the manifest's "_all" and "_linuxarm64_linuxarm64" blocks;
the other arm64 blocks hold an x86 client) from Valve's update servers, as the client's own
bootstrapper installs them. The client updates itself afterwards. Ported in part from DroidDeck's
droiddeck-steam-install (GPL-3.0).
"""
import concurrent.futures
import hashlib
import os
import re
import shutil
import stat
import sys
import tempfile
import urllib.request
import zipfile

HOSTS = ["https://client-update.steamstatic.com", "https://client-update.akamai.steamstatic.com",
	"https://client-update.fastly.steamstatic.com"]


def fetch(name, dest=None, sha256=None):
	"""Downloads NAME from the first update server that has it; checks SHA256 when given."""
	last = None
	for host in HOSTS:
		try:
			with urllib.request.urlopen(f"{host}/{name}", timeout=60) as r:
				if not dest:
					return r.read()
				digest = hashlib.sha256()
				with open(dest, "wb") as f:
					while chunk := r.read(1 << 20):
						digest.update(chunk)
						f.write(chunk)
			if sha256 and digest.hexdigest() != sha256:
				last = f"{name}: checksum mismatch from {host}"
				continue
			return None
		except OSError as e:
			last = f"{name}: {e}"
	raise OSError(last)


def blocks(manifest):
	"""The manifest's blocks: name -> {key: value}."""
	out, current = {}, None
	for line in manifest.splitlines():
		m = re.match(r'^\t"([^"]+)"$', line)
		if m:
			current = out.setdefault(m.group(1), {})
			continue
		m = re.match(r'^\t\t"([^"]+)"\t\t"([^"]*)"$', line)
		if m and current is not None:
			current[m.group(1)] = m.group(2)
	return out


def unpack(path, root):
	"""Unzips into ROOT; some entries use backslashes as separators."""
	with zipfile.ZipFile(path) as z:
		for info in z.infolist():
			name = info.filename.replace("\\", "/")
			if name.startswith("/") or ".." in name.split("/"):
				continue
			target = os.path.join(root, name)
			if name.endswith("/"):
				os.makedirs(target, exist_ok=True)
				continue
			os.makedirs(os.path.dirname(target), exist_ok=True)
			mode = info.external_attr >> 16
			if stat.S_ISLNK(mode):
				if os.path.lexists(target):
					os.unlink(target)
				os.symlink(z.read(info).decode(), target)
				continue
			with z.open(info) as src, open(target + ".lindeck-tmp", "wb") as dst:
				shutil.copyfileobj(src, dst)
			os.replace(target + ".lindeck-tmp", target)
			os.chmod(target, (mode & 0o755) or 0o644)


def main():
	root = sys.argv[1]
	channel = sys.argv[2] if len(sys.argv) > 2 else "steamdeck_stable"
	manifest_name = f"steam_client_{channel}_linuxarm64"
	manifest = fetch(manifest_name).decode()
	version = re.search(r'"version"\t\t"(\d+)"', manifest).group(1)
	parts = [(n, b) for n, b in blocks(manifest).items()
		if "file" in b and (n.endswith("_all") or n.endswith("_linuxarm64_linuxarm64"))]
	total = sum(int(b.get("size", 0)) for _, b in parts)
	print(f"Steam client {version} ({channel}): {len(parts)} packages, {total // 1000000} MB", flush=True)
	os.makedirs(os.path.join(root, "package"), exist_ok=True)
	with tempfile.TemporaryDirectory(dir=os.path.join(root, "package")) as tmp:
		def one(part):
			name, b = part
			dest = os.path.join(tmp, b["file"])
			fetch(b["file"], dest, b.get("sha2"))
			return name, dest
		done = 0
		with concurrent.futures.ThreadPoolExecutor(4) as pool:
			for name, dest in pool.map(one, parts):
				unpack(dest, root)
				os.unlink(dest)
				done += 1
				print(f"Installed {name} ({done}/{len(parts)})", flush=True)
	for d in ("steamrtarm64", "linuxarm64"):
		for dirpath, _, files in os.walk(os.path.join(root, d)):
			for f in files:
				p = os.path.join(dirpath, f)
				if not os.path.islink(p) and os.path.isfile(p):
					os.chmod(p, os.stat(p).st_mode | 0o111)
	# The client takes this manifest as installed, and this channel as its own (-clientbeta must match).
	with open(os.path.join(root, "package", manifest_name + ".installed"), "w") as f:
		f.write(manifest)
	with open(os.path.join(root, "package", "beta"), "w") as f:
		f.write(channel + "\n")
	print(f"Installed the Steam client in {root}", flush=True)


if __name__ == "__main__":
	main()
