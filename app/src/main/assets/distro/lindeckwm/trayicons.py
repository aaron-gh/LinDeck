"""Other programs' icons in the notification area, each a button the screen reader names.

Two protocols: StatusNotifierItem on D-Bus (AppIndicator, Qt, Electron, Steam), for which this
module is the StatusNotifierWatcher and host; and the X system tray (XEmbed, GtkStatusIcon), whose
selection the window manager owns (xwm.py) and whose icons are embedded with Gtk.Socket.

Keys on an icon's button, as on Windows' notification area: Space and Enter a click, the
Applications key and Shift+F10 the icon's menu."""

import logging

from gi.repository import Gdk, GdkPixbuf, Gio, GLib, Gtk

from . import apps, ui

log = logging.getLogger("lindeck-wm")

try:
	import gi

	gi.require_version("DbusmenuGtk3", "0.4")
	from gi.repository import DbusmenuGtk3
except (ImportError, ValueError):
	DbusmenuGtk3 = None

WATCHER_XML = """
<node>
  <interface name="org.kde.StatusNotifierWatcher">
    <method name="RegisterStatusNotifierItem"><arg name="service" type="s" direction="in"/></method>
    <method name="RegisterStatusNotifierHost"><arg name="service" type="s" direction="in"/></method>
    <property name="RegisteredStatusNotifierItems" type="as" access="read"/>
    <property name="IsStatusNotifierHostRegistered" type="b" access="read"/>
    <property name="ProtocolVersion" type="i" access="read"/>
    <signal name="StatusNotifierItemRegistered"><arg type="s"/></signal>
    <signal name="StatusNotifierItemUnregistered"><arg type="s"/></signal>
    <signal name="StatusNotifierHostRegistered"/>
  </interface>
</node>
"""
WATCHER = "org.kde.StatusNotifierWatcher"
ITEM_IFACE = "org.kde.StatusNotifierItem"


def pixbuf_from_pixmaps(pixmaps, size):
	"""The IconPixmap closest to size: ARGB32 in network byte order, made RGBA."""
	if not pixmaps:
		return None
	w, h, data = min(pixmaps, key=lambda p: abs(p[0] - size))
	if w <= 0 or h <= 0 or len(data) < w * h * 4:
		return None
	argb = bytes(data)
	rgba = bytearray(len(argb))
	rgba[0::4] = argb[1::4]
	rgba[1::4] = argb[2::4]
	rgba[2::4] = argb[3::4]
	rgba[3::4] = argb[0::4]
	pb = GdkPixbuf.Pixbuf.new_from_bytes(GLib.Bytes.new(bytes(rgba)), GdkPixbuf.Colorspace.RGB, True, 8, w, h, w * 4)
	return pb.scale_simple(size, size, GdkPixbuf.InterpType.BILINEAR) if w != size else pb


class TrayButton(Gtk.Button):
	"""The focusable button for one icon."""

	def __init__(self, area):
		super().__init__()
		self.area = area
		self.set_relief(Gtk.ReliefStyle.NONE)
		self.connect("clicked", lambda *_: self.activate_icon())
		self.connect("popup-menu", lambda *_: self.menu() or True)
		self.connect("button-press-event", self.on_press)

	def on_press(self, _w, event):
		if event.button == 3:
			self.menu()
			return True
		if event.button == 2:
			self.secondary()
			return True
		return False

	def center(self):
		win = self.get_window()
		if win is None:
			return 0, 0
		_ok, x, y = win.get_origin()
		alloc = self.get_allocation()
		return x + alloc.x + alloc.width // 2, y + alloc.y + alloc.height // 2

	def activate_icon(self):
		pass

	def secondary(self):
		pass

	def menu(self):
		pass


class SniButton(TrayButton):
	def __init__(self, area, bus_name, path):
		super().__init__(area)
		self.bus_name = bus_name
		self.path = path
		self.props_cache = {}
		self.image = Gtk.Image()
		self.add(self.image)
		self.proxy = None
		self.dbus_menu = None
		Gio.DBusProxy.new(area.bus, Gio.DBusProxyFlags.NONE, None, bus_name, path, ITEM_IFACE, None, self.on_proxy)

	def on_proxy(self, _src, res):
		try:
			self.proxy = Gio.DBusProxy.new_finish(res)
		except GLib.Error as e:
			log.warning("Notification icon %s: %s", self.bus_name, e.message)
			self.area.remove_item(self)
			return
		self.proxy.connect("g-signal", lambda *_: self.refresh())
		self.refresh()

	def refresh(self):
		self.area.bus.call(
			self.bus_name, self.path, "org.freedesktop.DBus.Properties", "GetAll", GLib.Variant("(s)", (ITEM_IFACE,)),
			GLib.VariantType("(a{sv})"), Gio.DBusCallFlags.NONE, 3000, None, self.on_props,
		)

	def on_props(self, bus, res):
		try:
			props = bus.call_finish(res).unpack()[0]
		except GLib.Error as e:
			log.warning("Notification icon %s: %s", self.bus_name, e.message)
			return
		log.debug("Notification icon %s: %s", self.bus_name, props)
		self.props_cache = props
		tooltip = props.get("ToolTip")
		tip_title = tooltip[2] if tooltip and len(tooltip) > 2 else ""
		tip_text = tooltip[3] if tooltip and len(tooltip) > 3 else ""
		name = props.get("Title") or tip_title or props.get("Id") or "Notification icon"
		ui.acc(self, name=name, description=tip_text if tip_text and tip_text != name else None)
		self.set_tooltip_text(" - ".join(t for t in (name, tip_text) if t))
		size = self.area.icon_size
		icon_name = props.get("IconName") or ""
		pixbuf = None
		theme_path = props.get("IconThemePath")
		if theme_path:
			Gtk.IconTheme.get_default().append_search_path(theme_path)
		if icon_name and Gtk.IconTheme.get_default().has_icon(icon_name):
			self.image.set_from_icon_name(icon_name, Gtk.IconSize.LARGE_TOOLBAR)
		elif icon_name.startswith("/"):
			try:
				pixbuf = GdkPixbuf.Pixbuf.new_from_file_at_size(icon_name, size, size)
			except GLib.Error:
				pixbuf = None
		if pixbuf is None and not (icon_name and Gtk.IconTheme.get_default().has_icon(icon_name)):
			pixbuf = pixbuf_from_pixmaps(props.get("IconPixmap"), size)
		if pixbuf is not None:
			self.image.set_from_pixbuf(pixbuf)
		elif not icon_name:
			self.image.set_from_icon_name("image-missing", Gtk.IconSize.LARGE_TOOLBAR)
		# Windows hides icons that have nothing to show (Passive).
		self.set_visible(props.get("Status", "Active") != "Passive")
		self.area.changed()

	def call(self, method, *args):
		x, y = self.center()
		sig = "(ii)" if method != "Scroll" else "(is)"
		self.area.bus.call(self.bus_name, self.path, ITEM_IFACE, method, GLib.Variant(sig, (x, y)), None,
						   Gio.DBusCallFlags.NONE, 3000, None, None)

	def activate_icon(self):
		if self.props_cache.get("ItemIsMenu"):
			self.menu()
		else:
			self.call("Activate")

	def secondary(self):
		self.call("SecondaryActivate")

	def menu(self):
		menu_path = self.props_cache.get("Menu")
		if menu_path and DbusmenuGtk3 is not None:
			if self.dbus_menu is None:
				self.dbus_menu = DbusmenuGtk3.Menu.new(self.bus_name, menu_path)
				self.dbus_menu.attach_to_widget(self, None)
			# The menu fills from D-Bus: shown once it has items.
			GLib.timeout_add(150, self.popup_menu)
		else:
			self.call("ContextMenu")

	def popup_menu(self):
		if self.dbus_menu is None:
			return False
		self.dbus_menu.show_all()
		self.dbus_menu.popup_at_widget(self, Gdk.Gravity.NORTH_WEST, Gdk.Gravity.SOUTH_WEST, None)
		self.dbus_menu.select_first(False)
		return False


class XEmbedButton(TrayButton):
	"""An X system tray icon in a Gtk.Socket. Keys click it through XTEST at its middle."""

	def __init__(self, area, xid, title):
		super().__init__(area)
		self.xid = xid
		self.socket = Gtk.Socket()
		size = area.icon_size
		self.socket.set_size_request(size, size)
		self.add(self.socket)
		self.socket.connect("plug-removed", lambda *_: (area.remove_item(self), False)[1])
		ui.acc(self, name=title or "Notification icon")
		self.set_tooltip_text(title or None)

	def embed(self):
		self.socket.add_id(self.xid)

	def click(self, button):
		x, y = self.center()
		self.area.shell.wm.click_at(x, y, button)

	def activate_icon(self):
		self.click(1)

	def secondary(self):
		self.click(2)

	def menu(self):
		self.click(3)


class TrayIcons:
	def __init__(self, shell, container):
		self.shell = shell
		self.container = container
		self.icon_size = shell.scale(22)
		self.items = {}
		self.bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
		self.node = Gio.DBusNodeInfo.new_for_xml(WATCHER_XML)
		self.registration = None
		self.watch_ids = {}
		self.own_id = Gio.bus_own_name_on_connection(
			self.bus, WATCHER, Gio.BusNameOwnerFlags.NONE, self.on_name_acquired, self.on_name_lost
		)
		self.watcher_is_ours = False

	# --- StatusNotifierWatcher ----------------------------------------------------------------

	def on_name_acquired(self, bus, name):
		self.watcher_is_ours = True
		try:
			self.registration = bus.register_object(
				"/StatusNotifierWatcher", self.node.interfaces[0], self.on_call, self.on_get_property, None
			)
		except GLib.Error as e:
			log.warning("StatusNotifierWatcher: %s", e.message)
			return
		bus.emit_signal(None, "/StatusNotifierWatcher", WATCHER, "StatusNotifierHostRegistered", None)

	def on_name_lost(self, bus, name):
		if self.watcher_is_ours:
			return
		# Another watcher has the name: be its host and show what it knows.
		log.info("Another StatusNotifierWatcher runs: its items are shown")
		bus.call(WATCHER, "/StatusNotifierWatcher", WATCHER, "RegisterStatusNotifierHost",
				 GLib.Variant("(s)", (f"org.kde.StatusNotifierHost-{GLib.get_prgname()}",)), None,
				 Gio.DBusCallFlags.NONE, 3000, None, None)
		bus.signal_subscribe(WATCHER, WATCHER, None, "/StatusNotifierWatcher", None, Gio.DBusSignalFlags.NONE,
							 self.on_foreign_signal)
		bus.call(WATCHER, "/StatusNotifierWatcher", "org.freedesktop.DBus.Properties", "Get",
				 GLib.Variant("(ss)", (WATCHER, "RegisteredStatusNotifierItems")), None, Gio.DBusCallFlags.NONE,
				 3000, None, self.on_foreign_items)

	def on_foreign_items(self, bus, res):
		try:
			items = bus.call_finish(res).unpack()[0]
		except GLib.Error:
			return
		for service in items:
			self.add_service(service, None)

	def on_foreign_signal(self, bus, sender, path, iface, signal, params):
		service = params.unpack()[0] if params and len(params) else None
		if signal == "StatusNotifierItemRegistered" and service:
			self.add_service(service, None)
		elif signal == "StatusNotifierItemUnregistered" and service:
			self.remove_service(service)

	def on_call(self, bus, sender, path, iface, method, params, invocation):
		if method == "RegisterStatusNotifierItem":
			self.add_service(params.unpack()[0], sender)
			invocation.return_value(None)
		elif method == "RegisterStatusNotifierHost":
			invocation.return_value(None)
		else:
			invocation.return_dbus_error("org.freedesktop.DBus.Error.UnknownMethod", method)

	def on_get_property(self, bus, sender, path, iface, prop):
		if prop == "RegisteredStatusNotifierItems":
			return GLib.Variant("as", list(self.items.keys()))
		if prop == "IsStatusNotifierHostRegistered":
			return GLib.Variant("b", True)
		if prop == "ProtocolVersion":
			return GLib.Variant("i", 0)
		return None

	def add_service(self, service, sender):
		"""service: a bus name, a bus name with a path ("name/path"), or a path (from sender)."""
		if service.startswith("/"):
			bus_name, path = sender, service
		elif "/" in service:
			bus_name, path = service.split("/", 1)
			path = "/" + path
		else:
			bus_name, path = service, "/StatusNotifierItem"
		key = f"{bus_name}{path}"
		if not bus_name or key in self.items:
			return
		button = SniButton(self, bus_name, path)
		self.items[key] = button
		self.container.add_tray(button)
		self.watch_ids[key] = Gio.bus_watch_name_on_connection(
			self.bus, bus_name, Gio.BusNameWatcherFlags.NONE, None, lambda *_a, k=key: self.remove_service(k)
		)
		if self.watcher_is_ours:
			self.bus.emit_signal(None, "/StatusNotifierWatcher", WATCHER, "StatusNotifierItemRegistered",
								 GLib.Variant("(s)", (key,)))

	def remove_service(self, key):
		button = self.items.pop(key, None)
		if key in self.watch_ids:
			Gio.bus_unwatch_name(self.watch_ids.pop(key))
		if button is not None:
			button.destroy()
			if self.watcher_is_ours:
				self.bus.emit_signal(None, "/StatusNotifierWatcher", WATCHER, "StatusNotifierItemUnregistered",
									 GLib.Variant("(s)", (key,)))
			self.changed()

	def remove_item(self, button):
		for key, b in list(self.items.items()):
			if b is button:
				self.remove_service(key)
				return
		button.destroy()
		self.changed()

	# --- X system tray --------------------------------------------------------------------------

	def dock(self, xid, title):
		key = f"xembed:{xid}"
		if key in self.items:
			return
		title = self.program_name(title)
		button = XEmbedButton(self, xid, title)
		self.items[key] = button
		self.container.add_tray(button)
		button.embed()
		self.changed()

	@staticmethod
	def program_name(title):
		"""An icon without a title is named after its program: WM_CLASS such as "linda.py" gives the
		name of the program's desktop entry ("Linda")."""
		if title and "." not in title and not title.islower():
			return title
		stem = (title or "").rsplit(".py", 1)[0]
		app = apps.app_for_class((stem, stem.capitalize())) if stem else None
		if app is not None:
			return app.get_display_name()
		return title or "Notification icon"

	def retitle(self, xid, title):
		button = self.items.get(f"xembed:{xid}")
		if button is not None and title:
			ui.acc(button, name=title)
			button.set_tooltip_text(title)

	def changed(self):
		self.shell.taskbar.win.queue_resize()
