#!/usr/bin/python3
"""Steam's compatibility tools for arm64 (steam-compat.py STEAM_FOLDER), run by lindeck-steam before
the client starts. Ported in part from DroidDeck's steam-compatibility (GPL-3.0).

- lindeck-proton-arm64 runs Windows games through Valve's ARM64 Proton (app 4427310, "Proton
  Experimental (ARM64)", or "Proton 11.0 (ARM64)"), which Steam downloads. Its manifest names no
  Steam Linux Runtime: pressure-vessel's containers need user namespaces, which Android doesn't give
  apps. It's the default tool (CompatToolMapping "0"), set while the client doesn't run.
- lindeck-fex runs x86 Linux games through FEX (Valve's FEX-Emu, app 3127680) on the Steam Linux
  Runtime's files (sniper, app 1628350). Chosen per game in its Compatibility properties.
- Proton's dependencies with no arm64 build (EasyAntiCheat Runtime 1826330, Steam Linux Runtime
  scout 1070560) are marked installed, so that launches don't wait for them.
"""
import os
import re
import sys

PROTON_TOOL = "lindeck-proton-arm64"
FEX_TOOL = "lindeck-fex"
LIB = "/usr/local/lib/lindeck-steam"


def write_if_changed(path, text, mode=0o644):
	try:
		with open(path) as f:
			if f.read() == text:
				return
	except OSError:
		pass
	with open(path + ".tmp", "w") as f:
		f.write(text)
	os.chmod(path + ".tmp", mode)
	os.replace(path + ".tmp", path)


def tool(root, name, display, from_os, script, manifest_extra):
	folder = os.path.join(root, "compatibilitytools.d", name)
	os.makedirs(folder, exist_ok=True)
	write_if_changed(os.path.join(folder, "compatibilitytool.vdf"), f'''"compatibilitytools"
{{
	"compat_tools"
	{{
		"{name}"
		{{
			"install_path" "."
			"display_name" "{display}"
			"from_oslist" "{from_os}"
			"to_oslist" "linux"
		}}
	}}
}}
''')
	write_if_changed(os.path.join(folder, "toolmanifest.vdf"), f'''"manifest"
{{
	"version" "2"
	"commandline" "/{os.path.basename(script)} %verb%"
{manifest_extra}}}
''')
	with open(script) as f:
		write_if_changed(os.path.join(folder, os.path.basename(script)), f.read(), 0o755)


def client_running():
	for pid in os.listdir("/proc"):
		if not pid.isdigit():
			continue
		try:
			with open(f"/proc/{pid}/cmdline", "rb") as f:
				argv0 = f.read().split(b"\0", 1)[0]
		except OSError:
			continue
		if argv0.endswith(b"steamrtarm64/steam") or argv0 == b"steam":
			return True
	return False


def set_default_tool(root):
	"""CompatToolMapping "0" in config/config.vdf: the tool for Windows games without one of their own."""
	path = os.path.join(root, "config", "config.vdf")
	entry = f'"0"\n{{\n"name"\t\t"{PROTON_TOOL}"\n"config"\t\t""\n"priority"\t\t"75"\n}}\n'
	try:
		with open(path) as f:
			text = f.read()
	except OSError:
		os.makedirs(os.path.dirname(path), exist_ok=True)
		text = '"InstallConfigStore"\n{\n"Software"\n{\n"Valve"\n{\n"Steam"\n{\n}\n}\n}\n}\n'
	mapping = re.search(r'"CompatToolMapping"\s*\{', text)
	if mapping:
		body_start = mapping.end()
		zero = re.compile(r'"0"\s*\{[^{}]*\}').search(text, body_start)
		depth, i = 1, body_start
		while i < len(text) and depth:
			depth += {"{": 1, "}": -1}.get(text[i], 0)
			i += 1
		if zero and zero.start() < i:
			if f'"{PROTON_TOOL}"' in zero.group(0):
				return
			text = text[:zero.start()] + entry.rstrip("\n") + text[zero.end():]
		else:
			text = text[:body_start] + "\n" + entry + text[body_start:]
	else:
		steam = re.search(r'"Steam"\s*\{', text)
		if not steam:
			return
		text = text[:steam.end()] + '\n"CompatToolMapping"\n{\n' + entry + "}\n" + text[steam.end():]
	write_if_changed(path, text)


def seed_manifests(root):
	apps = {"1826330": "Proton EasyAntiCheat Runtime", "1070560": "Steam Linux Runtime"}
	steamapps = os.path.join(root, "steamapps")
	os.makedirs(steamapps, exist_ok=True)
	for appid, name in apps.items():
		path = os.path.join(steamapps, f"appmanifest_{appid}.acf")
		if os.path.exists(path):
			continue
		write_if_changed(path, f'''"AppState"
{{
	"appid"		"{appid}"
	"Universe"		"1"
	"name"		"{name}"
	"StateFlags"		"4"
	"installdir"		"{name}"
	"AutoUpdateBehavior"		"1"
}}
''')
		os.makedirs(os.path.join(steamapps, "common", name), exist_ok=True)


def main():
	root = sys.argv[1]
	tool(root, PROTON_TOOL, "Proton ARM64", "windows", f"{LIB}/lindeck-proton",
		'\t"use_sessions" "1"\n\t"compatmanager_layer_name" "proton"\n')
	tool(root, FEX_TOOL, "Linux x86 (FEX)", "linux", f"{LIB}/lindeck-fex", '\t"use_tool_subprocess_reaper" "1"\n')
	seed_manifests(root)
	if not client_running():
		set_default_tool(root)


if __name__ == "__main__":
	main()
