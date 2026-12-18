"""Files on the clipboard, in the form Caja, Nautilus and GTK's file dialogs read
(x-special/gnome-copied-files), for Copy and Cut in Explorer and on the desktop. PyGObject has no
gtk_clipboard_set_with_data, so the selection is owned through an X connection of this module's own,
served from GLib's main loop. Pasting reads the clipboard through GTK (request_files)."""

from urllib.parse import unquote, urlparse

from gi.repository import Gdk, GLib, Gtk
from Xlib import X, Xatom, display, error
from Xlib.protocol import event as xevent

GNOME_FILES = "x-special/gnome-copied-files"


class _Source(GLib.Source):
	def __init__(self, owner):
		super().__init__()
		self.owner = owner
		self.add_unix_fd(owner.dpy.fileno(), GLib.IOCondition.IN)

	def prepare(self):
		return self.owner.dpy.pending_events() > 0, -1

	def check(self):
		return self.owner.dpy.pending_events() > 0

	def dispatch(self, callback, args):
		self.owner.process()
		return True


class FileClipboard:
	def __init__(self):
		self.dpy = display.Display()
		self.dpy.set_error_handler(lambda *a: None)
		root = self.dpy.screen().root
		self.win = root.create_window(-10, -10, 1, 1, 0, X.CopyFromParent, override_redirect=True)
		names = ["CLIPBOARD", "TARGETS", "TIMESTAMP", GNOME_FILES, "text/uri-list", "UTF8_STRING"]
		self.atoms = {n: self.dpy.intern_atom(n) for n in names}
		self.content = None  # (cut, [uris])
		self.source = _Source(self)
		self.source.attach(None)

	def set_files(self, cut, uris):
		self.content = (cut, list(uris))
		self.win.set_selection_owner(self.atoms["CLIPBOARD"], X.CurrentTime)
		self.dpy.flush()

	def clear(self):
		if self.content is not None:
			self.content = None
			self.win.set_selection_owner(X.NONE, X.CurrentTime)
			self.dpy.flush()

	def process(self):
		while self.dpy.pending_events():
			ev = self.dpy.next_event()
			if ev.type == X.SelectionRequest:
				self.answer(ev)
			elif ev.type == X.SelectionClear:
				self.content = None
		self.dpy.flush()

	def answer(self, ev):
		a = self.atoms
		prop = ev.property or ev.target
		data = None
		if self.content and ev.selection == a["CLIPBOARD"]:
			cut, uris = self.content
			if ev.target == a["TARGETS"]:
				data = (Xatom.ATOM, 32, [a["TARGETS"], a["TIMESTAMP"], a[GNOME_FILES], a["text/uri-list"],
										 a["UTF8_STRING"], Xatom.STRING])
			elif ev.target == a[GNOME_FILES]:
				data = (ev.target, 8, ("cut" if cut else "copy").encode() + b"\n" + "\n".join(uris).encode())
			elif ev.target == a["text/uri-list"]:
				data = (ev.target, 8, "\r\n".join(uris).encode() + b"\r\n")
			elif ev.target in (a["UTF8_STRING"], Xatom.STRING):
				data = (ev.target, 8, "\n".join(unquote(urlparse(u).path) for u in uris).encode())
			elif ev.target == a["TIMESTAMP"]:
				data = (Xatom.INTEGER, 32, [0])
		if data is None:
			prop = X.NONE
		else:
			try:
				ev.requestor.change_property(prop, data[0], data[1], data[2])
			except error.XError:
				prop = X.NONE
		reply = xevent.SelectionNotify(time=ev.time, requestor=ev.requestor, selection=ev.selection,
									   target=ev.target, property=prop)
		try:
			ev.requestor.send_event(reply, event_mask=X.NoEventMask)
		except error.XError:
			pass


def request_files(callback):
	"""Calls callback(cut, [uris]) with the files on the clipboard, or callback(False, []) when there
	are none."""
	clipboard = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)

	def got_gnome(_clip, data):
		raw = data.get_data() if data and data.get_length() > 0 else None
		if raw:
			lines = raw.decode("utf-8", "replace").splitlines()
			if lines and lines[0] in ("copy", "cut"):
				callback(lines[0] == "cut", [u for u in lines[1:] if u])
				return
		clipboard.request_contents(Gdk.Atom.intern("text/uri-list", False), got_list)

	def got_list(_clip, data):
		raw = data.get_data() if data and data.get_length() > 0 else None
		uris = []
		if raw:
			uris = [u.strip() for u in raw.decode("utf-8", "replace").splitlines() if u.strip() and not u.startswith("#")]
		callback(False, uris)

	clipboard.request_contents(Gdk.Atom.intern(GNOME_FILES, False), got_gnome)


_instance = None


def get():
	global _instance
	if _instance is None:
		_instance = FileClipboard()
	return _instance
