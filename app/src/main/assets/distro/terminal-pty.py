#!/usr/bin/python3
"""Terminal screen (Terminal.java): runs a command on a pseudo-terminal, so programs that need a
controlling terminal (debconf's Readline frontend, read -p, passwd) work. Copies standard input to
the terminal and the terminal's output to standard output. Echo is off: the screen shows typed lines
itself. Ctrl+C and Ctrl+D arrive as \\x03 and \\x04 and work as on a terminal.

Usage: terminal-pty.py COMMAND [ARG...]
"""
import fcntl
import os
import pty
import select
import struct
import sys
import termios


def write_all(fd, data):
	while data:
		data = data[os.write(fd, data):]


ROWS, COLS = 25, 80


def main():
	pid, master = pty.fork()
	if pid == 0:
		attrs = termios.tcgetattr(0)
		attrs[3] &= ~(termios.ECHO | termios.ECHONL)
		termios.tcsetattr(0, termios.TCSANOW, attrs)
		os.execvp(sys.argv[1], sys.argv[1:])
	fcntl.ioctl(master, termios.TIOCSWINSZ, struct.pack("HHHH", ROWS, COLS, 0, 0))
	stdin_open = True
	while True:
		fds = [master] + ([0] if stdin_open else [])
		ready, _, _ = select.select(fds, [], [])
		if master in ready:
			try:
				data = os.read(master, 65536)
			except OSError:
				data = b""
			if not data:
				break
			write_all(1, data)
		if 0 in ready:
			data = os.read(0, 65536)
			if data:
				write_all(master, data)
			else:
				stdin_open = False
	_, status = os.waitpid(pid, 0)
	sys.exit(os.waitstatus_to_exitcode(status))


if __name__ == "__main__":
	main()
