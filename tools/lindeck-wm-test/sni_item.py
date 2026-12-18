"""A StatusNotifierItem for the tests: Title "Test Item"; Activate and ContextMenu write to argv[1]."""
import os
import sys

from gi.repository import Gio, GLib

OUT = sys.argv[1]
XML = """<node><interface name="org.kde.StatusNotifierItem">
<method name="Activate"><arg type="i" direction="in"/><arg type="i" direction="in"/></method>
<method name="SecondaryActivate"><arg type="i" direction="in"/><arg type="i" direction="in"/></method>
<method name="ContextMenu"><arg type="i" direction="in"/><arg type="i" direction="in"/></method>
<property name="Id" type="s" access="read"/><property name="Title" type="s" access="read"/>
<property name="Status" type="s" access="read"/><property name="IconName" type="s" access="read"/>
<property name="ItemIsMenu" type="b" access="read"/>
</interface></node>"""
bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
node = Gio.DBusNodeInfo.new_for_xml(XML)


def call(bus, sender, path, iface, method, params, inv):
	with open(OUT, "a") as f:
		f.write(method + "\n")
	inv.return_value(None)


def prop(bus, sender, path, iface, name):
	return {"Id": GLib.Variant("s", "test-item"), "Title": GLib.Variant("s", "Test Item"),
			"Status": GLib.Variant("s", "Active"), "IconName": GLib.Variant("s", "dialog-information"),
			"ItemIsMenu": GLib.Variant("b", False)}.get(name)


bus.register_object("/StatusNotifierItem", node.interfaces[0], call, prop, None)
name = f"org.kde.StatusNotifierItem-{os.getpid()}-1"


def acquired(bus, n):
	bus.call_sync("org.kde.StatusNotifierWatcher", "/StatusNotifierWatcher", "org.kde.StatusNotifierWatcher",
				  "RegisterStatusNotifierItem", GLib.Variant("(s)", (n,)), None, Gio.DBusCallFlags.NONE, 3000, None)


Gio.bus_own_name_on_connection(bus, name, Gio.BusNameOwnerFlags.NONE, acquired, None)
GLib.MainLoop().run()
