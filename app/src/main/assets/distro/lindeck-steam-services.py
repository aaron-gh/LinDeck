#!/usr/bin/python3
"""D-Bus services SteamOS has, for Valve's Steam client (lindeck-steam):

- org.freedesktop.NetworkManager on the system bus, unless the system has one: a wired connection
  that is up. Steam's interface shows itself offline without NetworkManager. Modelled on DroidDeck's
  droiddeck-netmanager (GPL-3.0).
- com.steampowered.SteamOSManager1 on the session bus with ScreenReader1 and ScreenReader0, as
  SteamOS's steamos-manager has them: Steam's screen reader settings and its controller actions,
  passed to Orca through Orca's remote-control D-Bus interface (Orca 49 and 50:
  org.gnome.Orca.Service; Orca 51 and later: org.gnome.Orca1.Service). Orca starts when Steam's
  screen reader is turned on and LinDeck's screen reader isn't running.
"""
import json
import os
import shutil
import subprocess
import sys

from gi.repository import Gio, GLib

V = GLib.Variant

NM_XML = """
<node>
  <interface name="org.freedesktop.NetworkManager">
    <method name="GetDevices"><arg type="ao" direction="out"/></method>
    <method name="GetAllDevices"><arg type="ao" direction="out"/></method>
    <method name="GetPermissions"><arg type="a{ss}" direction="out"/></method>
    <method name="CheckConnectivity"><arg type="u" direction="out"/></method>
    <signal name="StateChanged"><arg type="u"/></signal>
    <property name="Devices" type="ao" access="read"/>
    <property name="AllDevices" type="ao" access="read"/>
    <property name="ActiveConnections" type="ao" access="read"/>
    <property name="PrimaryConnection" type="o" access="read"/>
    <property name="PrimaryConnectionType" type="s" access="read"/>
    <property name="ActivatingConnection" type="o" access="read"/>
    <property name="NetworkingEnabled" type="b" access="read"/>
    <property name="WirelessEnabled" type="b" access="read"/>
    <property name="WirelessHardwareEnabled" type="b" access="read"/>
    <property name="WwanEnabled" type="b" access="read"/>
    <property name="WwanHardwareEnabled" type="b" access="read"/>
    <property name="Startup" type="b" access="read"/>
    <property name="Version" type="s" access="read"/>
    <property name="State" type="u" access="read"/>
    <property name="Connectivity" type="u" access="read"/>
    <property name="ConnectivityCheckAvailable" type="b" access="read"/>
    <property name="ConnectivityCheckEnabled" type="b" access="read"/>
    <property name="Metered" type="u" access="read"/>
  </interface>
  <interface name="org.freedesktop.NetworkManager.Device">
    <signal name="StateChanged"><arg type="u"/><arg type="u"/><arg type="u"/></signal>
    <property name="Interface" type="s" access="read"/>
    <property name="IpInterface" type="s" access="read"/>
    <property name="Driver" type="s" access="read"/>
    <property name="DeviceType" type="u" access="read"/>
    <property name="State" type="u" access="read"/>
    <property name="StateReason" type="(uu)" access="read"/>
    <property name="ActiveConnection" type="o" access="read"/>
    <property name="Ip4Config" type="o" access="read"/>
    <property name="Ip6Config" type="o" access="read"/>
    <property name="Dhcp4Config" type="o" access="read"/>
    <property name="Dhcp6Config" type="o" access="read"/>
    <property name="AvailableConnections" type="ao" access="read"/>
    <property name="Managed" type="b" access="read"/>
    <property name="Autoconnect" type="b" access="read"/>
    <property name="Real" type="b" access="read"/>
    <property name="Capabilities" type="u" access="read"/>
    <property name="Mtu" type="u" access="read"/>
    <property name="HwAddress" type="s" access="read"/>
    <property name="Metered" type="u" access="read"/>
  </interface>
  <interface name="org.freedesktop.NetworkManager.Device.Wired">
    <property name="HwAddress" type="s" access="read"/>
    <property name="PermHwAddress" type="s" access="read"/>
    <property name="Speed" type="u" access="read"/>
    <property name="Carrier" type="b" access="read"/>
  </interface>
  <interface name="org.freedesktop.NetworkManager.Connection.Active">
    <property name="Connection" type="o" access="read"/>
    <property name="SpecificObject" type="o" access="read"/>
    <property name="Id" type="s" access="read"/>
    <property name="Uuid" type="s" access="read"/>
    <property name="Type" type="s" access="read"/>
    <property name="Devices" type="ao" access="read"/>
    <property name="State" type="u" access="read"/>
    <property name="StateFlags" type="u" access="read"/>
    <property name="Default" type="b" access="read"/>
    <property name="Default6" type="b" access="read"/>
    <property name="Ip4Config" type="o" access="read"/>
    <property name="Ip6Config" type="o" access="read"/>
    <property name="Dhcp4Config" type="o" access="read"/>
    <property name="Dhcp6Config" type="o" access="read"/>
    <property name="Vpn" type="b" access="read"/>
    <property name="Master" type="o" access="read"/>
  </interface>
  <interface name="org.freedesktop.NetworkManager.Settings">
    <method name="ListConnections"><arg type="ao" direction="out"/></method>
    <property name="Connections" type="ao" access="read"/>
    <property name="Hostname" type="s" access="read"/>
    <property name="CanModify" type="b" access="read"/>
  </interface>
  <interface name="org.freedesktop.NetworkManager.Settings.Connection">
    <method name="GetSettings"><arg type="a{sa{sv}}" direction="out"/></method>
    <property name="Unsaved" type="b" access="read"/>
    <property name="Flags" type="u" access="read"/>
    <property name="Filename" type="s" access="read"/>
  </interface>
  <interface name="org.freedesktop.DBus.ObjectManager">
    <method name="GetManagedObjects"><arg type="a{oa{sa{sv}}}" direction="out"/></method>
    <signal name="InterfacesAdded"><arg type="o"/><arg type="a{sa{sv}}"/></signal>
    <signal name="InterfacesRemoved"><arg type="o"/><arg type="as"/></signal>
  </interface>
</node>
"""

SM_XML = """
<node>
  <interface name="com.steampowered.SteamOSManager1.ScreenReader1">
    <property name="Enabled" type="b" access="readwrite"/>
    <property name="Rate" type="d" access="readwrite"/>
    <property name="Pitch" type="d" access="readwrite"/>
    <property name="Volume" type="d" access="readwrite"/>
    <property name="Mode" type="s" access="readwrite"/>
    <property name="VoiceLocales" type="as" access="read"/>
    <property name="VoiceLocale" type="s" access="readwrite"/>
    <property name="Voice" type="s" access="readwrite"/>
    <method name="GetVoices"><arg type="as" direction="out"/></method>
    <method name="GetVoicesForLocale"><arg type="s" direction="in"/><arg type="as" direction="out"/></method>
    <method name="TriggerAction"><arg type="s" direction="in"/><arg type="t" direction="in"/></method>
  </interface>
  <interface name="com.steampowered.SteamOSManager1.ScreenReader0">
    <property name="Enabled" type="b" access="readwrite"/>
    <property name="Rate" type="d" access="readwrite"/>
    <property name="Pitch" type="d" access="readwrite"/>
    <property name="Volume" type="d" access="readwrite"/>
    <property name="Mode" type="u" access="readwrite"/>
    <property name="Voice" type="s" access="readwrite"/>
    <property name="VoiceLocales" type="as" access="read"/>
    <property name="VoicesForLocale" type="a{sas}" access="read"/>
    <method name="TriggerAction"><arg type="u" direction="in"/><arg type="t" direction="in"/></method>
  </interface>
  <interface name="org.freedesktop.DBus.ObjectManager">
    <method name="GetManagedObjects"><arg type="a{oa{sa{sv}}}" direction="out"/></method>
    <signal name="InterfacesAdded"><arg type="o"/><arg type="a{sa{sv}}"/></signal>
    <signal name="InterfacesRemoved"><arg type="o"/><arg type="as"/></signal>
  </interface>
</node>
"""

NM = "/org/freedesktop/NetworkManager"
DEVICE = NM + "/Devices/1"
ACTIVE = NM + "/ActiveConnection/1"
SETTINGS = NM + "/Settings"
CONNECTION = SETTINGS + "/1"
UUID = "6b4c1c2e-0f4f-4c55-9c8d-6c696e64656b"


def nm_properties(path, interface):
	short = interface.rsplit(".", 1)[1] if interface != "org.freedesktop.NetworkManager" else "Manager"
	if path == NM and short == "Manager":
		return {
			"Devices": V("ao", [DEVICE]), "AllDevices": V("ao", [DEVICE]), "ActiveConnections": V("ao", [ACTIVE]),
			"PrimaryConnection": V("o", ACTIVE), "PrimaryConnectionType": V("s", "802-3-ethernet"),
			"ActivatingConnection": V("o", "/"), "NetworkingEnabled": V("b", True), "WirelessEnabled": V("b", False),
			"WirelessHardwareEnabled": V("b", False), "WwanEnabled": V("b", False), "WwanHardwareEnabled": V("b", False),
			"Startup": V("b", False), "Version": V("s", "1.46.0"), "State": V("u", 70), "Connectivity": V("u", 4),
			"ConnectivityCheckAvailable": V("b", False), "ConnectivityCheckEnabled": V("b", False), "Metered": V("u", 0),
		}
	if path == DEVICE and short == "Device":
		return {
			"Interface": V("s", "eth0"), "IpInterface": V("s", "eth0"), "Driver": V("s", "android"),
			"DeviceType": V("u", 1), "State": V("u", 100), "StateReason": V("(uu)", (100, 0)),
			"ActiveConnection": V("o", ACTIVE), "Ip4Config": V("o", "/"), "Ip6Config": V("o", "/"),
			"Dhcp4Config": V("o", "/"), "Dhcp6Config": V("o", "/"), "AvailableConnections": V("ao", [CONNECTION]),
			"Managed": V("b", True), "Autoconnect": V("b", True), "Real": V("b", True), "Capabilities": V("u", 1),
			"Mtu": V("u", 1500), "HwAddress": V("s", "02:00:00:00:00:01"), "Metered": V("u", 0),
		}
	if path == DEVICE and short == "Wired":
		return {"HwAddress": V("s", "02:00:00:00:00:01"), "PermHwAddress": V("s", "02:00:00:00:00:01"),
			"Speed": V("u", 1000), "Carrier": V("b", True)}
	if path == ACTIVE and short == "Active":
		return {
			"Connection": V("o", CONNECTION), "SpecificObject": V("o", "/"), "Id": V("s", "Android"),
			"Uuid": V("s", UUID), "Type": V("s", "802-3-ethernet"), "Devices": V("ao", [DEVICE]), "State": V("u", 2),
			"StateFlags": V("u", 0), "Default": V("b", True), "Default6": V("b", False), "Ip4Config": V("o", "/"),
			"Ip6Config": V("o", "/"), "Dhcp4Config": V("o", "/"), "Dhcp6Config": V("o", "/"), "Vpn": V("b", False),
			"Master": V("o", "/"),
		}
	if path == SETTINGS and short == "Settings":
		return {"Connections": V("ao", [CONNECTION]), "Hostname": V("s", "lindeck"), "CanModify": V("b", False)}
	if path == CONNECTION and short == "Connection":
		return {"Unsaved": V("b", False), "Flags": V("u", 0), "Filename": V("s", "")}
	return {}


NM_OBJECTS = {
	NM: ["org.freedesktop.NetworkManager"],
	DEVICE: ["org.freedesktop.NetworkManager.Device", "org.freedesktop.NetworkManager.Device.Wired"],
	ACTIVE: ["org.freedesktop.NetworkManager.Connection.Active"],
	SETTINGS: ["org.freedesktop.NetworkManager.Settings"],
	CONNECTION: ["org.freedesktop.NetworkManager.Settings.Connection"],
}


def managed_objects():
	return V("(a{oa{sa{sv}}})", ({p: {i: nm_properties(p, i) for i in ifaces} for p, ifaces in NM_OBJECTS.items()},))


def nm_call(conn, sender, path, interface, method, args, inv):
	if method in ("GetDevices", "GetAllDevices"):
		inv.return_value(V("(ao)", ([DEVICE],)))
	elif method == "GetPermissions":
		inv.return_value(V("(a{ss})", ({},)))
	elif method == "CheckConnectivity":
		inv.return_value(V("(u)", (4,)))
	elif method == "ListConnections":
		inv.return_value(V("(ao)", ([CONNECTION],)))
	elif method == "GetSettings":
		inv.return_value(V("(a{sa{sv}})", ({"connection": {"id": V("s", "Android"), "uuid": V("s", UUID),
			"type": V("s", "802-3-ethernet"), "interface-name": V("s", "eth0")}},)))
	elif method == "GetManagedObjects":
		inv.return_value(managed_objects())
	else:
		inv.return_dbus_error("org.freedesktop.NetworkManager.NotSupported", method)


def nm_get(conn, sender, path, interface, name):
	return nm_properties(path, interface).get(name)


def start_network_manager(info):
	try:
		bus = Gio.bus_get_sync(Gio.BusType.SYSTEM, None)
	except GLib.Error as e:
		print(f"lindeck-steam-services: no system bus: {e.message}", file=sys.stderr)
		return None
	owner = bus.call_sync("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus", "NameHasOwner",
		V("(s)", ("org.freedesktop.NetworkManager",)), None, Gio.DBusCallFlags.NONE, -1, None).unpack()[0]
	if owner:
		return bus
	for path, ifaces in NM_OBJECTS.items():
		for i in ifaces:
			bus.register_object(path, info.lookup_interface(i), nm_call, nm_get, None)
	for path in ("/org/freedesktop", NM):
		bus.register_object(path, info.lookup_interface("org.freedesktop.DBus.ObjectManager"), nm_call, nm_get, None)
	Gio.bus_own_name_on_connection(bus, "org.freedesktop.NetworkManager", Gio.BusNameOwnerFlags.NONE, None, None)
	return bus


# ---- SteamOS's screen reader ----

SM_PATH = "/com/steampowered/SteamOSManager1"
SR1 = "com.steampowered.SteamOSManager1.ScreenReader1"
SR0 = "com.steampowered.SteamOSManager1.ScreenReader0"
STATE = os.path.join(os.environ.get("XDG_CONFIG_HOME", os.path.expanduser("~/.config")), "lindeck", "steam-screen-reader.json")
ACTIONS = ["stop_talking", "read_next_word", "read_previous_word", "read_next_item", "read_previous_item",
	"move_to_next_landmark", "move_to_previous_landmark", "move_to_next_heading", "move_to_previous_heading",
	"toggle_mode"]
# Orca 51 and later (module, method); Orca 49 and 50 use the same names through ExecuteCommand, with
# SpeechAndVerbosityManager and FocusManager in Orca 49.
ORCA_COMMANDS = {
	"stop_talking": ("SpeechManager", "InterruptSpeech"),
	"read_next_word": ("CaretNavigator", "NextWord"),
	"read_previous_word": ("CaretNavigator", "PreviousWord"),
	"read_next_item": ("CaretNavigator", "NextLine"),
	"read_previous_item": ("CaretNavigator", "PreviousLine"),
	"move_to_next_landmark": ("StructuralNavigator", "NextLandmark"),
	"move_to_previous_landmark": ("StructuralNavigator", "PreviousLandmark"),
	"move_to_next_heading": ("StructuralNavigator", "NextHeading"),
	"move_to_previous_heading": ("StructuralNavigator", "PreviousHeading"),
	"toggle_mode": ("DocumentPresenter", "TogglePresentationMode"),
}
OLD_MODULES = {"SpeechManager": ["SpeechAndVerbosityManager", "SpeechManager"],
	"DocumentPresenter": ["DocumentPresenter", "FocusManager"]}


class ScreenReader:
	def __init__(self, bus, info):
		self.bus = bus
		self.state = {"Enabled": bool(os.environ.get("LINDECK_SCREEN_READER")), "Rate": 50.0, "Pitch": 5.0,
			"Volume": 10.0, "Mode": "browse", "VoiceLocale": "", "Voice": ""}
		try:
			with open(STATE) as f:
				self.state.update(json.load(f))
		except (OSError, ValueError):
			pass
		self.orca = None
		for name in (SR1, SR0):
			bus.register_object(SM_PATH, info.lookup_interface(name), self.call, self.get, self.set)
		bus.register_object("/", info.lookup_interface("org.freedesktop.DBus.ObjectManager"), self.call, self.get, None)
		Gio.bus_own_name_on_connection(bus, "com.steampowered.SteamOSManager1", Gio.BusNameOwnerFlags.NONE, None, None)
		if self.state["Enabled"]:
			self.ensure_reader()

	def save(self):
		os.makedirs(os.path.dirname(STATE), exist_ok=True)
		with open(STATE + ".tmp", "w") as f:
			json.dump(self.state, f)
		os.replace(STATE + ".tmp", STATE)

	def voices(self):
		"""Speech Dispatcher's voices: {language: [names]}."""
		try:
			import speechd
			client = speechd.SSIPClient("lindeck-steam")
			try:
				out = {}
				for name, language, _variant in client.list_synthesis_voices():
					out.setdefault(language or "en", []).append(name)
				return out
			finally:
				client.close()
		except Exception:
			return {"en": ["default"]}

	def properties(self, interface):
		s = self.state
		common = {"Enabled": V("b", s["Enabled"]), "Rate": V("d", s["Rate"]), "Pitch": V("d", s["Pitch"]),
			"Volume": V("d", s["Volume"]), "Voice": V("s", s["Voice"])}
		voices = self.voices()
		if interface == SR1:
			return {**common, "Mode": V("s", s["Mode"]), "VoiceLocales": V("as", sorted(voices)),
				"VoiceLocale": V("s", s["VoiceLocale"] or next(iter(sorted(voices)), "en"))}
		return {**common, "Mode": V("u", 1 if s["Mode"] == "focus" else 0), "VoiceLocales": V("as", sorted(voices)),
			"VoicesForLocale": V("a{sas}", voices)}

	def get(self, conn, sender, path, interface, name):
		return self.properties(interface).get(name)

	def set(self, conn, sender, path, interface, name, value):
		v = value.unpack()
		ranges = {"Rate": (0, 100), "Pitch": (0, 10), "Volume": (0, 10)}
		if name in ranges and not ranges[name][0] <= v <= ranges[name][1]:
			return False
		if name == "Mode":
			v = ("focus" if v == 1 else "browse") if isinstance(v, int) else str(v).lower()
			if v not in ("browse", "focus"):
				return False
		self.state[name] = v
		self.save()
		if name == "Enabled":
			if v:
				self.ensure_reader()
			else:
				self.stop_reader()
		elif name in ("Rate", "Pitch", "Volume", "Voice"):
			self.apply_speech(name, v)
		elif name == "Mode":
			self.orca_command("DocumentPresenter", "EnableStickyFocusMode" if v == "focus" else "EnableStickyBrowseMode")
		for iface in (SR1, SR0):
			conn.emit_signal(None, SM_PATH, "org.freedesktop.DBus.Properties", "PropertiesChanged",
				V("(sa{sv}as)", (iface, {name: self.properties(iface)[name]}, [])))
		return True

	def call(self, conn, sender, path, interface, method, args, inv):
		if method == "GetManagedObjects":
			inv.return_value(V("(a{oa{sa{sv}}})", ({SM_PATH: {SR1: self.properties(SR1), SR0: self.properties(SR0)}},)))
		elif method == "GetVoices":
			inv.return_value(V("(as)", (sorted({n for names in self.voices().values() for n in names}),)))
		elif method == "GetVoicesForLocale":
			inv.return_value(V("(as)", (self.voices().get(args.unpack()[0], []),)))
		elif method == "TriggerAction":
			action = args.unpack()[0]
			if isinstance(action, int):
				action = ACTIONS[action] if 0 <= action < len(ACTIONS) else ""
			action = action.lower()
			if action not in ORCA_COMMANDS:
				inv.return_dbus_error("org.freedesktop.DBus.Error.InvalidArgs", f"Unknown action {action}")
				return
			self.orca_command(*ORCA_COMMANDS[action])
			inv.return_value(None)
		else:
			inv.return_dbus_error("org.freedesktop.DBus.Error.UnknownMethod", method)

	# Orca

	def reader_running(self):
		out = subprocess.run(["ps", "-A", "-o", "args="], capture_output=True, text=True).stdout
		return any(("orca" in line.split()[0:2] or "/orca" in line or "linda" in line) for line in out.splitlines() if line)

	def ensure_reader(self):
		"""Starts Orca if no screen reader (LinDeck's LINDA or Orca) runs."""
		if self.reader_running() or not shutil.which("orca"):
			return
		self.orca = subprocess.Popen(["orca", "--replace"], stdin=subprocess.DEVNULL)

	def stop_reader(self):
		if self.orca and self.orca.poll() is None:
			self.orca.terminate()
		self.orca = None

	def orca_call(self, name, path, interface, method, args, reply="(b)"):
		return self.bus.call_sync(name, path, interface, method, args, GLib.VariantType(reply),
			Gio.DBusCallFlags.NO_AUTO_START, 2000, None)

	def orca_command(self, module, command):
		# Orca 51 and later: a method per command, with notify_user.
		try:
			self.orca_call("org.gnome.Orca1.Service", f"/org/gnome/Orca1/Service/{module}", f"org.gnome.Orca1.{module}",
				command, V("(b)", (True,)))
			return
		except GLib.Error:
			pass
		# Orca 49 and 50: ExecuteCommand on the module's object.
		for name in OLD_MODULES.get(module, [module]):
			try:
				self.orca_call("org.gnome.Orca.Service", f"/org/gnome/Orca/Service/{name}", "org.gnome.Orca.Module",
					"ExecuteCommand", V("(sb)", (command, True)))
				return
			except GLib.Error:
				continue

	def apply_speech(self, name, value):
		prop = {"Rate": ("Rate", V("u", int(value))), "Pitch": ("Pitch", V("d", float(value))),
			"Volume": ("Volume", V("d", float(value))), "Voice": ("CurrentVoice", V("s", str(value)))}[name]
		try:
			self.bus.call_sync("org.gnome.Orca1.Service", "/org/gnome/Orca1/Service/SpeechManager",
				"org.freedesktop.DBus.Properties", "Set", V("(ssv)", ("org.gnome.Orca1.SpeechManager", *prop)), None,
				Gio.DBusCallFlags.NO_AUTO_START, 2000, None)
		except GLib.Error:
			pass


def main():
	nm_info = Gio.DBusNodeInfo.new_for_xml(NM_XML)
	sm_info = Gio.DBusNodeInfo.new_for_xml(SM_XML)
	system = start_network_manager(nm_info)
	session = Gio.bus_get_sync(Gio.BusType.SESSION, None)
	reader = ScreenReader(session, sm_info)
	loop = GLib.MainLoop()
	# Ends with the launcher (stdin is its pipe) or on SIGTERM.
	GLib.unix_signal_add(GLib.PRIORITY_DEFAULT, 15, lambda: (reader.stop_reader(), loop.quit()))
	loop.run()
	return 0 if system or session else 1


if __name__ == "__main__":
	sys.exit(main())
