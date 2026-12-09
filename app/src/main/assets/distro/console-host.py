#!/usr/bin/python3
"""Console mode: runs Fenrir on a terminal this process owns (fenrir -x --key-events), with no X
server, and passes it LinDeck's keys.

Key records from LinDeck's key socket go to Fenrir as Linux input_event records through a pipe
(/dev/fd/N); Fenrir uses its own keys and types the others into the shell, with the keymap from
XKB_DEFAULT_LAYOUT and XKB_DEFAULT_VARIANT. Text records are written to the terminal, which Fenrir
passes to the shell. The shell's output, which Fenrir writes to the terminal, is discarded.
Requires Fenrir with LinDeck's --key-events patch (fenrir-setup.sh).
"""
import fcntl
import os
import select
import shutil
import socket
import struct
import subprocess
import sys
import termios
import time

SOCKET_PATH = "/run/lindeck/keys.sock"
RECORD = struct.Struct("<BBH")
#: struct input_event: struct timeval, type, code, value.
EVENT = struct.Struct("@llHHi")
EV_SYN, EV_KEY = 0, 1
ROWS, COLS = 25, 80


class Keys:
	def __init__(self, fd: int) -> None:
		self.fd = fd
		self.pressed: set[int] = set()

	def send(self, code: int, value: int) -> None:
		now = time.time()
		sec, usec = int(now), int((now % 1) * 1_000_000)
		os.write(self.fd, EVENT.pack(sec, usec, EV_KEY, code, value) + EVENT.pack(sec, usec, EV_SYN, 0, 0))

	def press(self, code: int) -> None:
		# A press of a key that is down is a repeat.
		self.send(code, 2 if code in self.pressed else 1)
		self.pressed.add(code)

	def release(self, code: int) -> None:
		if code in self.pressed:
			self.pressed.discard(code)
			self.send(code, 0)

	def release_all(self) -> None:
		for code in list(self.pressed):
			self.release(code)


def main() -> None:
	if shutil.which("fenrir") is None:
		sys.exit("Fenrir is not installed")
	master, slave = os.openpty()
	fcntl.ioctl(slave, termios.TIOCSWINSZ, struct.pack("HHHH", ROWS, COLS, 0, 0))
	keys_read, keys_write = os.pipe()
	env = dict(os.environ, TERM="xterm-256color")
	# Fenrir's messages (stderr) go to LinDeck's log.
	child = subprocess.Popen(["fenrir", "-x", "--key-events", f"/dev/fd/{keys_read}"], stdin=slave,
			stdout=slave, env=env, pass_fds=(keys_read,), start_new_session=True)
	os.close(slave)
	os.close(keys_read)
	keys = Keys(keys_write)
	conn = None
	buf = b""
	while True:
		if conn is None:
			try:
				conn = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
				conn.connect(SOCKET_PATH)
				buf = b""
			except OSError:
				conn = None
		ready, _, _ = select.select([master] + ([conn] if conn else []), [], [], 1.0)
		if master in ready:
			try:
				if not os.read(master, 65536):
					break
			except OSError:
				break
		if conn and conn in ready:
			data = conn.recv(65536)
			if not data:
				conn.close()
				conn = None
				keys.release_all()
				continue
			buf += data
			try:
				while len(buf) >= RECORD.size:
					kind, _reserved, value = RECORD.unpack_from(buf)
					if kind == 2:
						if len(buf) < RECORD.size + value:
							break
						os.write(master, buf[RECORD.size:RECORD.size + value].replace(b"\n", b"\r"))
						buf = buf[RECORD.size + value:]
						continue
					buf = buf[RECORD.size:]
					if kind == 1:
						keys.press(value)
					else:
						keys.release(value)
			except BrokenPipeError:
				break
	sys.exit(child.wait())


if __name__ == "__main__":
	main()
