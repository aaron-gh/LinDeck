"""Notifications (org.freedesktop.Notifications): balloons above the notification area, as Windows XP
shows them. A balloon is an alert to the screen reader, which reads it as it appears, and it never
takes the focus; it closes after its time, or with a click."""

import logging

from gi.repository import Gdk, Gio, GLib, Gtk, Pango

from . import ui
from .ui import Atk

log = logging.getLogger("lindeck-wm")

XML = """
<node>
  <interface name="org.freedesktop.Notifications">
    <method name="GetCapabilities"><arg type="as" direction="out"/></method>
    <method name="Notify">
      <arg type="s" direction="in"/><arg type="u" direction="in"/><arg type="s" direction="in"/>
      <arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="as" direction="in"/>
      <arg type="a{sv}" direction="in"/><arg type="i" direction="in"/><arg type="u" direction="out"/>
    </method>
    <method name="CloseNotification"><arg type="u" direction="in"/></method>
    <method name="GetServerInformation">
      <arg type="s" direction="out"/><arg type="s" direction="out"/><arg type="s" direction="out"/>
      <arg type="s" direction="out"/>
    </method>
    <signal name="NotificationClosed"><arg type="u"/><arg type="u"/></signal>
    <signal name="ActionInvoked"><arg type="u"/><arg type="s"/></signal>
  </interface>
</node>
"""
PATH = "/org/freedesktop/Notifications"
IFACE = "org.freedesktop.Notifications"


class Balloon:
	def __init__(self, server, nid, app, summary, body, actions, timeout):
		self.server = server
		self.nid = nid
		self.actions = actions
		w = Gtk.Window(type=Gtk.WindowType.POPUP)
		w.set_type_hint(Gdk.WindowTypeHint.NOTIFICATION)
		w.get_style_context().add_class("lindeck-startmenu")
		ui.acc(w, name=summary or app, role=Atk.Role.NOTIFICATION)
		box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4, border_width=10)
		title = Gtk.Label(xalign=0, wrap=True, max_width_chars=40)
		title.set_markup(f"<b>{GLib.markup_escape_text(summary or app)}</b>")
		box.add(title)
		if body:
			text = Gtk.Label(xalign=0, wrap=True, max_width_chars=40, ellipsize=Pango.EllipsizeMode.END, lines=6)
			text.set_markup(body if _valid_markup(body) else GLib.markup_escape_text(body))
			box.add(text)
		events = Gtk.EventBox()
		events.add(box)
		events.connect("button-press-event", lambda *_: self.clicked())
		w.add(events)
		self.win = w
		w.show_all()
		self.place()
		self.timer = GLib.timeout_add(timeout, self.expire) if timeout > 0 else 0

	def place(self):
		shell = self.server.shell
		_m, nat = self.win.get_preferred_size()
		screen = Gdk.Screen.get_default()
		x = screen.get_width() - nat.width - 8
		y = screen.get_height() - shell.taskbar.height - nat.height - 8 - self.server.offset(self)
		self.win.move(max(0, x), max(0, y))

	def clicked(self):
		if "default" in self.actions:
			self.server.signal("ActionInvoked", GLib.Variant("(us)", (self.nid, "default")))
		self.close(2)

	def expire(self):
		self.timer = 0
		self.close(1)
		return False

	def close(self, reason):
		if self.timer:
			GLib.source_remove(self.timer)
			self.timer = 0
		self.win.destroy()
		self.server.closed(self, reason)


def _valid_markup(text):
	try:
		Pango.parse_markup(text, -1, "\0")
		return True
	except GLib.Error:
		return False


class NotificationServer:
	def __init__(self, shell):
		self.shell = shell
		self.balloons = {}
		self.next_id = 1
		self.bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
		self.node = Gio.DBusNodeInfo.new_for_xml(XML)
		Gio.bus_own_name_on_connection(self.bus, IFACE, Gio.BusNameOwnerFlags.REPLACE, self.on_acquired,
									   lambda *_: log.info("Another notification server runs"))

	def on_acquired(self, bus, name):
		bus.register_object(PATH, self.node.interfaces[0], self.on_call, None, None)

	def signal(self, name, params):
		self.bus.emit_signal(None, PATH, IFACE, name, params)

	def on_call(self, bus, sender, path, iface, method, params, inv):
		if method == "GetCapabilities":
			inv.return_value(GLib.Variant("(as)", (["body", "body-markup", "actions"],)))
		elif method == "GetServerInformation":
			inv.return_value(GLib.Variant("(ssss)", ("LinDeck", "LinDeck", "1.0", "1.2")))
		elif method == "CloseNotification":
			b = self.balloons.get(params.unpack()[0])
			if b is not None:
				b.close(3)
			inv.return_value(None)
		elif method == "Notify":
			app, replaces, _icon, summary, body, actions, hints, timeout = params.unpack()
			nid = replaces if replaces and replaces in self.balloons else self.next_id
			if nid == self.next_id:
				self.next_id += 1
			old = self.balloons.pop(nid, None)
			if old is not None:
				old.close(0)
			urgency = hints.get("urgency", 1)
			if timeout < 0:
				timeout = 0 if urgency == 2 else 8000
			action_keys = actions[0::2]
			self.balloons[nid] = Balloon(self, nid, app, summary, body, action_keys, timeout)
			inv.return_value(GLib.Variant("(u)", (nid,)))
		else:
			inv.return_dbus_error("org.freedesktop.DBus.Error.UnknownMethod", method)

	def offset(self, balloon):
		"""Balloons stack upwards, the newest lowest."""
		total = 0
		for b in self.balloons.values():
			if b is balloon:
				break
			_m, nat = b.win.get_preferred_size()
			total += nat.height + 6
		return total

	def closed(self, balloon, reason):
		if self.balloons.get(balloon.nid) is balloon:
			del self.balloons[balloon.nid]
			if reason:
				self.signal("NotificationClosed", GLib.Variant("(uu)", (balloon.nid, reason)))
