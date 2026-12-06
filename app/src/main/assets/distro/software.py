#!/usr/bin/python3
"""LinDeck software helper: package search and status, desktop entries, installs.

Output for queries is tab-separated, one item per line. Runs inside proot.
"""

import configparser
import glob
import os
import re
import shutil
import subprocess
import sys

APT_ENV = dict(os.environ, DEBIAN_FRONTEND="noninteractive")
APP_DIRS = ("/usr/share/applications", "/usr/local/share/applications", "/home/user/.local/share/applications")
COMPAT = "/run/lindeck/distro/app-compat.sh"


def installed(packages):
	if not packages:
		return set()
	r = subprocess.run(
		["dpkg-query", "-W", "-f=${Package}\t${db:Status-Abbrev}\n", *packages],
		capture_output=True, text=True,
	)
	out = set()
	for line in r.stdout.splitlines():
		name, _, status = line.partition("\t")
		if status.startswith("ii"):
			out.add(name)
	return out


def clean(text):
	return text.replace("\t", " ").replace("\n", " ").strip()


def search(query):
	r = subprocess.run(["apt-cache", "search", "--", query], capture_output=True, text=True)
	rows = []
	for line in r.stdout.splitlines():
		name, sep, desc = line.partition(" - ")
		if sep:
			rows.append((name.strip(), desc.strip()))
	q = query.lower()
	# Name matches first, then the rest, each alphabetical.
	rows.sort(key=lambda row: (0 if row[0] == q else 1 if q in row[0] else 2, row[0]))
	rows = rows[:300]
	have = installed([name for name, _ in rows])
	for name, desc in rows:
		print(f"{name}\t{1 if name in have else 0}\t{clean(desc)}")


def status(packages):
	r = subprocess.run(["apt-cache", "show", "--no-all-versions", *packages], capture_output=True, text=True)
	descriptions = {}
	name = None
	for line in r.stdout.splitlines():
		if line.startswith("Package: "):
			name = line[9:].strip()
		elif name and (line.startswith("Description: ") or line.startswith("Description-en: ")):
			descriptions.setdefault(name, line.split(": ", 1)[1])
	have = installed([p for p in packages if p in descriptions])
	for p in packages:
		if p in descriptions:
			print(f"{p}\t{1 if p in have else 0}\t{clean(descriptions[p])}")


def apps():
	seen = {}
	for d in APP_DIRS:
		for path in sorted(glob.glob(os.path.join(d, "*.desktop"))):
			entry = read_entry(path)
			if entry is None:
				continue
			if entry.get("Type", "Application") != "Application":
				continue
			if entry.get("NoDisplay", "").lower() == "true" or entry.get("Hidden", "").lower() == "true":
				continue
			only = [s for s in entry.get("OnlyShowIn", "").split(";") if s]
			never = [s for s in entry.get("NotShowIn", "").split(";") if s]
			if (only and "MATE" not in only) or "MATE" in never:
				continue
			if not entry.get("Exec"):
				continue
			# Later directories (the user's own) replace system entries with the same ID.
			seen[os.path.basename(path)] = (entry.get("Name", os.path.basename(path)), entry.get("Comment", ""), path)
	for name, comment, path in sorted(seen.values(), key=lambda v: v[0].lower()):
		print(f"{clean(name)}\t{clean(comment)}\t{path}")


def read_entry(path):
	parser = configparser.RawConfigParser(interpolation=None, strict=False)
	parser.optionxform = str
	try:
		parser.read(path, encoding="utf-8")
	except (configparser.Error, UnicodeDecodeError):
		return None
	if not parser.has_section("Desktop Entry"):
		return None
	return dict(parser.items("Desktop Entry"))


def apt(*args):
	r = subprocess.run(["apt-get", *args], env=APT_ENV)
	if os.path.exists(COMPAT):
		subprocess.run(["/bin/bash", COMPAT])
	return r.returncode


def appimage_install(path):
	"""Extracts an AppImage into ~/Applications/<name> and adds a desktop entry for it."""
	home = "/home/user"
	stem = re.sub(r"[^A-Za-z0-9._-]", "_", os.path.basename(path))
	stem = re.sub(r"\.AppImage$", "", stem, flags=re.IGNORECASE)
	apps_dir = os.path.join(home, "Applications")
	target = os.path.join(apps_dir, stem)
	work = os.path.join(apps_dir, ".extract-" + stem)
	shutil.rmtree(work, ignore_errors=True)
	os.makedirs(work)
	os.chmod(path, 0o755)
	print(f"Extracting {os.path.basename(path)}", flush=True)
	# FUSE is not available under proot; the AppImage runtime extracts instead of mounting.
	r = subprocess.run([path, "--appimage-extract"], cwd=work, stdout=subprocess.DEVNULL)
	root = os.path.join(work, "squashfs-root")
	if r.returncode != 0 or not os.path.isdir(root):
		print("Extraction failed", flush=True)
		shutil.rmtree(work, ignore_errors=True)
		return 1
	shutil.rmtree(target, ignore_errors=True)
	os.rename(root, target)
	shutil.rmtree(work, ignore_errors=True)
	os.remove(path)
	name, icon, categories = stem, "", "Utility;"
	inner = sorted(glob.glob(os.path.join(target, "*.desktop")))
	if inner:
		entry = read_entry(inner[0]) or {}
		name = entry.get("Name", stem)
		categories = entry.get("Categories", categories)
		icon_name = entry.get("Icon", "")
		for ext in (".png", ".svg", ".xpm"):
			candidate = os.path.join(target, icon_name + ext)
			if icon_name and os.path.exists(candidate):
				icon = candidate
				break
	exec_line = os.path.join(target, "AppRun")
	if os.path.exists(os.path.join(target, "chrome-sandbox")):
		# Chromium's sandbox needs namespaces or setuid, which proot does not provide.
		exec_line += " --no-sandbox"
	desktop_dir = os.path.join(home, ".local/share/applications")
	os.makedirs(desktop_dir, exist_ok=True)
	desktop = os.path.join(desktop_dir, f"lindeck-appimage-{stem}.desktop")
	with open(desktop, "w", encoding="utf-8") as f:
		f.write(
			"[Desktop Entry]\nType=Application\n"
			f"Name={name}\nExec={exec_line} %U\nIcon={icon}\nCategories={categories}\n"
			f"Comment=AppImage in {target}\n"
		)
	print(f"Installed {name} in {target}", flush=True)
	return 0


def main(argv):
	if not argv:
		return 2
	op, args = argv[0], argv[1:]
	if op == "search":
		search(" ".join(args))
	elif op == "status":
		status(args)
	elif op == "apps":
		apps()
	elif op == "install":
		return apt("install", "-y", *args)
	elif op == "remove":
		return apt("remove", "-y", *args)
	elif op == "upgrade":
		r = subprocess.run(["apt-get", "update"], env=APT_ENV).returncode
		return r or apt("full-upgrade", "-y")
	elif op == "install-deb":
		return apt("install", "-y", *args)
	elif op == "appimage-install":
		return appimage_install(args[0])
	else:
		print(f"Unknown operation {op}", file=sys.stderr)
		return 2
	return 0


if __name__ == "__main__":
	sys.exit(main(sys.argv[1:]) or 0)
