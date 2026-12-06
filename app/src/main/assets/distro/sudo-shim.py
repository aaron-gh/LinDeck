#!/usr/bin/python3
"""sudo for the LinDeck session: runs the command as root through LinDeck's root helper (rootd.py).
The session runs with the app's real UID, so the setuid sudo cannot work. Passwordless, as the
session's sudo was. Supports: sudo [-n] [-E] [-H] [-u root] [-i | -s] [command...], -v, -k.
"""
import json
import os
import select
import shutil
import signal
import socket
import struct
import sys
import termios
import tty

SOCKET = "/run/lindeck/root.sock"
HEADER = struct.Struct(">cI")
KEEP_ENV = ("TERM", "LANG", "LC_ALL", "DISPLAY", "XAUTHORITY", "COLORTERM")


def usage(msg):
	sys.stderr.write(f"sudo: {msg}\n")
	sys.exit(1)


def parse(args):
	preserve = False
	shell = None
	while args and args[0].startswith("-") and args[0] != "--":
		a = args.pop(0)
		if a in ("-n", "-H", "-S", "-A", "-b"):
			continue
		if a in ("-E", "--preserve-env"):
			preserve = True
		elif a == "-u":
			if not args or args.pop(0) not in ("root", "0", "#0"):
				usage("only root is supported")
		elif a in ("-i", "--login"):
			shell = ["/bin/bash", "-l"]
		elif a in ("-s", "--shell"):
			shell = ["/bin/bash"]
		elif a in ("-v", "-k", "-K", "--validate", "--reset-timestamp"):
			sys.exit(0)
		else:
			usage(f"option {a} is not supported")
	if args and args[0] == "--":
		args.pop(0)
	if shell:
		return (shell + (["-c", " ".join(args)] if args else [])), preserve, shell[-1] == "-l"
	if not args:
		usage("usage: sudo [-E] [-i|-s] command")
	return args, preserve, False


def send(conn, kind, payload=b""):
	conn.sendall(HEADER.pack(kind, len(payload)) + payload)


def main():
	argv, preserve, login = parse(sys.argv[1:])
	env = dict(os.environ) if preserve else {k: os.environ[k] for k in KEEP_ENV if k in os.environ}
	for k in ("HOME", "USER", "LOGNAME", "PATH"):
		env.pop(k, None)
	conn = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
	try:
		conn.connect(SOCKET)
	except OSError:
		sys.exit("sudo: LinDeck's root helper is not running")
	is_tty = sys.stdin.isatty() and sys.stdout.isatty()
	size = shutil.get_terminal_size()
	send(conn, b"h", json.dumps({"argv": argv, "cwd": "/root" if login else os.getcwd(), "env": env, "tty": is_tty,
		"rows": size.lines, "cols": size.columns}).encode())
	saved = None
	if is_tty:
		saved = termios.tcgetattr(0)
		tty.setraw(0)
		signal.signal(signal.SIGWINCH, lambda *_: send(conn, b"w", struct.pack(">HH",
			*reversed(shutil.get_terminal_size()))))
	status = 1
	try:
		buf = b""
		stdin_open = True
		while True:
			fds = [conn] + ([0] if stdin_open else [])
			try:
				ready, _, _ = select.select(fds, [], [])
			except InterruptedError:
				continue
			if 0 in ready:
				data = os.read(0, 65536)
				if data:
					send(conn, b"i", data)
				else:
					send(conn, b"e")
					stdin_open = False
			if conn in ready:
				data = conn.recv(65536)
				if not data:
					break
				buf += data
				done = False
				while len(buf) >= HEADER.size:
					kind, length = HEADER.unpack_from(buf)
					if len(buf) < HEADER.size + length:
						break
					payload = buf[HEADER.size:HEADER.size + length]
					buf = buf[HEADER.size + length:]
					if kind == b"o":
						os.write(1, payload)
					elif kind == b"r":
						os.write(2, payload)
					elif kind == b"x":
						status = struct.unpack(">i", payload)[0]
						done = True
				if done:
					break
	finally:
		if saved is not None:
			termios.tcsetattr(0, termios.TCSADRAIN, saved)
	sys.exit(status if status >= 0 else 128 - status)


if __name__ == "__main__":
	main()
