#!/usr/bin/python3
"""Text between the Linux clipboard (the X CLIPBOARD selection) and LinDeck (ClipboardSync), with
LinDeck's X server. Started by desktop.sh; connects to /run/lindeck/clipboard.sock, again after it
closes.

Messages both ways: a 4-byte big-endian length, then UTF-8 text.
- Linux to Android: when a program takes the CLIPBOARD selection (XFixes), its text is sent.
- Android to Linux: text from LinDeck makes this client the CLIPBOARD owner, which gives the text to
  programs that paste. The PRIMARY selection (selected text) is left alone.
"""

import select
import socket
import struct
import time
import traceback

from Xlib import X, Xatom, display, error
from Xlib.ext import xfixes
from Xlib.protocol import event

SOCKET = "/run/lindeck/clipboard.sock"


def wid(w):
	"""A window's ID: python-xlib gives event fields as Window objects."""
	return getattr(w, "id", w)
MAX_TEXT = 1 << 20


class Bridge:
	def __init__(self):
		self.d = display.Display()
		self.d.xfixes_query_version()
		self.win = self.d.screen().root.create_window(0, 0, 1, 1, 0, X.CopyFromParent)
		atom = lambda name: self.d.intern_atom(name)
		self.clipboard = atom("CLIPBOARD")
		self.utf8 = atom("UTF8_STRING")
		self.targets = atom("TARGETS")
		self.text_atom = atom("TEXT")
		self.prop = atom("LINDECK_CLIPBOARD")
		self.d.xfixes_select_selection_input(self.win, self.clipboard, xfixes.XFixesSetSelectionOwnerNotifyMask)
		self.d.flush()
		self.owned = None  # Text from Android while this client owns CLIPBOARD.
		self.last = None  # The text last passed either way.
		self.sock = None
		self.buffer = b""

	def connect(self):
		s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
		try:
			s.connect(SOCKET)
		except OSError:
			s.close()
			return
		self.sock = s
		self.buffer = b""

	def send(self, text):
		if not self.sock:
			return
		data = text.encode("utf-8")
		try:
			self.sock.sendall(struct.pack(">I", len(data)) + data)
		except OSError:
			self.disconnect()

	def disconnect(self):
		if self.sock:
			self.sock.close()
		self.sock = None

	def from_android(self):
		try:
			chunk = self.sock.recv(65536)
		except OSError:
			chunk = b""
		if not chunk:
			self.disconnect()
			return
		self.buffer += chunk
		while len(self.buffer) >= 4:
			length = struct.unpack(">I", self.buffer[:4])[0]
			if length > MAX_TEXT:
				self.disconnect()
				return
			if len(self.buffer) < 4 + length:
				return
			text = self.buffer[4:4 + length].decode("utf-8", "replace")
			self.buffer = self.buffer[4 + length:]
			self.owned = text
			self.last = text
			self.win.set_selection_owner(self.clipboard, X.CurrentTime)
			self.d.flush()

	def on_event(self, e):
		# python-xlib makes its own class for the XFixes event: matched by name.
		if type(e).__name__ == "SetSelectionOwnerNotify":
			if wid(e.owner) not in (0, self.win.id) and e.selection == self.clipboard:
				self.owned = None
				self.win.convert_selection(self.clipboard, self.utf8, self.prop, X.CurrentTime)
				self.d.flush()
		elif e.type == X.SelectionNotify and wid(e.requestor) == self.win.id:
			if e.property == X.NONE:
				return
			reply = self.win.get_full_property(self.prop, X.AnyPropertyType)
			self.win.delete_property(self.prop)
			if reply is None or reply.property_type == self.d.intern_atom("INCR"):
				return
			value = reply.value
			text = value.decode("utf-8", "replace") if isinstance(value, bytes) else str(value)
			if text and text != self.last and len(text) <= MAX_TEXT:
				self.last = text
				self.send(text)
		elif e.type == X.SelectionRequest:
			self.answer(e)
		elif e.type == X.SelectionClear and e.atom == self.clipboard:
			self.owned = None

	def answer(self, e):
		prop = e.property if e.property != X.NONE else e.target
		ok = False
		requestor = self.d.create_resource_object("window", wid(e.requestor))
		if self.owned is not None and e.selection == self.clipboard:
			try:
				if e.target == self.targets:
					requestor.change_property(prop, Xatom.ATOM, 32, [self.targets, self.utf8, self.text_atom, Xatom.STRING])
					ok = True
				elif e.target in (self.utf8, self.text_atom):
					requestor.change_property(prop, self.utf8, 8, self.owned.encode("utf-8"))
					ok = True
				elif e.target == Xatom.STRING:
					requestor.change_property(prop, Xatom.STRING, 8, self.owned.encode("latin-1", "replace"))
					ok = True
			except error.XError:
				ok = False
		reply = event.SelectionNotify(time=e.time, requestor=wid(e.requestor), selection=e.selection, target=e.target,
			property=prop if ok else X.NONE)
		requestor.send_event(reply)
		self.d.flush()

	def run(self):
		while True:
			if not self.sock:
				self.connect()
			fds = [self.d.fileno()] + ([self.sock] if self.sock else [])
			# A short timeout: python-xlib may already hold events it read with a reply.
			readable, _, _ = select.select(fds, [], [], 0.2)
			if self.sock and self.sock in readable:
				self.from_android()
			while self.d.pending_events():
				self.on_event(self.d.next_event())


def main():
	while True:
		try:
			Bridge().run()
		except (error.ConnectionClosedError, error.DisplayConnectionError):
			# The X server has gone: the session ends.
			return
		except Exception:
			traceback.print_exc()
			time.sleep(1)


if __name__ == "__main__":
	main()
