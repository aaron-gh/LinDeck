#!/usr/bin/python3
"""A minimal systemd-logind for Wayland desktops in proot installations (no systemd): the name
org.freedesktop.login1 on the session's system bus (desktops.sh: lindeck_system_bus), with one seat
(seat0) and one session (1) of the session's user, always active.

- TakeDevice opens LinDeck's display (/dev/dri/card0) and input devices (/dev/input/eventN), which
  liblindeck-hid.so emulates in this process too, and passes the descriptor: the compositor (Mutter,
  KWin) uses it as a descriptor of the device.
- The session's files in /run/systemd (sessions/1, users/UID, seats/seat0) are written for
  libsystemd's sd-login functions, which read them.
- Power, sleep and inhibitor calls are answered as on a system where they aren't possible.

Started by desktops.sh before the compositor; exits when the system bus goes.

Options, for the bus of LINDA's key helper, linda-keyd (desktops.sh: lindeck_keyd), which asks
logind which session is in front and polkit whether LINDA may have the keys:
  --polkit    also org.freedesktop.PolicyKit1, allowing linda-keyd's action alone
  --no-files  leave /run/systemd alone (the session's logind writes the files)
"""

import os
import sys
import time

from gi.repository import Gio, GLib

BUS_NAME = "org.freedesktop.login1"
MANAGER = "/org/freedesktop/login1"
SESSION_ID = "1"
SESSION = "/org/freedesktop/login1/session/_31"
SEAT = "/org/freedesktop/login1/seat/seat0"
KEYD_ACTION = "io.github.mudb0y.linda.keyd.capture"
POLKIT_PATH = "/org/freedesktop/PolicyKit1/Authority"
UID = os.getuid()
USER = "/org/freedesktop/login1/user/_%d" % UID
USER_NAME = os.environ.get("USER", "user")
START_US = int(time.time() * 1e6)
START_MONOTONIC_US = int(time.monotonic() * 1e6)

INTERFACES = """
<node>
  <interface name="org.freedesktop.login1.Manager">
    <method name="GetSession"><arg type="s" direction="in"/><arg type="o" direction="out"/></method>
    <method name="GetSessionByPID"><arg type="u" direction="in"/><arg type="o" direction="out"/></method>
    <method name="GetUser"><arg type="u" direction="in"/><arg type="o" direction="out"/></method>
    <method name="GetUserByPID"><arg type="u" direction="in"/><arg type="o" direction="out"/></method>
    <method name="GetSeat"><arg type="s" direction="in"/><arg type="o" direction="out"/></method>
    <method name="ListSessions"><arg type="a(susso)" direction="out"/></method>
    <method name="ListSeats"><arg type="a(so)" direction="out"/></method>
    <method name="ListUsers"><arg type="a(uso)" direction="out"/></method>
    <method name="ListInhibitors"><arg type="a(ssssuu)" direction="out"/></method>
    <method name="Inhibit">
      <arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="s" direction="in"/>
      <arg type="s" direction="in"/><arg type="h" direction="out"/>
    </method>
    <method name="LockSession"><arg type="s" direction="in"/></method>
    <method name="UnlockSession"><arg type="s" direction="in"/></method>
    <method name="LockSessions"/>
    <method name="UnlockSessions"/>
    <method name="ActivateSession"><arg type="s" direction="in"/></method>
    <method name="CanPowerOff"><arg type="s" direction="out"/></method>
    <method name="CanReboot"><arg type="s" direction="out"/></method>
    <method name="CanSuspend"><arg type="s" direction="out"/></method>
    <method name="CanHibernate"><arg type="s" direction="out"/></method>
    <method name="CanHybridSleep"><arg type="s" direction="out"/></method>
    <method name="CanSuspendThenHibernate"><arg type="s" direction="out"/></method>
    <method name="CanRebootToFirmwareSetup"><arg type="s" direction="out"/></method>
    <method name="CanRebootToBootLoaderMenu"><arg type="s" direction="out"/></method>
    <method name="CanRebootToBootLoaderEntry"><arg type="s" direction="out"/></method>
    <signal name="SessionNew"><arg type="s"/><arg type="o"/></signal>
    <signal name="SessionRemoved"><arg type="s"/><arg type="o"/></signal>
    <signal name="PrepareForSleep"><arg type="b"/></signal>
    <signal name="PrepareForShutdown"><arg type="b"/></signal>
    <property name="IdleHint" type="b" access="read"/>
    <property name="IdleSinceHint" type="t" access="read"/>
    <property name="IdleSinceHintMonotonic" type="t" access="read"/>
    <property name="BlockInhibited" type="s" access="read"/>
    <property name="DelayInhibited" type="s" access="read"/>
    <property name="InhibitDelayMaxUSec" type="t" access="read"/>
    <property name="HandleLidSwitch" type="s" access="read"/>
    <property name="PreparingForShutdown" type="b" access="read"/>
    <property name="PreparingForSleep" type="b" access="read"/>
    <property name="Docked" type="b" access="read"/>
    <property name="LidClosed" type="b" access="read"/>
    <property name="OnExternalPower" type="b" access="read"/>
    <property name="NAutoVTs" type="u" access="read"/>
    <property name="KillUserProcesses" type="b" access="read"/>
  </interface>
  <interface name="org.freedesktop.login1.Session">
    <method name="TakeControl"><arg type="b" direction="in"/></method>
    <method name="ReleaseControl"/>
    <method name="TakeDevice">
      <arg type="u" direction="in"/><arg type="u" direction="in"/>
      <arg type="h" direction="out"/><arg type="b" direction="out"/>
    </method>
    <method name="ReleaseDevice"><arg type="u" direction="in"/><arg type="u" direction="in"/></method>
    <method name="PauseDeviceComplete"><arg type="u" direction="in"/><arg type="u" direction="in"/></method>
    <method name="Activate"/>
    <method name="Lock"/>
    <method name="Unlock"/>
    <method name="Terminate"/>
    <method name="SetIdleHint"><arg type="b" direction="in"/></method>
    <method name="SetLockedHint"><arg type="b" direction="in"/></method>
    <method name="SetType"><arg type="s" direction="in"/></method>
    <method name="SetClass"><arg type="s" direction="in"/></method>
    <method name="SetDisplay"><arg type="s" direction="in"/></method>
    <method name="SetTTY"><arg type="h" direction="in"/></method>
    <method name="SetBrightness">
      <arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="u" direction="in"/>
    </method>
    <signal name="PauseDevice"><arg type="u"/><arg type="u"/><arg type="s"/></signal>
    <signal name="ResumeDevice"><arg type="u"/><arg type="u"/><arg type="h"/></signal>
    <signal name="Lock"/>
    <signal name="Unlock"/>
    <property name="Id" type="s" access="read"/>
    <property name="User" type="(uo)" access="read"/>
    <property name="Name" type="s" access="read"/>
    <property name="Timestamp" type="t" access="read"/>
    <property name="TimestampMonotonic" type="t" access="read"/>
    <property name="VTNr" type="u" access="read"/>
    <property name="Seat" type="(so)" access="read"/>
    <property name="TTY" type="s" access="read"/>
    <property name="Display" type="s" access="read"/>
    <property name="Remote" type="b" access="read"/>
    <property name="RemoteHost" type="s" access="read"/>
    <property name="RemoteUser" type="s" access="read"/>
    <property name="Service" type="s" access="read"/>
    <property name="Desktop" type="s" access="read"/>
    <property name="Scope" type="s" access="read"/>
    <property name="Leader" type="u" access="read"/>
    <property name="Audit" type="u" access="read"/>
    <property name="Type" type="s" access="read"/>
    <property name="Class" type="s" access="read"/>
    <property name="Active" type="b" access="read"/>
    <property name="State" type="s" access="read"/>
    <property name="IdleHint" type="b" access="read"/>
    <property name="IdleSinceHint" type="t" access="read"/>
    <property name="IdleSinceHintMonotonic" type="t" access="read"/>
    <property name="LockedHint" type="b" access="read"/>
  </interface>
  <interface name="org.freedesktop.login1.Seat">
    <method name="SwitchTo"><arg type="u" direction="in"/></method>
    <method name="SwitchToNext"/>
    <method name="SwitchToPrevious"/>
    <method name="ActivateSession"><arg type="s" direction="in"/></method>
    <property name="Id" type="s" access="read"/>
    <property name="ActiveSession" type="(so)" access="read"/>
    <property name="CanTTY" type="b" access="read"/>
    <property name="CanGraphical" type="b" access="read"/>
    <property name="Sessions" type="a(so)" access="read"/>
    <property name="IdleHint" type="b" access="read"/>
    <property name="IdleSinceHint" type="t" access="read"/>
    <property name="IdleSinceHintMonotonic" type="t" access="read"/>
  </interface>
  <interface name="org.freedesktop.PolicyKit1.Authority">
    <method name="CheckAuthorization">
      <arg type="(sa{sv})" direction="in"/><arg type="s" direction="in"/><arg type="a{ss}" direction="in"/>
      <arg type="u" direction="in"/><arg type="s" direction="in"/><arg type="(bba{ss})" direction="out"/>
    </method>
    <property name="BackendName" type="s" access="read"/>
    <property name="BackendVersion" type="s" access="read"/>
    <property name="BackendFeatures" type="u" access="read"/>
  </interface>
  <interface name="org.freedesktop.login1.User">
    <method name="Terminate"/>
    <property name="UID" type="u" access="read"/>
    <property name="GID" type="u" access="read"/>
    <property name="Name" type="s" access="read"/>
    <property name="Timestamp" type="t" access="read"/>
    <property name="TimestampMonotonic" type="t" access="read"/>
    <property name="RuntimePath" type="s" access="read"/>
    <property name="Service" type="s" access="read"/>
    <property name="Slice" type="s" access="read"/>
    <property name="Display" type="(so)" access="read"/>
    <property name="State" type="s" access="read"/>
    <property name="Sessions" type="a(so)" access="read"/>
    <property name="IdleHint" type="b" access="read"/>
    <property name="IdleSinceHint" type="t" access="read"/>
    <property name="IdleSinceHintMonotonic" type="t" access="read"/>
    <property name="Linger" type="b" access="read"/>
  </interface>
</node>
"""


class Logind:
	def __init__(self, bus, polkit=False):
		self.bus = bus
		self.devices = {}  # (major, minor): descriptor
		self.idle = False
		self.locked = False
		self.type = os.environ.get("XDG_SESSION_TYPE", "wayland")
		self.session_class = "user"
		info = Gio.DBusNodeInfo.new_for_xml(INTERFACES)
		objects = [(MANAGER, "Manager"), (SESSION, "Session"), (SEAT, "Seat"), (USER, "User")]
		# systemd-logind's names for the caller's own session, user and seat (GNOME Shell 51 asks for
		# session/auto when XDG_SESSION_ID isn't set).
		for kind in ("session", "user", "seat"):
			for alias in ("auto", "self"):
				objects.append(("%s/%s/%s" % (MANAGER, kind, alias), kind.capitalize()))
		for path, name in objects:
			bus.register_object(path, info.lookup_interface("org.freedesktop.login1." + name),
				self.call, self.get, None)
		if polkit:
			bus.register_object(POLKIT_PATH, info.lookup_interface("org.freedesktop.PolicyKit1.Authority"),
				self.call, self.get, None)

	# Properties

	def get(self, bus, sender, path, interface, name):
		value = self.properties(interface.rsplit(".", 1)[1]).get(name)
		return value

	def properties(self, kind):
		v = GLib.Variant
		if kind == "Authority":
			return {"BackendName": v("s", "lindeck"), "BackendVersion": v("s", "1"), "BackendFeatures": v("u", 0)}
		if kind == "Manager":
			return {
				"IdleHint": v("b", self.idle), "IdleSinceHint": v("t", 0), "IdleSinceHintMonotonic": v("t", 0),
				"BlockInhibited": v("s", ""), "DelayInhibited": v("s", ""), "InhibitDelayMaxUSec": v("t", 5000000),
				"HandleLidSwitch": v("s", "ignore"), "PreparingForShutdown": v("b", False),
				"PreparingForSleep": v("b", False), "Docked": v("b", False), "LidClosed": v("b", False),
				"OnExternalPower": v("b", True), "NAutoVTs": v("u", 0), "KillUserProcesses": v("b", False),
			}
		if kind == "Session":
			return {
				"Id": v("s", SESSION_ID), "User": v("(uo)", (UID, USER)), "Name": v("s", USER_NAME),
				"Timestamp": v("t", START_US), "TimestampMonotonic": v("t", START_MONOTONIC_US),
				"VTNr": v("u", 1), "Seat": v("(so)", ("seat0", SEAT)), "TTY": v("s", "tty1"),
				"Display": v("s", ""), "Remote": v("b", False), "RemoteHost": v("s", ""), "RemoteUser": v("s", ""),
				"Service": v("s", "lindeck"), "Desktop": v("s", os.environ.get("XDG_SESSION_DESKTOP", "")),
				"Scope": v("s", "session-1.scope"), "Leader": v("u", os.getppid()), "Audit": v("u", 0),
				"Type": v("s", self.type), "Class": v("s", self.session_class), "Active": v("b", True),
				"State": v("s", "active"), "IdleHint": v("b", self.idle), "IdleSinceHint": v("t", 0),
				"IdleSinceHintMonotonic": v("t", 0), "LockedHint": v("b", self.locked),
			}
		if kind == "Seat":
			return {
				"Id": v("s", "seat0"), "ActiveSession": v("(so)", (SESSION_ID, SESSION)), "CanTTY": v("b", True),
				"CanGraphical": v("b", True), "Sessions": v("a(so)", [(SESSION_ID, SESSION)]),
				"IdleHint": v("b", self.idle), "IdleSinceHint": v("t", 0), "IdleSinceHintMonotonic": v("t", 0),
			}
		return {
			"UID": v("u", UID), "GID": v("u", os.getgid()), "Name": v("s", USER_NAME), "Timestamp": v("t", START_US),
			"TimestampMonotonic": v("t", START_MONOTONIC_US),
			"RuntimePath": v("s", os.environ.get("XDG_RUNTIME_DIR", "/tmp")), "Service": v("s", ""),
			"Slice": v("s", "user-%d.slice" % UID), "Display": v("(so)", (SESSION_ID, SESSION)),
			"State": v("s", "active"), "Sessions": v("a(so)", [(SESSION_ID, SESSION)]),
			"IdleHint": v("b", self.idle), "IdleSinceHint": v("t", 0), "IdleSinceHintMonotonic": v("t", 0),
			"Linger": v("b", False),
		}

	def changed(self, path, interface, names):
		kind = interface.rsplit(".", 1)[1]
		values = self.properties(kind)
		self.bus.emit_signal(None, path, "org.freedesktop.DBus.Properties", "PropertiesChanged",
			GLib.Variant("(sa{sv}as)", (interface, {n: values[n] for n in names}, [])))

	# Methods

	def call(self, bus, sender, path, interface, method, args, invocation):
		try:
			handler = getattr(self, interface.rsplit(".", 1)[1].lower() + "_" + method, None)
			if handler is None:
				invocation.return_value(None)
				return
			handler(args.unpack(), invocation)
		except OSError as e:
			invocation.return_dbus_error("org.freedesktop.DBus.Error.Failed", str(e))

	def manager_GetSession(self, args, inv):
		inv.return_value(GLib.Variant("(o)", (SESSION,)))

	manager_GetSessionByPID = manager_GetSession

	def manager_GetUser(self, args, inv):
		inv.return_value(GLib.Variant("(o)", (USER,)))

	manager_GetUserByPID = manager_GetUser

	def manager_GetSeat(self, args, inv):
		inv.return_value(GLib.Variant("(o)", (SEAT,)))

	def manager_ListSessions(self, args, inv):
		inv.return_value(GLib.Variant("(a(susso))", ([(SESSION_ID, UID, USER_NAME, "seat0", SESSION)],)))

	def manager_ListSeats(self, args, inv):
		inv.return_value(GLib.Variant("(a(so))", ([("seat0", SEAT)],)))

	def manager_ListUsers(self, args, inv):
		inv.return_value(GLib.Variant("(a(uso))", ([(UID, USER_NAME, USER)],)))

	def manager_ListInhibitors(self, args, inv):
		inv.return_value(GLib.Variant("(a(ssssuu))", ([],)))

	def manager_Inhibit(self, args, inv):
		# The inhibitor lasts until the caller closes its end of the pipe; nothing here waits on it.
		read, write = os.pipe2(os.O_CLOEXEC)
		self.pass_fd(inv, "(h)", write, ())
		os.close(read)

	def can(self, args, inv):
		inv.return_value(GLib.Variant("(s)", ("na",)))

	manager_CanPowerOff = manager_CanReboot = manager_CanSuspend = manager_CanHibernate = can
	manager_CanHybridSleep = manager_CanSuspendThenHibernate = manager_CanRebootToFirmwareSetup = can
	manager_CanRebootToBootLoaderMenu = manager_CanRebootToBootLoaderEntry = can

	def manager_LockSession(self, args, inv):
		self.session_Lock(args, inv)

	def manager_UnlockSession(self, args, inv):
		self.session_Unlock(args, inv)

	manager_LockSessions = manager_LockSession
	manager_UnlockSessions = manager_UnlockSession

	def authority_CheckAuthorization(self, args, inv):
		"""linda-keyd's action, for any process of the session (every one is the session user's)."""
		allowed = args[1] == KEYD_ACTION
		inv.return_value(GLib.Variant("((bba{ss}))", ((allowed, False, {}),)))

	def session_TakeDevice(self, args, inv):
		major, minor = args
		if major == 226:
			path = "/dev/dri/card%d" % minor
		elif major == 13 and minor >= 64:
			path = "/dev/input/event%d" % (minor - 64)
		else:
			inv.return_dbus_error("System.Error.ENODEV", "No such device %d:%d" % (major, minor))
			return
		old = self.devices.pop((major, minor), None)
		if old is not None:
			os.close(old)
		fd = os.open(path, os.O_RDWR | os.O_CLOEXEC | os.O_NOCTTY | os.O_NONBLOCK)
		self.devices[(major, minor)] = fd
		self.pass_fd(inv, "(hb)", fd, (False,))

	def session_ReleaseDevice(self, args, inv):
		fd = self.devices.pop(tuple(args), None)
		if fd is not None:
			os.close(fd)
		inv.return_value(None)

	def session_Lock(self, args, inv):
		self.bus.emit_signal(None, SESSION, "org.freedesktop.login1.Session", "Lock", None)
		inv.return_value(None)

	def session_Unlock(self, args, inv):
		self.bus.emit_signal(None, SESSION, "org.freedesktop.login1.Session", "Unlock", None)
		inv.return_value(None)

	def session_SetLockedHint(self, args, inv):
		self.locked = args[0]
		inv.return_value(None)
		self.changed(SESSION, "org.freedesktop.login1.Session", ["LockedHint"])

	def session_SetIdleHint(self, args, inv):
		self.idle = args[0]
		inv.return_value(None)
		self.changed(SESSION, "org.freedesktop.login1.Session", ["IdleHint"])

	def session_SetType(self, args, inv):
		self.type = args[0]
		inv.return_value(None)
		self.changed(SESSION, "org.freedesktop.login1.Session", ["Type"])

	def session_SetClass(self, args, inv):
		self.session_class = args[0]
		inv.return_value(None)

	def session_SetBrightness(self, args, inv):
		inv.return_dbus_error("System.Error.ENODEV", "No backlight")

	def pass_fd(self, inv, signature, fd, rest):
		fds = Gio.UnixFDList.new()
		index = fds.append(fd)
		inv.return_value_with_unix_fd_list(GLib.Variant(signature, (index,) + rest), fds)


def write_files():
	"""The session for sd-login (sd_uid_get_display, sd_session_is_active, sd_seat_can_graphical)."""
	files = {
		"/run/systemd/sessions/" + SESSION_ID: {
			"UID": UID, "USER": USER_NAME, "ACTIVE": 1, "IS_DISPLAY": 1, "STATE": "active", "REMOTE": 0,
			"TYPE": os.environ.get("XDG_SESSION_TYPE", "wayland"), "ORIGINAL_TYPE": "wayland", "CLASS": "user",
			"SCOPE": "session-1.scope", "SERVICE": "lindeck", "SEAT": "seat0", "VTNR": 1, "LEADER": os.getppid(),
			"REALTIME": START_US, "MONOTONIC": START_MONOTONIC_US,
		},
		"/run/systemd/users/%d" % UID: {
			"NAME": USER_NAME, "STATE": "active", "DISPLAY": SESSION_ID, "SESSIONS": SESSION_ID,
			"SEATS": "seat0", "ACTIVE_SESSIONS": SESSION_ID, "ONLINE_SESSIONS": SESSION_ID,
			"ACTIVE_SEATS": "seat0", "ONLINE_SEATS": "seat0",
			"RUNTIME": os.environ.get("XDG_RUNTIME_DIR", "/tmp"), "REALTIME": START_US,
			"MONOTONIC": START_MONOTONIC_US,
		},
		"/run/systemd/seats/seat0": {
			"IS_SEAT0": 1, "CAN_MULTI_SESSION": 1, "CAN_TTY": 1, "CAN_GRAPHICAL": 1, "ACTIVE": SESSION_ID,
			"ACTIVE_UID": UID, "SESSIONS": SESSION_ID, "UIDS": UID,
		},
	}
	for path, values in files.items():
		try:
			os.makedirs(os.path.dirname(path), exist_ok=True)
			tmp = path + ".lindeck"
			with open(tmp, "w") as f:
				f.write("# LinDeck's session (lindeck-logind.py)\n")
				for key, value in values.items():
					f.write("%s=%s\n" % (key, value))
			os.rename(tmp, path)
		except OSError as e:
			print("lindeck-logind: %s not written: %s" % (path, e), file=sys.stderr)


def main():
	polkit = "--polkit" in sys.argv[1:]
	if "--no-files" not in sys.argv[1:]:
		write_files()
	loop = GLib.MainLoop()
	bus = Gio.bus_get_sync(Gio.BusType.SYSTEM, None)
	bus.set_exit_on_close(False)
	bus.connect("closed", lambda *a: loop.quit())
	Logind(bus, polkit)

	def lost(connection, name):
		print("lindeck-logind: the name %s is taken" % name, file=sys.stderr)
		loop.quit()

	names = [BUS_NAME] + (["org.freedesktop.PolicyKit1"] if polkit else [])
	for name in names:
		Gio.bus_own_name_on_connection(bus, name, Gio.BusNameOwnerFlags.NONE, None, lost)
	loop.run()


if __name__ == "__main__":
	main()
