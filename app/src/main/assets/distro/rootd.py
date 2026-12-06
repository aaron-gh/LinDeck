#!/usr/bin/python3
"""Runs commands as root for the session's sudo (sudo-shim.py). Started by LinDeck in a proot instance
with a fake root ID; listens on /run/lindeck/root.sock, in LinDeck's private storage.

Frames in both directions: 1 byte type, 4 bytes big-endian length, payload.
Client to helper: h (JSON header: argv, cwd, env, tty, rows, cols), i (input), e (end of input),
w (window size: rows, cols as two big-endian u16).
Helper to client: o (output), r (error output, without a terminal), x (exit status, big-endian i32).
"""
import fcntl
import json
import os
import pty
import selectors
import signal
import socket
import struct
import subprocess
import sys
import termios
import threading

SOCKET = "/run/lindeck/root.sock"
HEADER = struct.Struct(">cI")


def send(conn, kind, payload=b""):
	conn.sendall(HEADER.pack(kind, len(payload)) + payload)


def frames(conn):
	buf = b""
	while True:
		data = conn.recv(65536)
		if not data:
			return
		buf += data
		while len(buf) >= HEADER.size:
			kind, length = HEADER.unpack_from(buf)
			if len(buf) < HEADER.size + length:
				break
			yield kind, buf[HEADER.size:HEADER.size + length]
			buf = buf[HEADER.size + length:]


def set_size(fd, rows, cols):
	fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))


def serve(conn):
	stream = frames(conn)
	kind, payload = next(stream)
	if kind != b"h":
		return
	req = json.loads(payload)
	env = {"PATH": "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "HOME": "/root",
		"USER": "root", "LOGNAME": "root", "SHELL": "/bin/bash", "SUDO_USER": "user"}
	env.update(req.get("env", {}))
	cwd = req.get("cwd") or "/root"
	if not os.path.isdir(cwd):
		cwd = "/root"
	argv = req["argv"]
	try:
		if req.get("tty"):
			pid, master = pty.fork()
			if pid == 0:
				os.chdir(cwd)
				os.execvpe(argv[0], argv, env)
			set_size(master, req.get("rows", 24), req.get("cols", 80))
			run_tty(conn, stream, pid, master)
		else:
			run_pipes(conn, stream, argv, cwd, env)
	except OSError as e:
		send(conn, b"r", f"sudo: {argv[0]}: {e.strerror}\n".encode())
		send(conn, b"x", struct.pack(">i", 127))


def run_tty(conn, stream, pid, master):
	def from_client():
		for kind, payload in stream:
			if kind == b"i":
				os.write(master, payload)
			elif kind == b"e":
				os.write(master, b"\x04")
			elif kind == b"w":
				rows, cols = struct.unpack(">HH", payload)
				set_size(master, rows, cols)
		try:
			os.kill(pid, signal.SIGHUP)
		except ProcessLookupError:
			pass
	threading.Thread(target=from_client, daemon=True).start()
	while True:
		try:
			data = os.read(master, 65536)
		except OSError:
			break
		if not data:
			break
		send(conn, b"o", data)
	_, status = os.waitpid(pid, 0)
	send(conn, b"x", struct.pack(">i", os.waitstatus_to_exitcode(status)))


def run_pipes(conn, stream, argv, cwd, env):
	proc = subprocess.Popen(argv, cwd=cwd, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
		stderr=subprocess.PIPE)
	def from_client():
		for kind, payload in stream:
			if kind == b"i":
				try:
					proc.stdin.write(payload)
					proc.stdin.flush()
				except BrokenPipeError:
					pass
			elif kind == b"e":
				proc.stdin.close()
		if proc.poll() is None:
			proc.terminate()
	threading.Thread(target=from_client, daemon=True).start()
	lock = threading.Lock()
	def pump(pipe, kind):
		for data in iter(lambda: pipe.read1(65536), b""):
			with lock:
				send(conn, kind, data)
	threads = [threading.Thread(target=pump, args=(proc.stdout, b"o")),
		threading.Thread(target=pump, args=(proc.stderr, b"r"))]
	for t in threads:
		t.start()
	for t in threads:
		t.join()
	send(conn, b"x", struct.pack(">i", proc.wait()))


def main():
	try:
		os.unlink(SOCKET)
	except FileNotFoundError:
		pass
	server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
	server.bind(SOCKET)
	os.chmod(SOCKET, 0o600)
	server.listen(8)
	while True:
		conn, _ = server.accept()
		def handle(c=conn):
			with c:
				try:
					serve(c)
				except (BrokenPipeError, ConnectionResetError, StopIteration):
					pass
		threading.Thread(target=handle, daemon=True).start()


if __name__ == "__main__":
	sys.exit(main())
