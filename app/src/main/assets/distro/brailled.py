#!/usr/bin/python3
"""Runs BRLTTY on the braille display that SandFly lends to LinDeck.

LinDeck connects SandFly's braille display to /run/lindeck/braille.sock. While LinDeck has the
display, BRLTTY runs the display's own driver and key tables on it, as on a Linux computer, and
Orca and LINDA reach it through BrlAPI. While SandFly has it, BRLTTY's driver is suspended through
BrlAPI, so that BRLTTY closes the device, and BrlAPI clients stay connected.

The device, by how SandFly reaches the display:
- Bluetooth serial: a pty, which BRLTTY opens as a serial port.
- HID: a hidraw device that liblindeck-brl.so emulates in BRLTTY (see lindeck-brl.c).
- USB: a file under /dev/bus/usb; liblindeck-brl.so gives BRLTTY the usbfs file descriptor
  from SandFly when BRLTTY opens it.

Frames on braille.sock: u8 type, u32 big-endian length, payload.
From LinDeck: D display (JSON), N no display, T taken (payload: HID report descriptor; over USB,
  with the usbfs file descriptor), S give the display back, d data from the display.
To LinDeck: w data to the display, A the device is closed after S.
"""
import ctypes
import json
import os
import selectors
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
import tty

LINDECK_SOCKET = "/run/lindeck/braille.sock"
BRL_DIR = "/run/lindeck/brl"
HID_NODE = BRL_DIR + "/hidraw0"
HID_SOCKET = BRL_DIR + "/hid.sock"
USB_SOCKET = BRL_DIR + "/usb.sock"
USB_DIR = "/dev/bus/usb"
USB_NODE = USB_DIR + "/001/001"
SHIM = "/usr/local/lib/lindeck/liblindeck-brl.so"
# Built by braille-setup.sh with Linux HID support, which Debian's brltty package lacks.
BRLTTY = "/usr/local/bin/brltty"
BUS_USB = 3
BUS_BLUETOOTH = 5
# BRLTTY's BrlAPI server is ready within this many seconds of starting, or not at all.
BRLAPI_WAIT = 3


def log(*args):
	print("brailled:", *args, flush=True)


class BrlApi:
	"""Suspends and resumes BRLTTY's braille driver through libbrlapi."""

	def __init__(self):
		self.lib = ctypes.CDLL("libbrlapi.so.0.8")
		self.lib.brlapi_openConnection.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
		self.lib.brlapi_suspendDriver.argtypes = [ctypes.c_char_p]
		self.lib.brlapi_getDriverName.argtypes = [ctypes.c_char_p, ctypes.c_size_t]
		self.lib.brlapi_error_location.restype = ctypes.c_void_p
		self.lib.brlapi_strerror.restype = ctypes.c_char_p
		self.lib.brlapi_strerror.argtypes = [ctypes.c_void_p]
		self.fd = -1
		self.suspended = False
		# Suspending and resuming come from the loop and from the resume thread.
		self.lock = threading.Lock()

	def error(self):
		try:
			return self.lib.brlapi_strerror(self.lib.brlapi_error_location()).decode()
		except Exception:
			return "error"

	def connect(self):
		if self.fd >= 0:
			return True
		deadline = time.monotonic() + BRLAPI_WAIT
		while time.monotonic() < deadline:
			self.fd = self.lib.brlapi_openConnection(None, None)
			if self.fd >= 0:
				return True
			time.sleep(0.2)
		log("BrlAPI connection failed:", self.error())
		return False

	def close(self):
		if self.fd >= 0:
			self.lib.brlapi_closeConnection()
		self.fd = -1
		self.suspended = False

	def suspend(self):
		with self.lock:
			return self._suspend()

	def _suspend(self):
		if self.suspended:
			return True
		if not self.connect():
			return False
		# Suspending names the driver as BRLTTY does, such as "HandyTech", not by its code.
		name = ctypes.create_string_buffer(64)
		if self.lib.brlapi_getDriverName(name, len(name)) < 0:
			log("driver name:", self.error())
			return False
		if self.lib.brlapi_suspendDriver(name.value) < 0:
			log("suspend failed:", self.error())
			return False
		self.suspended = True
		return True

	def resume(self):
		with self.lock:
			return self._resume()

	def _resume(self):
		if not self.suspended:
			return True
		if self.lib.brlapi_resumeDriver() < 0:
			log("resume failed:", self.error())
			return False
		self.suspended = False
		return True


class Daemon:
	def __init__(self):
		self.sel = selectors.DefaultSelector()
		self.lindeck = None
		self.inbuf = b""
		self.fds = []
		self.display = None
		self.taken = False
		self.brltty = None
		self.brltty_key = None
		self.brlapi = BrlApi()
		self.pty_master = None
		self.pty_slave = None
		self.hid_info = None
		self.hid_clients = []
		self.usb_fd = None
		self.send_lock = threading.Lock()
		# Set by the resume thread when BRLTTY must start again.
		self.restart = False
		os.makedirs(BRL_DIR, exist_ok=True)
		for path in (HID_NODE, HID_SOCKET, USB_SOCKET):
			self.remove(path)
		self.hid_server = self.listen(HID_SOCKET, socket.SOCK_SEQPACKET, self.accept_hid)
		self.usb_server = self.listen(USB_SOCKET, socket.SOCK_STREAM, self.accept_usb)

	@staticmethod
	def remove(path):
		try:
			os.unlink(path)
		except FileNotFoundError:
			pass

	def listen(self, path, kind, handler):
		s = socket.socket(socket.AF_UNIX, kind)
		s.bind(path)
		s.listen(4)
		self.sel.register(s, selectors.EVENT_READ, handler)
		return s

	# LinDeck

	def connect_lindeck(self):
		while True:
			s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
			try:
				s.connect(LINDECK_SOCKET)
				break
			except OSError:
				s.close()
				time.sleep(1)
		self.lindeck = s
		self.sel.register(s, selectors.EVENT_READ, self.read_lindeck)

	def send(self, kind, payload=b""):
		with self.send_lock:
			try:
				self.lindeck.sendall(struct.pack(">BI", ord(kind), len(payload)) + payload)
			except OSError:
				pass

	def read_lindeck(self, s):
		try:
			data, fds, _, _ = socket.recv_fds(s, 65536, 4)
		except OSError:
			data, fds = b"", []
		self.fds.extend(fds)
		if not data:
			log("LinDeck closed the connection")
			self.shutdown()
			sys.exit(0)
		self.inbuf += data
		while len(self.inbuf) >= 5:
			kind, length = struct.unpack(">BI", self.inbuf[:5])
			if len(self.inbuf) < 5 + length:
				break
			payload = self.inbuf[5:5 + length]
			self.inbuf = self.inbuf[5 + length:]
			self.frame(chr(kind), payload)

	def frame(self, kind, payload):
		if kind == "d":
			self.from_display(payload)
		elif kind == "D":
			self.on_display(json.loads(payload.decode()))
		elif kind == "N":
			self.display = None
		elif kind == "T":
			fd = self.fds.pop(0) if self.fds else None
			self.on_taken(payload, fd)
		elif kind == "S":
			self.give_back()
			self.send("A")

	# The display

	def on_display(self, display):
		self.display = display
		key = self.key(display)
		if self.brltty and key != self.brltty_key:
			log("display changed; stopping BRLTTY")
			self.stop_brltty()

	@staticmethod
	def key(display):
		return (display.get("driver"), display.get("bus"), bool(display.get("hid")),
			display.get("address"), display.get("vendorId"), display.get("productId"))

	def on_taken(self, descriptor, fd):
		display = self.display
		if display is None:
			if fd is not None:
				os.close(fd)
			self.send("A")
			return
		self.taken = True
		if display.get("hid"):
			self.prepare_hid(display, descriptor)
		elif display.get("bus") == "usb":
			if fd is None:
				log("no USB file descriptor")
				return
			self.prepare_usb(fd)
		else:
			self.prepare_pty()
		if fd is not None and not (display.get("bus") == "usb" and not display.get("hid")):
			os.close(fd)
		if self.brltty is None:
			self.start_brltty(display)
		else:
			# Resuming opens the device, which this loop serves, so it runs on its own thread.
			threading.Thread(target=self.resume, daemon=True).start()

	def resume(self):
		if not self.brlapi.resume():
			self.restart = True

	def give_back(self):
		self.taken = False
		if self.brltty is not None and not self.brlapi.suspend():
			# Without suspending, only ending BRLTTY makes sure it closes the device.
			self.stop_brltty()
		self.remove(HID_NODE)
		for c in self.hid_clients:
			self.sel.unregister(c)
			c.close()
		self.hid_clients = []
		if self.usb_fd is not None:
			os.close(self.usb_fd)
			self.usb_fd = None
		self.remove(USB_NODE)

	def from_display(self, data):
		if not self.taken:
			return
		if self.pty_master is not None and not (self.display or {}).get("hid"):
			try:
				os.write(self.pty_master, data)
			except OSError:
				pass
		elif self.hid_clients:
			try:
				self.hid_clients[-1].send(data)
			except OSError:
				pass

	# Bluetooth serial: a pty

	def prepare_pty(self):
		if self.pty_master is not None:
			return
		self.pty_master, self.pty_slave = os.openpty()
		# Until BRLTTY sets the port up, the pty must not echo what the display sends.
		tty.setraw(self.pty_slave)
		os.set_blocking(self.pty_master, False)
		self.sel.register(self.pty_master, selectors.EVENT_READ, self.read_pty)

	def read_pty(self, fd):
		try:
			data = os.read(fd, 4096)
		except OSError:
			return
		if data and self.taken:
			self.send("w", data)

	# HID

	def prepare_hid(self, display, descriptor):
		bus = BUS_BLUETOOTH if display.get("bus") == "bluetooth" else BUS_USB
		name = display.get("name") or ""
		address = display.get("address") or ""
		self.hid_info = (struct.pack("<IHHH", bus, display.get("vendorId", 0) & 0xFFFF,
			display.get("productId", 0) & 0xFFFF, len(descriptor)) + descriptor
			+ name.encode() + b"\0" + b"lindeck\0" + address.encode() + b"\0")
		with open(HID_NODE, "w") as f:
			f.write(f"product={name}\n")

	def accept_hid(self, server):
		c, _ = server.accept()
		if not self.taken or self.hid_info is None:
			c.close()
			return
		c.send(self.hid_info)
		self.hid_clients.append(c)
		self.sel.register(c, selectors.EVENT_READ, self.read_hid)

	def read_hid(self, c):
		try:
			data = c.recv(65536)
		except OSError:
			data = b""
		if not data:
			self.sel.unregister(c)
			c.close()
			self.hid_clients.remove(c)
			return
		if self.taken:
			self.send("w", data)

	# USB

	def prepare_usb(self, fd):
		if self.usb_fd is not None:
			os.close(self.usb_fd)
		self.usb_fd = fd
		os.makedirs(os.path.dirname(USB_NODE), exist_ok=True)
		open(USB_NODE, "w").close()

	def accept_usb(self, server):
		c, _ = server.accept()
		try:
			if self.taken and self.usb_fd is not None:
				socket.send_fds(c, [b"u"], [self.usb_fd])
		except OSError:
			pass
		c.close()

	# BRLTTY

	def device(self, display):
		if display.get("hid"):
			if display.get("bus") == "bluetooth":
				# By address only: a name can hold "+", which separates BRLTTY's device parameters.
				return "hid:address=%s" % (display.get("address") or "")
			return "hid:vendor=%04X+product=%04X" % (display.get("vendorId", 0), display.get("productId", 0))
		if display.get("bus") == "usb":
			return "usb:"
		return "serial:" + os.ttyname(self.pty_slave)

	def start_brltty(self, display):
		driver = display.get("driver") or "auto"
		# BrlAPI clients authenticate with /etc/brlapi.key, as on Debian.
		args = [BRLTTY, "-n", "-e", "-b", driver, "-d", self.device(display), "-x", "no", "-s", "no",
			"-W", "/tmp/brltty", "-U", "/tmp/brltty"]
		# For troubleshooting: BRLTTY's log level, such as "debug".
		if os.environ.get("LINDECK_BRLTTY_LOG"):
			args += ["-l", os.environ["LINDECK_BRLTTY_LOG"]]
		env = dict(os.environ, LD_PRELOAD=SHIM, LINDECK_BRL_DIR=BRL_DIR)
		os.makedirs("/tmp/brltty", exist_ok=True)
		log("starting", " ".join(args))
		self.brltty = subprocess.Popen(args, env=env, stdin=subprocess.DEVNULL)
		self.brltty_key = self.key(display)

	def stop_brltty(self):
		self.brlapi.close()
		if self.brltty is not None:
			self.brltty.terminate()
			try:
				self.brltty.wait(5)
			except subprocess.TimeoutExpired:
				self.brltty.kill()
				self.brltty.wait()
		self.brltty = None
		self.brltty_key = None

	def check_brltty(self):
		if self.restart:
			self.restart = False
			if self.taken and self.display is not None:
				self.stop_brltty()
				self.start_brltty(self.display)
			return
		if self.brltty is not None and self.brltty.poll() is not None:
			log("BRLTTY ended with", self.brltty.returncode)
			self.brltty = None
			self.brltty_key = None
			self.brlapi.close()
			if self.taken and self.display is not None:
				time.sleep(1)
				self.start_brltty(self.display)

	def shutdown(self):
		self.give_back()
		self.stop_brltty()
		for path in (HID_SOCKET, USB_SOCKET):
			self.remove(path)

	def run(self):
		self.connect_lindeck()
		while True:
			for key, _ in self.sel.select(timeout=1):
				key.data(key.fileobj)
			self.check_brltty()


def main():
	daemon = Daemon()
	signal.signal(signal.SIGTERM, lambda *_: (daemon.shutdown(), sys.exit(0)))
	daemon.run()


if __name__ == "__main__":
	main()
