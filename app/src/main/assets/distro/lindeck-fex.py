#!/usr/bin/python3
"""lindeck-fex VERB ARGS: Steam's compatibility tool for x86 Linux games (steam-compat.py): FEX, from
Valve's FEX-Emu (app 3127680), on the files of the Steam Linux Runtime (sniper, app 1628350). Steam
downloads both. Ported in part from DroidDeck's droiddeck-fex (GPL-3.0).

The runtime's depot holds file contents as blobs named by hash; usr-mtree.txt.gz describes the
tree. It's built once as symbolic links to the blobs (materialize), then used as FEX's root.
"""
import glob
import gzip
import json
import os
import re
import subprocess
import sys

STEAM = os.environ.get("STEAM_COMPAT_CLIENT_INSTALL_PATH") or os.path.expanduser("~/.local/share/Steam")
STATE = os.path.expanduser("~/.local/share/lindeck-fex")
MARKER = ".lindeck-fex"


def libraries():
	out = [STEAM]
	try:
		with open(os.path.join(STEAM, "steamapps", "libraryfolders.vdf")) as f:
			out += re.findall(r'^\s*"path"\s*"(.*)"\s*$', f.read(), re.M)
	except OSError:
		pass
	return list(dict.fromkeys(out))


def install(appid, name):
	print(f"lindeck-fex: {name} isn't installed yet; Steam is downloading it.", file=sys.stderr)
	subprocess.Popen([os.path.join(STEAM, "steamrtarm64", "steam"), f"steam://install/{appid}"],
		stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
	sys.exit(1)


def find_fex():
	for library in libraries():
		for sub in ("usr", "", "files/usr", "files"):
			prefix = os.path.join(library, "steamapps", "common", "FEX-Emu", sub)
			for exe in ("FEX", "FEXInterpreter"):
				if os.access(os.path.join(prefix, "bin", exe), os.X_OK):
					return prefix.rstrip("/"), exe
	for prefix in ("/usr/local", "/usr"):
		for exe in ("FEX", "FEXInterpreter"):
			if os.access(os.path.join(prefix, "bin", exe), os.X_OK):
				return prefix, exe
	install(3127680, "FEX-Emu")


def find_runtime():
	found = []
	for library in libraries():
		for platform in glob.glob(os.path.join(library, "steamapps", "common", "SteamLinuxRuntime_sniper", "sniper_platform_*")):
			if os.path.isdir(os.path.join(platform, "files")) and os.path.isfile(os.path.join(platform, "usr-mtree.txt.gz")):
				found.append(platform)
	if not found:
		install(1628350, "Steam Linux Runtime 3.0 (sniper)")
	return sorted(found)[-1]


def unescape(raw):
	return re.sub(rb"\\([0-7]{3})", lambda m: bytes([int(m.group(1), 8)]), raw)


def materialize(platform):
	mtree = os.path.join(platform, "usr-mtree.txt.gz")
	info = os.stat(mtree)
	stamp = f"1 {info.st_size} {info.st_mtime_ns}\n"
	root = os.fsencode(os.path.join(platform, "files"))
	marker = os.path.join(os.fsdecode(root), MARKER)
	try:
		with open(marker) as f:
			if f.read() == stamp:
				return os.fsdecode(root)
	except OSError:
		pass
	links = []
	with gzip.open(mtree, "rb") as source:
		for line in source:
			parts = line.split()
			if not parts or parts[0].startswith(b"#"):
				continue
			fields = dict(p.split(b"=", 1) for p in parts[1:] if b"=" in p)
			relative = os.path.normpath(unescape(parts[0]))
			if os.path.isabs(relative) or relative == b".." or relative.startswith(b"../"):
				continue
			dest = os.path.join(root, relative)
			kind = fields.get(b"type")
			if kind == b"dir":
				os.makedirs(dest, exist_ok=True)
			elif kind == b"file" and b"contents" in fields:
				blob = os.path.join(root, os.path.normpath(unescape(fields[b"contents"])))
				links.append((dest, os.path.relpath(blob, os.path.dirname(dest))))
			elif kind == b"link" and b"link" in fields:
				target = unescape(fields[b"link"])
				if target.startswith(b"/"):
					# Absolute targets point into the runtime's own /usr (which is files/ here).
					inside = target[5:] if target.startswith(b"/usr/") else target[1:]
					target = os.path.relpath(os.path.join(root, inside), os.path.dirname(dest))
				links.append((dest, target))
	for dest, target in links:
		if os.path.islink(dest):
			if os.readlink(dest) == target:
				continue
			os.unlink(dest)
		elif os.path.lexists(dest):
			continue
		os.makedirs(os.path.dirname(dest), exist_ok=True)
		os.symlink(target, dest)
	usr = os.path.join(root, b"usr")
	if not os.path.lexists(usr):
		os.symlink(b".", usr)
	with open(marker, "w") as f:
		f.write(stamp)
	return os.fsdecode(root)


def elf_machine(path):
	try:
		with open(path, "rb") as f:
			head = f.read(20)
	except OSError:
		return None
	if head[:4] != b"\x7fELF":
		return None
	return int.from_bytes(head[18:20], "little")


def main():
	verb, args = sys.argv[1], sys.argv[2:]
	if verb in ("getcompatpath", "getnativepath"):
		print(args[0] if args else "")
		return 0
	if verb not in ("run", "waitforexitandrun") or not args:
		return 0
	program = args[0]
	machine = elf_machine(program)
	if machine == 183:  # aarch64: runs as it is
		os.execv(program, args)
	prefix, exe = find_fex()
	rootfs = materialize(find_runtime())
	config = os.path.join(STATE, "config")
	os.makedirs(config, exist_ok=True)
	fex_config = {"Config": {"RootFS": rootfs}}
	host_thunks = os.path.join(prefix, "lib", "aarch64-linux-gnu", "fex-emu", "HostThunks")
	guest_thunks = os.path.join(prefix, "share", "fex-emu", "GuestThunks")
	env = dict(os.environ)
	if os.path.isdir(host_thunks) and os.path.isdir(guest_thunks):
		fex_config["Config"].update({"ThunkHostLibs": host_thunks, "ThunkGuestLibs": guest_thunks})
		fex_config["ThunksDB"] = {"GL": 1, "Vulkan": 1}
		env.update(FEX_THUNKHOSTLIBS=host_thunks, FEX_THUNKGUESTLIBS=guest_thunks)
	with open(os.path.join(config, "Config.json"), "w") as f:
		json.dump(fex_config, f)
	env.update(FEX_APP_CONFIG_LOCATION=config + "/", FEX_ROOTFS=rootfs,
		FEX_APP_DATA_LOCATION=os.path.join(env.get("XDG_RUNTIME_DIR", "/tmp"), "fex") + "/",
		FEX_APP_CACHE_LOCATION=os.path.expanduser("~/.cache/lindeck-fex") + "/",
		DOTNET_INTERNAL_ThreadSuspendInjection="0", COMPlus_INTERNAL_ThreadSuspendInjection="0")
	if "/steamapps/common/" in prefix:
		env["FEX_PORTABLE"] = "1"
	env.pop("GLIBC_TUNABLES", None)
	if "aarch64" in env.get("GCONV_PATH", ""):
		env.pop("GCONV_PATH")
	kept = [d for d in env.get("LD_LIBRARY_PATH", "").split(":")
		if d and "arm64" not in d and "aarch64" not in d]
	if kept:
		env["LD_LIBRARY_PATH"] = ":".join(kept)
	else:
		env.pop("LD_LIBRARY_PATH", None)
	env.pop("LD_PRELOAD", None)
	for name in ("SDL_VIDEO_FORCE_EGL", "SDL_VIDEO_X11_FORCE_EGL", "LINDECK_STEAM"):
		env.pop(name, None)
	fex = os.path.join(prefix, "bin", exe)
	if machine is None:
		# A script: its interpreter from the runtime, under FEX.
		with open(program, "rb") as f:
			first = f.readline()
		interpreter = first[2:].decode(errors="replace").split() if first.startswith(b"#!") else ["/bin/sh"]
		os.execve(fex, [fex, *interpreter, *args], env)
	os.execve(fex, [fex, *args], env)


if __name__ == "__main__":
	sys.exit(main())
