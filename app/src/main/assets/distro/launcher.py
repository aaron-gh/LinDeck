#!/usr/bin/python3
"""Starts applications in the running session on request.

Reads lines from the FIFO $XDG_RUNTIME_DIR/lindeck-launch: "desktop<TAB><path of a .desktop file>"
or "exec<TAB><command line>". Each application starts in its own session (setsid) with this
process's environment: the session D-Bus, display, sound server and accessibility settings.
"""

import configparser
import os
import shlex
import shutil
import stat
import subprocess
import sys
import time

FIFO = os.path.join(os.environ.get("XDG_RUNTIME_DIR", "/tmp"), "lindeck-launch")
FIELD_CODES = {"%f", "%F", "%u", "%U", "%d", "%D", "%n", "%N", "%i", "%c", "%k", "%v", "%m"}


def desktop_command(path):
	parser = configparser.RawConfigParser(interpolation=None, strict=False)
	parser.optionxform = str
	parser.read(path, encoding="utf-8")
	entry = dict(parser.items("Desktop Entry"))
	argv = [a.replace("%%", "%") for a in shlex.split(entry["Exec"]) if a not in FIELD_CODES]
	if entry.get("Terminal", "").lower() == "true":
		argv = ["mate-terminal", "-x", *argv]
	return argv, entry.get("Path") or None, entry.get("Name", path)


def add_no_sandbox(argv):
	"""Electron and Chromium builds need --no-sandbox under proot (no namespaces, no setuid)."""
	exe = shutil.which(argv[0])
	if not exe:
		return argv
	folder = os.path.dirname(os.path.realpath(exe))
	if os.path.exists(os.path.join(folder, "chrome-sandbox")) and "--no-sandbox" not in argv:
		return [argv[0], "--no-sandbox", *argv[1:]]
	return argv


def launch(kind, value):
	cwd = None
	if kind == "desktop":
		argv, cwd, name = desktop_command(value)
	elif kind == "exec":
		argv, name = shlex.split(value), value
	else:
		print(f"launcher: unknown request {kind}", flush=True)
		return
	argv = add_no_sandbox(argv)
	print(f"launcher: starting {name}: {' '.join(argv)}", flush=True)
	try:
		subprocess.Popen(argv, cwd=cwd, start_new_session=True, stdin=subprocess.DEVNULL)
	except OSError as e:
		print(f"launcher: {name} failed: {e}", flush=True)


def ensure_fifo():
	"""Makes FIFO a FIFO again if it is missing or something else, such as a file written in its place."""
	try:
		if stat.S_ISFIFO(os.stat(FIFO).st_mode):
			return
		os.unlink(FIFO)
	except FileNotFoundError:
		pass
	os.mkfifo(FIFO, 0o600)


def main():
	try:
		os.unlink(FIFO)
	except FileNotFoundError:
		pass
	while True:
		ensure_fifo()
		try:
			f = open(FIFO, encoding="utf-8")
		except OSError as e:
			# Seen under proot after starting a program: ENOENT for the FIFO just made.
			print(f"launcher: {FIFO}: {e}", flush=True)
			time.sleep(1)
			continue
		with f:
			for line in f:
				kind, _, value = line.rstrip("\n").partition("\t")
				if value:
					try:
						launch(kind, value)
					except Exception as e:  # noqa: BLE001 - one bad request must not end the launcher
						print(f"launcher: {e}", flush=True)


if __name__ == "__main__":
	sys.exit(main())
