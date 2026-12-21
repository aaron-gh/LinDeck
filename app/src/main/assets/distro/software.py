#!/usr/bin/python3
"""LinDeck software helper: package search and status, desktop entries, installs.

Output for queries is tab-separated, one item per line. Runs inside proot.
"""

import configparser
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request

APT_ENV = dict(os.environ, DEBIAN_FRONTEND="noninteractive")
# apt's progress lines (dlstatus, pmstatus) on standard output, for the app's progress bar. Fd 3, a
# copy of standard output: apt makes the status fd close-on-exec, so fd 1 would be closed for dpkg.
APT_GET = ["/bin/sh", "-c", 'exec apt-get -o APT::Status-Fd=3 "$@" 3>&1', "apt-get"]
APP_DIRS = ("/usr/share/applications", "/usr/local/share/applications", "/home/user/.local/share/applications")
COMPAT = "/run/lindeck/distro/app-compat.sh"
BOX64 = "/usr/bin/box64"
#: The Arch User Repository's search interface (RPC v5).
AUR_SEARCH = "https://aur.archlinux.org/rpc/v5/search/"
#: yay, the AUR helper: its prebuilt package's build files.
YAY_GIT = "https://aur.archlinux.org/yay-bin.git"


def distro():
	"""debian, ubuntu, fedora or arch, as in distro.sh."""
	ids = {}
	with open("/etc/os-release", encoding="utf-8") as f:
		for line in f:
			key, _, value = line.strip().partition("=")
			ids[key] = value.strip('"')
	d = ids.get("ID", "")
	return "arch" if d == "archarm" else d


DISTRO = distro()
APT = DISTRO in ("debian", "ubuntu")


def run(*argv, **kw):
	return subprocess.run(argv, capture_output=True, text=True, **kw)


def installed(packages):
	if not packages:
		return set()
	out = set()
	if APT:
		r = run("dpkg-query", "-W", "-f=${Package}\t${db:Status-Abbrev}\n", *packages)
		for line in r.stdout.splitlines():
			name, _, status = line.partition("\t")
			if status.startswith("ii"):
				out.add(name)
	elif DISTRO == "fedora":
		r = run("rpm", "-q", "--qf", "%{NAME}\n", *packages)
		out = {line.strip() for line in r.stdout.splitlines() if line.strip() in packages}
	elif DISTRO == "arch":
		out = set(run("pacman", "-Qq", *packages).stdout.split())
	return out


def clean(text):
	return text.replace("\t", " ").replace("\n", " ").strip()


def search_rows(query):
	"""(name, description) of the packages whose name or description has query."""
	rows = []
	if APT:
		for line in run("apt-cache", "search", "--", query).stdout.splitlines():
			name, sep, desc = line.partition(" - ")
			if sep:
				rows.append((name.strip(), desc.strip()))
	elif DISTRO == "fedora":
		seen = set()
		for line in run("dnf", "-q", "search", "--", query).stdout.splitlines():
			# " name.arch<TAB>summary"; headings ("Matched fields: ...") have no leading space.
			if not line.startswith(" ") or "\t" not in line:
				continue
			name, _, desc = line.strip().partition("\t")
			name = name.rsplit(".", 1)[0]
			if name not in seen:
				seen.add(name)
				rows.append((name, desc.strip()))
	elif DISTRO == "arch":
		name = None
		for line in run("pacman", "-Ss", "--", query).stdout.splitlines():
			if not line.startswith(" "):
				# "repo/name version [installed]"
				name = line.split(" ", 1)[0].split("/", 1)[-1]
			elif name:
				rows.append((name, line.strip()))
				name = None
	return rows


def search(query):
	rows = search_rows(query)
	q = query.lower()
	# Name matches first, then the rest, each alphabetical.
	rows.sort(key=lambda row: (0 if row[0] == q else 1 if q in row[0] else 2, row[0]))
	rows = rows[:300]
	have = installed([name for name, _ in rows])
	for name, desc in rows:
		print(f"{name}\t{1 if name in have else 0}\t{clean(desc)}")


def aur_search(query):
	"""Like search, for the AUR's packages whose name or description has query (at least 2 characters)."""
	url = AUR_SEARCH + urllib.parse.quote(query, safe="") + "?by=name-desc"
	req = urllib.request.Request(url, headers={"User-Agent": "LinDeck"})
	# Failures as an "!error" line: the app reads only standard output.
	try:
		with urllib.request.urlopen(req, timeout=30) as r:
			data = json.load(r)
	except (OSError, ValueError) as e:
		print(f"!error\t{clean(str(e))}")
		return 1
	if data.get("type") == "error":
		print(f"!error\t{clean(data.get('error', 'unknown error'))}")
		return 1
	rows = [(p["Name"], p.get("Description") or "") for p in data.get("results", [])]
	q = query.lower()
	# Name matches first, then by popularity (votes), as the AUR's own search does.
	votes = {p["Name"]: p.get("NumVotes", 0) for p in data.get("results", [])}
	rows.sort(key=lambda row: (0 if row[0] == q else 1 if q in row[0] else 2, -votes[row[0]], row[0]))
	rows = rows[:300]
	have = installed([name for name, _ in rows])
	for name, desc in rows:
		print(f"{name}\t{1 if name in have else 0}\t{clean(desc)}")
	return 0


def aur_setup():
	"""Installs yay with base-devel and git, unless yay is installed. As the user (makepkg refuses root)."""
	if shutil.which("yay"):
		return 0
	print("Installing yay, the AUR helper", flush=True)
	r = subprocess.run(["sudo", "pacman", "-S", "--needed", "--noconfirm", "base-devel", "git"]).returncode
	if r:
		return r
	work = tempfile.mkdtemp(prefix="lindeck-yay-")
	try:
		r = subprocess.run(["git", "clone", "--depth", "1", YAY_GIT, work]).returncode
		return r or subprocess.run(["makepkg", "-si", "--noconfirm"], cwd=work).returncode
	finally:
		shutil.rmtree(work, ignore_errors=True)


def aur_install(*packages):
	"""Builds and installs AUR packages with yay, as the user; yay installs them with sudo."""
	if os.geteuid() == 0:
		print("AUR packages are built as the user, not as root", flush=True)
		return 1
	r = aur_setup()
	if r:
		return r
	r = subprocess.run(["yay", "-S", "--needed", "--noconfirm", "--answerdiff", "None", "--answerclean", "None",
		"--answeredit", "None", "--removemake", "--cleanafter", "--", *packages]).returncode
	if os.path.exists(COMPAT):
		subprocess.run(["sudo", "/bin/bash", COMPAT])
	return r


def descriptions(packages):
	"""Package name to description, for the packages the repositories have."""
	out = {}
	if APT:
		r = run("apt-cache", "show", "--no-all-versions", *packages)
		name = None
		for line in r.stdout.splitlines():
			if line.startswith("Package: "):
				name = line[9:].strip()
			elif name and (line.startswith("Description: ") or line.startswith("Description-en: ")):
				out.setdefault(name, line.split(": ", 1)[1])
	elif DISTRO == "fedora":
		r = run("dnf", "-q", "repoquery", "--latest-limit", "1", "--qf", "%{name}\t%{summary}\n", *packages)
		for line in r.stdout.splitlines():
			name, _, desc = line.partition("\t")
			if name in packages:
				out.setdefault(name, desc)
	elif DISTRO == "arch":
		r = run("pacman", "-Si", *packages)
		name = None
		for line in r.stdout.splitlines():
			key, _, value = line.partition(":")
			key, value = key.strip(), value.strip()
			if key == "Name":
				name = value
			elif key == "Description" and name:
				out.setdefault(name, value)
	return out


def owner(path):
	"""The package a file belongs to, such as an application's .desktop file; nothing for other files."""
	if APT:
		r = run("dpkg-query", "-S", path)
		name = r.stdout.split(":", 1)[0].strip() if r.returncode == 0 else ""
	elif DISTRO == "fedora":
		r = run("rpm", "-qf", "--qf", "%{NAME}\n", path)
		name = r.stdout.strip() if r.returncode == 0 else ""
	elif DISTRO == "arch":
		r = run("pacman", "-Qoq", path)
		name = r.stdout.strip() if r.returncode == 0 else ""
	else:
		name = ""
	if name and "\n" not in name and " " not in name:
		print(name)


def status(packages):
	descs = descriptions(packages)
	have = installed([p for p in packages if p in descs])
	for p in packages:
		if p in descs:
			print(f"{p}\t{1 if p in have else 0}\t{clean(descs[p])}")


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


def after_change(status):
	if os.path.exists(COMPAT):
		subprocess.run(["/bin/bash", COMPAT])
	return status


def apt(*args):
	return after_change(subprocess.run([*APT_GET, *args], env=APT_ENV).returncode)


def pkg(op, *args):
	"""install, remove, upgrade or install-file, with the distribution's package manager."""
	if APT:
		argv = {
			"install": [*APT_GET, "install", "-y"],
			"remove": [*APT_GET, "remove", "-y"],
			"install-file": [*APT_GET, "install", "-y"],
		}.get(op)
		if op == "upgrade":
			r = subprocess.run([*APT_GET, "update"], env=APT_ENV).returncode
			r = r or subprocess.run([*APT_GET, "full-upgrade", "-y"], env=APT_ENV).returncode
			return after_change(r or libreoffice_gtk3())
	elif DISTRO == "fedora":
		argv = {
			"install": ["dnf", "-y", "install"],
			"remove": ["dnf", "-y", "remove"],
			"upgrade": ["dnf", "-y", "upgrade", "--refresh"],
			"install-file": ["dnf", "-y", "install"],
		}.get(op)
	elif DISTRO == "arch":
		argv = {
			"install": ["pacman", "-S", "--needed", "--noconfirm"],
			"remove": ["pacman", "-Rs", "--noconfirm"],
			"upgrade": ["pacman", "-Syu", "--noconfirm"],
			"install-file": ["pacman", "-U", "--noconfirm"],
		}.get(op)
	else:
		print(f"Unsupported distribution {DISTRO}", flush=True)
		return 1
	r = subprocess.run([*argv, *args], env=APT_ENV).returncode
	if r == 0 and op != "remove":
		r = libreoffice_gtk3()
	return after_change(r)


def libreoffice_gtk3():
	"""Installs LibreOffice's GTK 3 toolkit plugin where LibreOffice is installed without it. Without a
	toolkit plugin LibreOffice draws with plain X11 (libvclplug_gen), which has no AT-SPI tree. Debian,
	Ubuntu and Fedora package it apart, and installing LibreOffice doesn't add it (no recommends or weak
	dependencies here); Arch Linux's libreoffice-fresh includes it."""
	if DISTRO not in ("debian", "ubuntu", "fedora"):
		return 0
	if installed(["libreoffice-gtk3"]) or not installed(["libreoffice-core"]):
		return 0
	print("Installing libreoffice-gtk3 for screen readers", flush=True)
	if APT:
		return subprocess.run([*APT_GET, "install", "-y", "libreoffice-gtk3"], env=APT_ENV).returncode
	return subprocess.run(["dnf", "-y", "install", "libreoffice-gtk3"]).returncode


def braille_support():
	"""Builds BRLTTY with HID support and liblindeck-brl.so (braille-setup.sh)."""
	return subprocess.run(["/bin/bash", "/run/lindeck/distro/braille-setup.sh"], env=APT_ENV).returncode


def windows_support():
	"""Installs Hangover's Wine and speech for Windows programs (windows-setup.sh)."""
	return subprocess.run(["/bin/bash", "/run/lindeck/distro/windows-setup.sh"], env=APT_ENV).returncode


def gpu_support():
	"""Installs Turnip, the Vulkan driver for Adreno GPUs (gpu-setup.sh)."""
	return subprocess.run(["/bin/bash", "/run/lindeck/distro/gpu-setup.sh"], env=APT_ENV).returncode


def steam_support():
	"""Installs Valve's Steam client and LinDeck's launcher for it (steam-setup.sh)."""
	return subprocess.run(["/bin/bash", "/run/lindeck/distro/steam-setup.sh"], env=APT_ENV).returncode


def audiogame_manager():
	"""Installs Audiogame Manager (agm-setup.sh), after Windows support."""
	if not os.path.exists("/usr/bin/wine") or not os.path.exists("/usr/local/bin/lindeck-nvda-speech"):
		r = windows_support()
		if r:
			return r
	return subprocess.run(["/bin/bash", "/run/lindeck/distro/agm-setup.sh"], env=APT_ENV).returncode


def x86_support():
	"""Installs box64; on Debian and Ubuntu also adds amd64 as a dpkg architecture, for x86_64 libraries."""
	if DISTRO == "fedora":
		return pkg("install", "box64", "squashfs-tools")
	if not APT:
		print(f"box64 is not available for {DISTRO}", flush=True)
		return 1
	archs = subprocess.run(["dpkg", "--print-foreign-architectures"], capture_output=True, text=True).stdout.split()
	if "amd64" not in archs:
		# Debian, and Ubuntu from 26.04, have arm64 and amd64 packages in the same archive.
		subprocess.run(["dpkg", "--add-architecture", "amd64"], check=True)
	r = subprocess.run([*APT_GET, "update"], env=APT_ENV).returncode
	# squashfs-tools extracts x86_64 AppImages without running their runtime.
	return r or apt("install", "-y", "box64", "squashfs-tools")


def elf_machine(path):
	"""ELF machine of a file: 183 aarch64, 62 x86_64; -1 when not ELF."""
	with open(path, "rb") as f:
		h = f.read(20)
	if len(h) < 20 or h[:4] != b"\x7fELF":
		return -1
	return int.from_bytes(h[18:20], "little")


def squashfs_offset(path):
	"""Offset of an AppImage's squashfs image: the end of the runtime's ELF section header table."""
	with open(path, "rb") as f:
		h = f.read(64)
	if len(h) < 64 or h[4] != 2:  # ELFCLASS64
		return None
	shoff = int.from_bytes(h[0x28:0x30], "little")
	shentsize = int.from_bytes(h[0x3A:0x3C], "little")
	shnum = int.from_bytes(h[0x3C:0x3E], "little")
	return shoff + shentsize * shnum


def appimage_extract(path, work):
	"""Extracts an AppImage into work/squashfs-root. Returns True on success."""
	unsquashfs = shutil.which("unsquashfs")
	offset = squashfs_offset(path)
	if elf_machine(path) == 62 and unsquashfs and offset:
		# The runtime is usually static, which box64 runs poorly; unsquashfs reads the image directly.
		r = subprocess.run([unsquashfs, "-q", "-n", "-o", str(offset), "-d", os.path.join(work, "squashfs-root"), path],
			stdout=subprocess.DEVNULL)
		if r.returncode == 0:
			return True
		shutil.rmtree(os.path.join(work, "squashfs-root"), ignore_errors=True)
	# FUSE is not available under proot; the AppImage runtime extracts instead of mounting.
	r = subprocess.run([path, "--appimage-extract"], cwd=work, stdout=subprocess.DEVNULL)
	return r.returncode == 0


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
	# proot starts x86_64 programs (AppRun and what it runs) through box64.
	if elf_machine(path) == 62 and not os.path.exists(BOX64):
		print("x86_64 AppImage: box64 isn't installed", flush=True)
		shutil.rmtree(work, ignore_errors=True)
		return 1
	print(f"Extracting {os.path.basename(path)}", flush=True)
	ok = appimage_extract(path, work)
	root = os.path.join(work, "squashfs-root")
	if not ok or not os.path.isdir(root):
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
	elif op == "aur-search":
		return aur_search(" ".join(args))
	elif op == "aur-install":
		return aur_install(*args)
	elif op == "aur-setup":
		return aur_setup()
	elif op == "status":
		status(args)
	elif op == "apps":
		apps()
	elif op == "owner":
		owner(args[0])
	elif op in ("install", "remove", "upgrade"):
		return pkg(op, *args)
	elif op in ("install-file", "install-deb"):
		return pkg("install-file", *args)
	elif op == "x86-support":
		return x86_support()
	elif op == "braille-support":
		return braille_support()
	elif op == "windows-support":
		return windows_support()
	elif op == "audiogame-manager":
		return audiogame_manager()
	elif op == "gpu-support":
		return gpu_support()
	elif op == "steam-support":
		return steam_support()
	elif op == "appimage-install":
		return appimage_install(args[0])
	else:
		print(f"Unknown operation {op}", file=sys.stderr)
		return 2
	return 0


if __name__ == "__main__":
	sys.exit(main(sys.argv[1:]) or 0)
