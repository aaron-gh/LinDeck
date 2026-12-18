"""The X11 window manager: managing windows, focus, stacking, EWMH and the shell's key bindings.

Windows are not reparented and get no frames. Focus follows Windows' rules: a new window gets the
focus; when the active window closes or is minimized the focus goes to the most recently active
window that is still shown, else to the desktop. Alt+Tab lists windows most recently used first.

The window manager runs on GLib's main loop (XSource), in the process of the shell (shell.py), which
it calls for everything the user sees: taskbar, Start menu, task switcher, dialogs.
"""

import logging
import os
import struct
import time

from gi.repository import GLib

from . import frames
from Xlib import X, XK, Xatom, display, error

XK.load_keysym_group("xf86")
from Xlib.ext import xinput, xtest
from Xlib.protocol import event as xevent

log = logging.getLogger("lindeck-wm")

ATOM_NAMES = """
WM_PROTOCOLS WM_DELETE_WINDOW WM_TAKE_FOCUS WM_STATE WM_CHANGE_STATE UTF8_STRING
_NET_SUPPORTED _NET_SUPPORTING_WM_CHECK _NET_WM_NAME _NET_WM_VISIBLE_NAME _NET_CLIENT_LIST
_NET_CLIENT_LIST_STACKING _NET_ACTIVE_WINDOW _NET_CLOSE_WINDOW _NET_WM_STATE
_NET_WM_STATE_MAXIMIZED_VERT _NET_WM_STATE_MAXIMIZED_HORZ _NET_WM_STATE_HIDDEN
_NET_WM_STATE_FULLSCREEN _NET_WM_STATE_ABOVE _NET_WM_STATE_BELOW _NET_WM_STATE_SKIP_TASKBAR
_NET_WM_STATE_SKIP_PAGER _NET_WM_STATE_DEMANDS_ATTENTION _NET_WM_STATE_MODAL _NET_WM_STATE_FOCUSED
_NET_WM_WINDOW_TYPE _NET_WM_WINDOW_TYPE_NORMAL _NET_WM_WINDOW_TYPE_DIALOG _NET_WM_WINDOW_TYPE_UTILITY
_NET_WM_WINDOW_TYPE_TOOLBAR _NET_WM_WINDOW_TYPE_SPLASH _NET_WM_WINDOW_TYPE_DOCK
_NET_WM_WINDOW_TYPE_DESKTOP _NET_WM_WINDOW_TYPE_MENU _NET_WM_WINDOW_TYPE_NOTIFICATION
_NET_WM_WINDOW_TYPE_POPUP_MENU _NET_WM_WINDOW_TYPE_DROPDOWN_MENU _NET_WM_WINDOW_TYPE_TOOLTIP
_NET_WM_WINDOW_TYPE_COMBO _NET_WM_WINDOW_TYPE_DND
_NET_WM_PID _NET_WORKAREA _NET_NUMBER_OF_DESKTOPS _NET_CURRENT_DESKTOP _NET_DESKTOP_GEOMETRY
_NET_DESKTOP_VIEWPORT _NET_DESKTOP_NAMES _NET_WM_DESKTOP _NET_FRAME_EXTENTS _NET_REQUEST_FRAME_EXTENTS
_NET_SHOWING_DESKTOP _NET_WM_ALLOWED_ACTIONS _NET_WM_ACTION_MOVE _NET_WM_ACTION_RESIZE
_NET_WM_ACTION_MINIMIZE _NET_WM_ACTION_MAXIMIZE_HORZ _NET_WM_ACTION_MAXIMIZE_VERT
_NET_WM_ACTION_FULLSCREEN _NET_WM_ACTION_CLOSE _NET_WM_ACTION_ABOVE _NET_MOVERESIZE_WINDOW
_NET_WM_MOVERESIZE _NET_RESTACK_WINDOW _NET_WM_USER_TIME _NET_WM_STRUT _NET_WM_STRUT_PARTIAL _MOTIF_WM_HINTS
MANAGER _NET_SYSTEM_TRAY_OPCODE _NET_SYSTEM_TRAY_ORIENTATION _NET_SYSTEM_TRAY_VISUAL
""".split()

#: The modifiers a binding ignores: Caps Lock and Num Lock (found at start, usually Mod2).
SHIFT, LOCK, CONTROL, ALT, SUPER = X.ShiftMask, X.LockMask, X.ControlMask, X.Mod1Mask, X.Mod4Mask

# WM_STATE values.
WITHDRAWN, NORMAL_STATE, ICONIC = 0, 1, 3

# _NET_WM_MOVERESIZE directions.
MR_SIZE_TOPLEFT, MR_SIZE_BOTTOMRIGHT, MR_MOVE, MR_SIZE_KEYBOARD, MR_MOVE_KEYBOARD, MR_CANCEL = 0, 4, 8, 9, 10, 11

#: Window types that never take the focus or appear in the taskbar.
NO_FOCUS_TYPES = {"SPLASH", "NOTIFICATION", "TOOLTIP", "DND", "MENU", "POPUP_MENU", "DROPDOWN_MENU", "COMBO"}


class Client:
	"""A managed top-level window."""

	def __init__(self, wm, win):
		self.wm = wm
		self.win = win
		self.id = win.id
		self.title = ""
		self.wm_class = ("", "")
		self.pid = 0
		self.types = set()
		self.transient_for = None
		self.input_hint = True
		self.take_focus = False
		self.delete_window = False
		self.urgent = False
		self.maximized = False
		self.fullscreen = False
		self.above = False
		self.skip_taskbar = False
		self.modal = False
		self.minimized = False
		self.tiled = None  # "left" or "right"
		self.attention = False
		self.geom = (0, 0, 1, 1)
		self.restore_geom = None
		self.min_size = (1, 1)
		self.max_size = (0, 0)
		self.fixed_size = False
		self.us_position = False
		self.ignore_unmaps = 0
		self.mapped = False
		#: The shell's own windows: "desktop", "taskbar", "popup" (Start menu, task switcher) or None.
		self.role = None
		self.strut = None
		self.created = time.monotonic()
		#: The frame with the title bar (frames.py), for application windows; None for the rest.
		self.frame = None
		self.gc = None
		self.no_decorations = False
		self.last_title_click = 0

	@property
	def outer(self):
		"""The window that is placed and stacked: the frame, or the client itself."""
		return self.frame or self.win

	def top(self):
		"""The height of the title bar above the client."""
		return self.wm.title_height if self.frame is not None and not self.fullscreen else 0

	def __repr__(self):
		return f"<Client 0x{self.id:x} {self.title!r}>"

	@property
	def name(self):
		return self.title or (self.wm_class[1] if self.wm_class else "") or "Untitled"

	def is_dialog(self):
		return "DIALOG" in self.types or self.transient_for is not None

	def in_taskbar(self):
		"""Windows gives a taskbar button, and an Alt+Tab entry, to top-level windows no other window owns."""
		if self.role is not None or self.skip_taskbar:
			return False
		if self.types & (NO_FOCUS_TYPES | {"DOCK", "DESKTOP", "TOOLBAR", "UTILITY"}):
			return False
		owner = self.wm.clients.get(self.transient_for) if self.transient_for else None
		return owner is None

	def accepts_focus(self):
		if self.role is not None:
			return True
		if self.types & (NO_FOCUS_TYPES | {"DOCK", "DESKTOP"}) and self.role not in ("desktop", "taskbar"):
			return False
		return self.input_hint or self.take_focus

	def wants_frame(self):
		"""Application windows and dialogs get a title bar; the shell's windows, panels, menus, splash
		screens and windows that draw their own (Motif hints without decorations) don't."""
		if self.role is not None or self.no_decorations:
			return False
		if self.types & (NO_FOCUS_TYPES | {"DOCK", "DESKTOP"}):
			return False
		return bool(self.types & {"NORMAL", "DIALOG", "UTILITY", "TOOLBAR"})

	def owner(self):
		"""The top-level window this one belongs to, through its chain of transient-for windows."""
		c, seen = self, set()
		while c.transient_for and c.transient_for in self.wm.clients and c.id not in seen:
			seen.add(c.id)
			c = self.wm.clients[c.transient_for]
		return c


class XSource(GLib.Source):
	"""X events on GLib's main loop. Checks python-xlib's own queue too: replies read for requests
	can bring events with them, which then wait there with nothing left on the socket."""

	def __init__(self, wm):
		super().__init__()
		self.wm = wm
		self.add_unix_fd(wm.dpy.fileno(), GLib.IOCondition.IN)

	def prepare(self):
		return self.wm.pending() > 0, -1

	def check(self):
		return self.wm.pending() > 0

	def dispatch(self, callback, args):
		self.wm.process_events()
		return True


class WindowManager:
	def __init__(self):
		self.dpy = display.Display()
		self.screen = self.dpy.screen()
		self.root = self.screen.root
		self.dpy.set_error_handler(self._x_error)
		self.atoms = {name: self.dpy.intern_atom(name) for name in ATOM_NAMES}
		self.atom_names = {}
		self.clients = {}
		#: Normal clients bottom to top.
		self.stack = []
		#: Most recently active first.
		self.mru = []
		self.active = None
		self.shell = None
		self.shell_roles = {}
		self.time = X.CurrentTime
		self.showing_desktop = None  # the clients Win+D minimized, while it shows the desktop
		self.minimized_others = None  # Win+Home
		self.super_down = None
		self.super_used = False
		self.keymode = None  # keyboard move or size of a window
		self.drag = None  # pointer move or size
		self.pending_title = None  # a title bar button pressed, acted on as it is released
		self.tray_icon_ids = set()
		self.bindings = {}
		self.taskbar_height = 0
		self.title_height = 26
		#: Frame window id -> client.
		self.frames = {}
		self.width = self.screen.width_in_pixels
		self.height = self.screen.height_in_pixels

	# --- Setup --------------------------------------------------------------------------------

	def start(self):
		catch = error.CatchError(error.BadAccess)
		self.root.change_attributes(
			event_mask=X.SubstructureRedirectMask | X.SubstructureNotifyMask | X.PropertyChangeMask
			| X.StructureNotifyMask | X.FocusChangeMask,
			onerror=catch,
		)
		self.dpy.sync()
		if catch.get_error():
			raise SystemExit("Another window manager is running")
		self.check_win = self.root.create_window(-100, -100, 1, 1, 0, X.CopyFromParent, override_redirect=True)
		a = self.atoms
		for w in (self.root, self.check_win):
			w.change_property(a["_NET_SUPPORTING_WM_CHECK"], Xatom.WINDOW, 32, [self.check_win.id])
		self.check_win.change_property(a["_NET_WM_NAME"], a["UTF8_STRING"], 8, b"LinDeck")
		self.check_win.change_property(a["_NET_WM_PID"], Xatom.CARDINAL, 32, [os.getpid()])
		supported = [a[n] for n in ATOM_NAMES if n.startswith("_NET_") and n != "_NET_SUPPORTING_WM_CHECK"
					 and not n.startswith("_NET_SYSTEM_TRAY")]
		self.root.change_property(a["_NET_SUPPORTED"], Xatom.ATOM, 32, supported)
		self.root.change_property(a["_NET_NUMBER_OF_DESKTOPS"], Xatom.CARDINAL, 32, [1])
		self.root.change_property(a["_NET_CURRENT_DESKTOP"], Xatom.CARDINAL, 32, [0])
		self.root.change_property(a["_NET_DESKTOP_VIEWPORT"], Xatom.CARDINAL, 32, [0, 0])
		self.root.change_property(a["_NET_DESKTOP_NAMES"], a["UTF8_STRING"], 8, b"Desktop\0")
		self.root.change_property(a["_NET_SHOWING_DESKTOP"], Xatom.CARDINAL, 32, [0])
		self.set_active_property(None)
		self.update_geometry_properties()
		self.raw_keys = self.select_raw_keys()
		self.grab_keys()
		self.dpy.flush()
		self.source = XSource(self)
		self.source.attach(None)

	def start_tray(self):
		"""The X system tray (XEmbed): this connection owns _NET_SYSTEM_TRAY_S<screen>; icons asking to
		dock go to the shell (trayicons.py), which embeds them in the taskbar."""
		a = self.atoms
		self.tray_atom = self.dpy.intern_atom(f"_NET_SYSTEM_TRAY_S{self.dpy.get_default_screen()}")
		self.tray_win = self.root.create_window(-1, -1, 1, 1, 0, X.CopyFromParent, override_redirect=True)
		self.tray_win.change_property(a["_NET_SYSTEM_TRAY_ORIENTATION"], Xatom.CARDINAL, 32, [0])
		self.tray_win.change_property(a["_NET_SYSTEM_TRAY_VISUAL"], Xatom.VISUALID, 32, [self.screen.root_visual])
		self.tray_win.set_selection_owner(self.tray_atom, X.CurrentTime)
		if self.dpy.get_selection_owner(self.tray_atom).id != self.tray_win.id:
			log.warning("Another program has the system tray")
			return
		ev = xevent.ClientMessage(
			window=self.root, client_type=a["MANAGER"],
			data=(32, [X.CurrentTime, self.tray_atom, self.tray_win.id, 0, 0]),
		)
		self.root.send_event(ev, event_mask=X.StructureNotifyMask)
		self.dpy.flush()

	def window_title(self, win):
		try:
			prop = win.get_full_property(self.atoms["_NET_WM_NAME"], self.atoms["UTF8_STRING"])
			if prop and prop.value:
				return prop.value.decode("utf-8", "replace") if isinstance(prop.value, bytes) else str(prop.value)
			name = win.get_wm_name()
			if isinstance(name, bytes):
				name = name.decode("latin-1")
			if name:
				return name
			cls = win.get_wm_class()
			return cls[1] if cls else ""
		except error.XError:
			return ""

	def click_at(self, x, y, button):
		"""A click at a point of the screen, through XTEST, with the pointer put back after it: keys on
		the notification area's icons click them as the mouse does."""
		ptr = self.root.query_pointer()
		xtest.fake_input(self.dpy, X.MotionNotify, x=x, y=y)
		xtest.fake_input(self.dpy, X.ButtonPress, button)
		xtest.fake_input(self.dpy, X.ButtonRelease, button)
		if button != 3:
			xtest.fake_input(self.dpy, X.MotionNotify, x=ptr.root_x, y=ptr.root_y)
		self.dpy.flush()

	def manage_existing(self):
		for win in self.root.query_tree().children:
			try:
				attrs = win.get_attributes()
			except error.XError:
				continue
			if attrs.override_redirect or win.id == self.check_win.id:
				continue
			state = self.get_wm_state(win)
			if attrs.map_state == X.IsViewable or state == ICONIC:
				self.manage(win, iconic=state == ICONIC)
		self.dpy.flush()

	def _x_error(self, err, request):
		# Windows go away between an event and the requests about them.
		log.debug("X error %s", err)

	def pending(self):
		try:
			return self.dpy.pending_events()
		except Exception:  # noqa: BLE001
			log.exception("X connection")
			GLib.idle_add(self.shell.quit if self.shell else (lambda: None))
			return 0

	def atom_name(self, atom):
		if atom not in self.atom_names:
			try:
				self.atom_names[atom] = self.dpy.get_atom_name(atom)
			except error.XError:
				self.atom_names[atom] = ""
		return self.atom_names[atom]

	# --- Keys ---------------------------------------------------------------------------------

	def lock_masks(self):
		"""Num Lock's modifier, found from the modifier map, with Caps Lock: bindings ignore both."""
		numlock = 0
		codes = set(self.dpy.keysym_to_keycodes(XK.XK_Num_Lock))
		codes = {c for c, _ in codes}
		for i, row in enumerate(self.dpy.get_modifier_mapping()):
			if codes & set(row):
				numlock = 1 << i
		masks = {0, LOCK}
		if numlock:
			masks |= {numlock, numlock | LOCK}
		self.ignored = LOCK | numlock
		return masks

	def select_raw_keys(self):
		"""XInput 2's raw key events: every key, whatever has the focus, without a grab. The Windows key
		pressed alone is found from them, so that pressing it changes nothing: a grab would take the
		focus from the window for as long as the key is held, and the screen reader would announce
		another window."""
		try:
			# XInput 2.2 announced: with 2.0 (python-xlib's xinput_query_version) the X server sends raw
			# events only to a client with a grab.
			version = xinput.XIQueryVersion(
				display=self.dpy.display, opcode=self.dpy.display.get_extension_major(xinput.extname),
				major_version=2, minor_version=2,
			)
			if (version.major_version, version.minor_version) < (2, 1):
				raise RuntimeError("XInput 2.1 is missing")
			self.root.xinput_select_events(
				[(xinput.AllMasterDevices, xinput.RawKeyPressMask | xinput.RawKeyReleaseMask)]
			)
			self.dpy.sync()
			return True
		except Exception:  # noqa: BLE001
			log.warning("No XInput 2: the Windows key is grabbed", exc_info=True)
			return False

	def keycodes(self, keysym_name):
		sym = XK.string_to_keysym(keysym_name)
		return sorted({code for code, _ in self.dpy.keysym_to_keycodes(sym)})

	def grab_keys(self):
		"""The shell's keys, taken on the root window so that they work whatever has the focus. The
		Windows keys alone: while one is held every key comes here (Windows key combinations), and
		releasing it without another opens the Start menu. After a change of the keyboard mapping only
		the grabs that differ change: programs such as xdotool map a spare key for a moment, and a key
		pressed while every grab was let go would reach the window with the focus instead."""
		masks = self.lock_masks()
		binds = {
			("Tab", ALT): "switch",
			("Tab", ALT | SHIFT): "switch-back",
			("Tab", ALT | CONTROL): "switch-sticky",
			("Tab", ALT | CONTROL | SHIFT): "switch-sticky-back",
			("Escape", ALT): "cycle",
			("Escape", ALT | SHIFT): "cycle-back",
			("F4", ALT): "close",
			("space", ALT): "window-menu",
			("Escape", CONTROL): "start",
			("Escape", CONTROL | SHIFT): "task-manager",
			("Delete", CONTROL | ALT): "security",
			("KP_Delete", CONTROL | ALT): "security",
			("t", CONTROL | ALT): "terminal",
			("XF86AudioRaiseVolume", 0): "volume-up",
			("XF86AudioLowerVolume", 0): "volume-down",
			("XF86AudioMute", 0): "volume-mute",
			("Print", 0): "screenshot",
			("Print", ALT): "screenshot-window",
			("Sys_Req", ALT): "screenshot-window",
		}
		bindings = {}
		wanted = set()
		for (name, mods), action in binds.items():
			for code in self.keycodes(name):
				bindings[(code, mods)] = action
				for extra in masks:
					wanted.add((code, mods | extra))
		super_codes = set(self.keycodes("Super_L") + self.keycodes("Super_R"))
		if self.raw_keys:
			# Every key pressed with the Windows key held, as Windows takes them all; the Windows key
			# itself is not grabbed (select_raw_keys).
			for mods in (SUPER, SUPER | SHIFT, SUPER | CONTROL, SUPER | CONTROL | SHIFT, SUPER | ALT, SUPER | ALT | SHIFT):
				for extra in masks:
					wanted.add((X.AnyKey, mods | extra))
		else:
			for code in super_codes:
				wanted.add((code, X.AnyModifier))
		grabbed = getattr(self, "grabbed", set())
		for code, mods in grabbed - wanted:
			self.root.ungrab_key(code, mods)
		for code, mods in wanted - grabbed:
			self.root.grab_key(code, mods, False, X.GrabModeAsync, X.GrabModeAsync)
		self.grabbed = wanted
		self.bindings = bindings
		self.super_codes = super_codes
		self.alt_codes = set(self.keycodes("Alt_L") + self.keycodes("Alt_R") + self.keycodes("Meta_L"))

	def keysym(self, code, state=0):
		sym = self.dpy.keycode_to_keysym(code, 1 if state & SHIFT else 0)
		if not sym:
			sym = self.dpy.keycode_to_keysym(code, 0)
		return XK.keysym_to_string(sym) or ""

	def key_held(self, codes):
		keys = self.dpy.query_keymap()
		return any(keys[c // 8] & (1 << (c % 8)) for c in codes)

	def alt_held(self):
		return self.key_held(self.alt_codes)

	def super_held(self):
		return self.key_held(self.super_codes)

	def ungrab_keyboard(self):
		"""Ends the grab a bound key started, so that the keys after it go to the window with the focus."""
		self.dpy.ungrab_keyboard(X.CurrentTime)
		self.dpy.sync()

	def on_key_press(self, ev):
		code, state = ev.detail, ev.state & ~self.ignored
		if self.keymode:
			self.keymode_key(code, state)
			return
		if code in self.super_codes:
			if not self.raw_keys and self.super_down is None:
				self.super_down = code
				self.super_used = False
			return
		if self.raw_keys and state & SUPER:
			# A key with the Windows key held (the grab ends now: the key's release goes to the window).
			self.super_used = True
			self.ungrab_keyboard()
			self.shell_call("super_key", self.keysym(code), state & ~SUPER)
			return
		if self.super_down is not None:
			self.super_used = True
			self.shell_call("super_key", self.keysym(code), state & ~SUPER)
			return
		action = self.bindings.get((code, state))
		if action is None:
			return
		self.ungrab_keyboard()
		self.shell_call("binding", action)

	def release_super(self):
		"""Ends a Windows key's grab while the key is still held, for a window of the shell that
		takes the keys after it (Windows+Tab's task switcher closes as the key is released)."""
		if self.raw_keys:
			self.super_used = True
			return
		self.super_down = None
		self.ungrab_keyboard()

	def on_raw_key(self, code, up):
		"""The Windows key alone: pressed and released with no other key between."""
		self.shell_call("raw_key", code, up)
		if code in self.super_codes:
			if not up:
				if self.super_down is None:
					self.super_down = code
					self.super_used = False
			elif self.super_down is not None:
				alone = not self.super_used
				self.super_down = None
				if alone:
					self.shell_call("binding", "start")
			return
		if not up and self.super_down is not None:
			self.super_used = True

	def on_key_release(self, ev):
		code = ev.detail
		if code in self.super_codes and self.super_down is not None:
			alone = not self.super_used
			self.super_down = None
			if alone:
				self.shell_call("binding", "start")

	# --- Window management --------------------------------------------------------------------

	def register_shell_window(self, xid, role):
		self.shell_roles[xid] = role

	def get_wm_state(self, win):
		try:
			prop = win.get_full_property(self.atoms["WM_STATE"], self.atoms["WM_STATE"])
		except error.XError:
			return None
		return prop.value[0] if prop and len(prop.value) else None

	def set_wm_state(self, c, state):
		c.win.change_property(self.atoms["WM_STATE"], self.atoms["WM_STATE"], 32, [state, X.NONE])

	def read_title(self, c):
		title = ""
		try:
			prop = c.win.get_full_property(self.atoms["_NET_WM_NAME"], self.atoms["UTF8_STRING"])
			if prop and prop.value:
				title = prop.value.decode("utf-8", "replace") if isinstance(prop.value, bytes) else str(prop.value)
			else:
				name = c.win.get_wm_name()
				if isinstance(name, bytes):
					name = name.decode("latin-1")
				title = name or ""
		except error.XError:
			pass
		c.title = title.strip()

	def read_types(self, c):
		types = set()
		try:
			prop = c.win.get_full_property(self.atoms["_NET_WM_WINDOW_TYPE"], Xatom.ATOM)
			for atom in prop.value if prop else ():
				name = self.atom_name(atom)
				if name.startswith("_NET_WM_WINDOW_TYPE_"):
					types.add(name[len("_NET_WM_WINDOW_TYPE_"):])
		except error.XError:
			pass
		if not types:
			types.add("DIALOG" if c.transient_for else "NORMAL")
		c.types = types

	def read_hints(self, c):
		try:
			hints = c.win.get_wm_hints()
		except error.XError:
			hints = None
		if hints:
			c.input_hint = not (hints.flags & 1) or bool(hints.input)
			urgent = bool(hints.flags & 256)
			if urgent != c.urgent:
				c.urgent = urgent
				if urgent and c is not self.active:
					c.attention = True
		try:
			nh = c.win.get_wm_normal_hints()
		except error.XError:
			nh = None
		if nh:
			c.us_position = bool(nh.flags & 1)
			if nh.flags & 16:
				c.min_size = (max(1, nh.min_width), max(1, nh.min_height))
			if nh.flags & 32:
				c.max_size = (nh.max_width, nh.max_height)
			c.fixed_size = bool(nh.flags & 48 == 48 and c.max_size[0] and c.min_size == c.max_size)

	def read_protocols(self, c):
		try:
			protocols = c.win.get_wm_protocols() or []
		except error.XError:
			protocols = []
		c.take_focus = self.atoms["WM_TAKE_FOCUS"] in protocols
		c.delete_window = self.atoms["WM_DELETE_WINDOW"] in protocols

	def read_transient(self, c):
		try:
			t = c.win.get_wm_transient_for()
		except error.XError:
			t = None
		tid = t.id if t else None
		c.transient_for = tid if tid and tid != c.id and tid != self.root.id else None

	def read_net_state(self, c):
		try:
			prop = c.win.get_full_property(self.atoms["_NET_WM_STATE"], Xatom.ATOM)
		except error.XError:
			prop = None
		names = {self.atom_name(a) for a in (prop.value if prop else ())}
		c.fullscreen = "_NET_WM_STATE_FULLSCREEN" in names
		c.above = "_NET_WM_STATE_ABOVE" in names
		c.skip_taskbar = "_NET_WM_STATE_SKIP_TASKBAR" in names
		c.modal = "_NET_WM_STATE_MODAL" in names
		c.attention = "_NET_WM_STATE_DEMANDS_ATTENTION" in names
		c.maximized = "_NET_WM_STATE_MAXIMIZED_VERT" in names and "_NET_WM_STATE_MAXIMIZED_HORZ" in names

	def read_motif(self, c):
		try:
			prop = c.win.get_full_property(self.atoms["_MOTIF_WM_HINTS"], self.atoms["_MOTIF_WM_HINTS"])
		except error.XError:
			prop = None
		v = prop.value if prop else []
		# flags bit 1: the decorations field counts; 0 there: no title bar.
		c.no_decorations = len(v) >= 3 and bool(v[0] & 2) and v[2] == 0

	def read_strut(self, c):
		try:
			prop = c.win.get_full_property(self.atoms["_NET_WM_STRUT_PARTIAL"], Xatom.CARDINAL) or c.win.get_full_property(
				self.atoms["_NET_WM_STRUT"], Xatom.CARDINAL
			)
		except error.XError:
			prop = None
		c.strut = tuple(prop.value[:4]) if prop and len(prop.value) >= 4 else None

	def manage(self, win, iconic=False):
		if win.id in self.clients:
			return self.clients[win.id]
		c = Client(self, win)
		try:
			g = win.get_geometry()
			win.change_attributes(event_mask=X.PropertyChangeMask | X.FocusChangeMask)
			cls = win.get_wm_class()
		except error.XError:
			return None
		c.geom = (g.x, g.y, g.width, g.height)
		c.wm_class = cls or ("", "")
		c.role = self.shell_roles.get(win.id)
		self.read_transient(c)
		self.read_types(c)
		self.read_title(c)
		self.read_hints(c)
		self.read_protocols(c)
		self.read_net_state(c)
		self.read_strut(c)
		self.read_motif(c)
		try:
			pid = win.get_full_property(self.atoms["_NET_WM_PID"], Xatom.CARDINAL)
			c.pid = pid.value[0] if pid else 0
		except error.XError:
			pass
		if c.wants_frame():
			try:
				self.make_frame(c, g)
			except error.XError:
				return None
		self.clients[c.id] = c
		if c.role is None and "DESKTOP" not in c.types and "DOCK" not in c.types:
			self.stack.append(c)
		win.change_property(self.atoms["_NET_WM_DESKTOP"], Xatom.CARDINAL, 32, [0])
		self.set_frame_extents(c)
		self.set_allowed_actions(c)
		win.configure(border_width=0)
		self.place(c)
		self.grab_buttons(c)
		if iconic or self._initially_iconic(c):
			c.minimized = True
			self.set_wm_state(c, ICONIC)
			self.update_net_state(c)
		else:
			self.show(c)
		self.update_client_list()
		self.shell_call("clients_changed")
		if not c.minimized and self.should_focus_new(c):
			self.activate(c)
		else:
			self.restack()
		return c

	def make_frame(self, c, g):
		"""Puts the client in a frame, the title bar above it. The client goes in the save-set: should
		the window manager end, the X server puts it back on the root window."""
		top = self.title_height
		frame = self.root.create_window(
			g.x, g.y, max(1, g.width), max(1, g.height + top), 0, X.CopyFromParent, X.InputOutput,
			X.CopyFromParent,
			background_pixel=self.screen.black_pixel,
			event_mask=X.SubstructureRedirectMask | X.SubstructureNotifyMask | X.ExposureMask
			| X.ButtonPressMask | X.ButtonReleaseMask,
		)
		c.frame = frame
		self.frames[frame.id] = c
		c.win.change_save_set(X.SetModeInsert)
		try:
			if c.win.get_attributes().map_state != X.IsUnmapped:
				c.ignore_unmaps += 1
		except error.XError:
			pass
		c.win.reparent(frame, 0, top)
		c.geom = (g.x, g.y, max(1, g.width), max(1, g.height + top))

	def set_frame_extents(self, c):
		try:
			c.win.change_property(self.atoms["_NET_FRAME_EXTENTS"], Xatom.CARDINAL, 32, [0, 0, c.top(), 0])
		except error.XError:
			pass

	def draw_frame(self, c):
		if c.frame is not None and c.mapped:
			try:
				frames.draw(self, c)
			except error.XError:
				pass
			except Exception:  # noqa: BLE001
				log.exception("title bar")

	def release_frame(self, c, destroyed):
		"""The client back on the root window where its frame was, and the frame gone."""
		if c.frame is None:
			return
		frame, c.frame = c.frame, None
		self.frames.pop(frame.id, None)
		if not destroyed:
			try:
				x, y, _w, _h = c.geom
				c.win.reparent(self.root, x, y + self.title_height)
				c.win.change_save_set(X.SetModeDelete)
			except error.XError:
				pass
		try:
			frame.destroy()
		except error.XError:
			pass

	def shutdown(self):
		"""As the window manager ends: every client back on the root window, shown."""
		for c in list(self.clients.values()):
			if c.frame is not None:
				self.release_frame(c, False)
				if c.minimized:
					try:
						c.win.map()
					except error.XError:
						pass
		self.dpy.sync()

	def _initially_iconic(self, c):
		try:
			hints = c.win.get_wm_hints()
		except error.XError:
			return False
		return bool(hints and hints.flags & 2 and hints.initial_state == ICONIC)

	def should_focus_new(self, c):
		if c.role is not None:
			return c.role == "popup"
		if not c.accepts_focus():
			return False
		if c.types & NO_FOCUS_TYPES:
			return False
		try:
			prop = c.win.get_full_property(self.atoms["_NET_WM_USER_TIME"], Xatom.CARDINAL)
		except error.XError:
			prop = None
		# A user time of 0: the window asks not to be focused as it opens.
		return not (prop and prop.value and prop.value[0] == 0)

	def set_allowed_actions(self, c):
		names = ["MOVE", "RESIZE", "MINIMIZE", "MAXIMIZE_HORZ", "MAXIMIZE_VERT", "FULLSCREEN", "CLOSE", "ABOVE"]
		c.win.change_property(
			self.atoms["_NET_WM_ALLOWED_ACTIONS"], Xatom.ATOM, 32, [self.atoms["_NET_WM_ACTION_" + n] for n in names]
		)

	def show(self, c):
		c.minimized = False
		self.set_wm_state(c, NORMAL_STATE)
		c.win.map()
		if c.frame is not None:
			c.frame.map()
		c.mapped = True
		self.update_net_state(c)
		self.draw_frame(c)

	def unmanage(self, c, destroyed=False):
		self.clients.pop(c.id, None)
		if c in self.stack:
			self.stack.remove(c)
		if c in self.mru:
			self.mru.remove(c)
		if self.showing_desktop and c in self.showing_desktop:
			self.showing_desktop.remove(c)
		if not destroyed:
			try:
				self.set_wm_state(c, WITHDRAWN)
				c.win.change_attributes(event_mask=X.NoEventMask)
			except error.XError:
				pass
		self.release_frame(c, destroyed)
		if self.keymode and self.keymode["client"] is c:
			self.keymode_end(False)
		was_active = c is self.active
		if c.strut:
			self.update_geometry_properties()
		self.update_client_list()
		self.shell_call("clients_changed")
		if was_active:
			self.active = None
			self.focus_fallback(prefer=c.transient_for)

	def focus_fallback(self, prefer=None):
		"""Focus after the active window closes or is minimized: its owner, else the most recently
		active window still shown, else the desktop."""
		if prefer and prefer in self.clients:
			p = self.clients[prefer]
			if not p.minimized and p.accepts_focus():
				self.activate(p)
				return
		for c in self.mru:
			if c.role == "desktop":
				break
			if not c.minimized and c.mapped and c.accepts_focus() and c.role is None:
				self.activate(c)
				return
		self.focus_desktop()

	def focus_desktop(self):
		desk = self.shell_client("desktop")
		if desk:
			self.activate(desk)
		else:
			self.set_focus(None)

	def shell_client(self, role):
		for c in self.clients.values():
			if c.role == role:
				return c
		return None

	# --- Geometry -----------------------------------------------------------------------------

	def update_geometry_properties(self):
		a = self.atoms
		self.root.change_property(a["_NET_DESKTOP_GEOMETRY"], Xatom.CARDINAL, 32, [self.width, self.height])
		x, y, w, h = self.workarea()
		self.root.change_property(a["_NET_WORKAREA"], Xatom.CARDINAL, 32, [x, y, w, h])

	def workarea(self):
		left = right = top = 0
		bottom = self.taskbar_height
		for c in self.clients.values():
			if c.strut and c.role != "taskbar" and not c.minimized:
				left, right = max(left, c.strut[0]), max(right, c.strut[1])
				top, bottom = max(top, c.strut[2]), max(bottom, c.strut[3])
		return (left, top, max(1, self.width - left - right), max(1, self.height - top - bottom))

	def set_taskbar_height(self, height):
		self.taskbar_height = height
		self.update_geometry_properties()
		self.relayout()

	def relayout(self):
		for c in list(self.clients.values()):
			if c.maximized or c.fullscreen or c.tiled or c.role:
				self.place(c)
		self.dpy.flush()

	def on_root_configure(self, ev):
		if (ev.width, ev.height) == (self.width, self.height):
			return
		self.width, self.height = ev.width, ev.height
		self.update_geometry_properties()
		self.shell_call("screen_changed", self.width, self.height)
		self.relayout()

	def clamp(self, c, x, y, w, h):
		"""x, y, w, h of the frame: within the work area, the client within its size hints."""
		ax, ay, aw, ah = self.workarea()
		top = c.top()
		w, h = min(w, aw), min(h, ah) - top
		if c.max_size[0]:
			w = min(w, c.max_size[0])
		if c.max_size[1]:
			h = min(h, c.max_size[1])
		w, h = max(w, c.min_size[0], 1), max(h, c.min_size[1], 1) + top
		x = min(max(x, ax), ax + aw - min(w, aw))
		y = min(max(y, ay), ay + ah - min(h, ah))
		return x, y, w, h

	def place(self, c):
		"""Where a window goes as it is managed, and again when the screen or work area changes."""
		ax, ay, aw, ah = self.workarea()
		x, y, w, h = c.geom
		if c.role:
			geom = self.shell.geometry_for(c.role, c, (ax, ay, aw, ah), (self.width, self.height))
			if geom:
				self.move_resize(c, *geom)
			return
		if "DOCK" in c.types or "DESKTOP" in c.types:
			if "DESKTOP" in c.types:
				self.move_resize(c, 0, 0, self.width, self.height)
			return
		if c.fullscreen:
			self.move_resize(c, 0, 0, self.width, self.height)
			return
		if c.maximized:
			self.move_resize(c, ax, ay, aw, ah)
			return
		if c.tiled:
			half = aw // 2
			self.move_resize(c, ax if c.tiled == "left" else ax + half, ay, half if c.tiled == "left" else aw - half, ah)
			return
		if not c.mapped and c.restore_geom is None:
			# A new window: an application window that can be resized opens maximized, as on a
			# small screen; dialogs and fixed-size windows open centred on their owner.
			owner = self.clients.get(c.transient_for) if c.transient_for else None
			if (
				not c.is_dialog()
				and not c.fixed_size
				and c.types & {"NORMAL"}
				and self.shell.settings.maximize_new
			):
				c.restore_geom = self.clamp(c, ax + (aw - w) // 2, ay + (ah - h) // 2, w, h)
				self.set_maximized(c, True, place=False)
				self.move_resize(c, ax, ay, aw, ah)
				return
			if not c.us_position or (x, y) == (0, 0):
				if owner and not owner.minimized:
					ox, oy, ow, oh = owner.geom
					x, y = ox + (ow - w) // 2, oy + (oh - h) // 2
				else:
					x, y = ax + (aw - w) // 2, ay + (ah - h) // 2
		self.move_resize(c, *self.clamp(c, x, y, w, h))

	def move_resize(self, c, x, y, w, h):
		w, h = max(1, int(w)), max(1, int(h))
		old = c.geom
		c.geom = (int(x), int(y), w, h)
		top = c.top()
		try:
			if c.frame is not None:
				c.frame.configure(x=int(x), y=int(y), width=w, height=h)
				c.win.configure(x=0, y=top, width=w, height=max(1, h - top), border_width=0)
			else:
				c.win.configure(x=int(x), y=int(y), width=w, height=h, border_width=0)
		except error.XError:
			pass
		self.send_configure_notify(c)
		if c.frame is not None and old[2] != w:
			self.draw_frame(c)

	def send_configure_notify(self, c):
		x, y, w, h = c.geom
		top = c.top()
		ev = xevent.ConfigureNotify(
			window=c.win, event=c.win, x=x, y=y + top, width=w, height=max(1, h - top), border_width=0,
			above_sibling=X.NONE, override=False,
		)
		try:
			c.win.send_event(ev, event_mask=X.StructureNotifyMask)
		except error.XError:
			pass

	def on_configure_request(self, ev):
		c = self.clients.get(ev.window.id)
		if c is None:
			# Not managed (yet): do what it asks.
			kw = {}
			for flag, name in ((X.CWX, "x"), (X.CWY, "y"), (X.CWWidth, "width"), (X.CWHeight, "height"),
								(X.CWBorderWidth, "border_width")):
				if ev.value_mask & flag:
					kw[name] = getattr(ev, name)
			if kw:
				try:
					ev.window.configure(**kw)
				except error.XError:
					pass
			return
		if c.role or c.maximized or c.fullscreen or c.tiled or "DESKTOP" in c.types:
			self.send_configure_notify(c)
			return
		x, y, w, h = c.geom
		if ev.value_mask & X.CWX:
			x = ev.x
		if ev.value_mask & X.CWY:
			y = ev.y
		if ev.value_mask & X.CWWidth:
			w = ev.width
		if ev.value_mask & X.CWHeight:
			h = ev.height + c.top()
		if "DOCK" in c.types:
			self.move_resize(c, x, y, w, h)
		else:
			self.move_resize(c, *self.clamp(c, x, y, w, h))
		if ev.value_mask & X.CWStackMode and ev.stack_mode == X.Above and c is self.active:
			self.restack()

	# --- States -------------------------------------------------------------------------------

	def update_net_state(self, c):
		a = self.atoms
		names = []
		if c.maximized:
			names += ["_NET_WM_STATE_MAXIMIZED_VERT", "_NET_WM_STATE_MAXIMIZED_HORZ"]
		if c.fullscreen:
			names.append("_NET_WM_STATE_FULLSCREEN")
		if c.minimized:
			names.append("_NET_WM_STATE_HIDDEN")
		if c.above:
			names.append("_NET_WM_STATE_ABOVE")
		if c.skip_taskbar:
			names.append("_NET_WM_STATE_SKIP_TASKBAR")
		if c.modal:
			names.append("_NET_WM_STATE_MODAL")
		if c.attention:
			names.append("_NET_WM_STATE_DEMANDS_ATTENTION")
		if c is self.active:
			names.append("_NET_WM_STATE_FOCUSED")
		try:
			c.win.change_property(a["_NET_WM_STATE"], Xatom.ATOM, 32, [a[n] for n in names])
		except error.XError:
			pass
		# The title bar's colour (active or not) and its Maximize or Restore button.
		self.draw_frame(c)

	def set_maximized(self, c, on, place=True):
		if c.fixed_size and on:
			return
		if on and not c.maximized and not c.tiled and c.mapped:
			c.restore_geom = c.geom
		c.maximized = on
		c.tiled = None
		if place:
			if not on and c.restore_geom:
				self.move_resize(c, *self.clamp(c, *c.restore_geom))
			else:
				self.place(c)
		self.update_net_state(c)
		self.shell_call("client_changed", c)

	def set_fullscreen(self, c, on):
		if on and not c.fullscreen and not c.maximized and not c.tiled:
			c.restore_geom = c.geom
		c.fullscreen = on
		self.set_frame_extents(c)
		if on or c.maximized or c.tiled:
			self.place(c)
		elif c.restore_geom:
			self.move_resize(c, *self.clamp(c, *c.restore_geom))
		self.update_net_state(c)
		self.draw_frame(c)
		self.restack()

	def tile(self, c, side):
		if c.fixed_size:
			return
		if not c.maximized and not c.tiled:
			c.restore_geom = c.geom
		if c.tiled == side:
			# Again on the same side: back to its own size, as Windows+Left then Windows+Left on
			# one screen does nothing; here it restores.
			self.restore(c)
			return
		c.maximized = False
		c.tiled = side
		self.place(c)
		self.update_net_state(c)

	def restore(self, c):
		"""Windows' Restore: a minimized window shown again, else a maximized or tiled one back to its size."""
		if c.minimized:
			self.unminimize(c)
			self.activate(c)
			return
		if c.maximized or c.tiled or c.fullscreen:
			c.maximized = c.fullscreen = False
			c.tiled = None
			if c.restore_geom:
				self.move_resize(c, *self.clamp(c, *c.restore_geom))
			self.update_net_state(c)
			self.shell_call("client_changed", c)

	def minimize(self, c, refocus=True):
		"""refocus False: several windows minimized at once (Windows+D, M, Home), the focus moved once
		at the end, so that the screen reader doesn't hear each window in between."""
		if c.minimized or c.role:
			return
		for t in [c] + self.transients_of(c):
			if t.minimized:
				continue
			t.minimized = True
			if t.mapped:
				t.ignore_unmaps += 1
				t.win.unmap()
				if t.frame is not None:
					t.frame.unmap()
				t.mapped = False
			self.set_wm_state(t, ICONIC)
			self.update_net_state(t)
		if c in self.mru:
			self.mru.remove(c)
			self.mru.append(c)
		self.shell_call("client_changed", c)
		if refocus and self.active is not None and (self.active is c or self.active.owner() is c):
			self.active = None
			self.focus_fallback()

	def unminimize(self, c):
		for t in [c] + self.transients_of(c):
			if t.minimized:
				self.show(t)
		self.shell_call("client_changed", c)

	def transients_of(self, c):
		out = []
		for t in self.clients.values():
			if t is not c and t.transient_for and t.owner() is c:
				out.append(t)
		return out

	def close(self, c):
		if c.delete_window:
			ev = xevent.ClientMessage(
				window=c.win,
				client_type=self.atoms["WM_PROTOCOLS"],
				data=(32, [self.atoms["WM_DELETE_WINDOW"], X.CurrentTime, 0, 0, 0]),
			)
			c.win.send_event(ev, event_mask=X.NoEventMask)
		else:
			c.win.kill_client()
		self.dpy.flush()

	# --- Focus and stacking -------------------------------------------------------------------

	def activate(self, c, focus=True):
		"""Brings a window to the front and gives it the focus, Windows' SetForegroundWindow: a
		window with a modal dialog gives the focus to the dialog."""
		if c is None:
			return
		if c.minimized:
			self.unminimize(c)
		if c.role is None:
			if self.showing_desktop is not None:
				self.showing_desktop = None
				self.root.change_property(self.atoms["_NET_SHOWING_DESKTOP"], Xatom.CARDINAL, 32, [0])
			# A window that has a dialog open: the dialog it opened last takes the focus.
			dialogs = [t for t in self.transients_of(c) if not t.minimized and t.mapped and t.accepts_focus()]
			if dialogs and focus:
				modal = [t for t in dialogs if t.modal] or dialogs
				target = max(modal, key=lambda t: (self.mru.index(t) * -1 if t in self.mru else -10000, t.created))
				self.raise_client(c)
				c = target
		c.attention = False
		self.raise_client(c)
		if focus:
			self.set_focus(c)
		self.restack()

	def raise_client(self, c):
		owner = c.owner()
		group = [owner] + [t for t in self.stack if t is not owner and t.owner() is owner]
		if c in group:
			group.remove(c)
			if c is not owner:
				group.append(c)
		for t in group:
			if t in self.stack:
				self.stack.remove(t)
				self.stack.append(t)

	def set_focus(self, c):
		prev = self.active
		if c is None:
			self.dpy.set_input_focus(self.check_win, X.RevertToPointerRoot, X.CurrentTime)
			self.active = None
			self.set_active_property(None)
		else:
			if c.input_hint or not c.take_focus:
				c.win.set_input_focus(X.RevertToPointerRoot, X.CurrentTime)
			if c.take_focus:
				ev = xevent.ClientMessage(
					window=c.win,
					client_type=self.atoms["WM_PROTOCOLS"],
					data=(32, [self.atoms["WM_TAKE_FOCUS"], self.time, 0, 0, 0]),
				)
				c.win.send_event(ev, event_mask=X.NoEventMask)
			self.became_active(c)
		if prev is not None and prev is not self.active and prev.id in self.clients:
			self.update_net_state(prev)
			self.grab_buttons(prev)
		self.dpy.flush()

	def became_active(self, c):
		"""The window has the focus, whether it was given it here or took it itself."""
		prev = self.active
		log.debug("active %s", c)
		self.active = c
		if c.role is None:
			if c in self.mru:
				self.mru.remove(c)
			self.mru.insert(0, c)
		elif c.role == "desktop":
			# Win7's Alt+Tab list ends with the desktop; it is in the order like any window.
			if c in self.mru:
				self.mru.remove(c)
			self.mru.insert(0, c)
		self.set_active_property(c)
		self.update_net_state(c)
		self.grab_buttons(c)
		if prev is not c:
			if prev is not None and prev.id in self.clients:
				self.update_net_state(prev)
				self.grab_buttons(prev)
			self.shell_call("active_changed", c, prev)

	def set_active_property(self, c):
		self.root.change_property(
			self.atoms["_NET_ACTIVE_WINDOW"], Xatom.WINDOW, 32, [c.id if c else X.NONE]
		)

	def on_focus_in(self, ev):
		if ev.mode in (X.NotifyGrab, X.NotifyUngrab) or ev.detail in (X.NotifyPointer, X.NotifyInferior):
			return
		c = self.clients.get(ev.window.id)
		if c is not None and c is not self.active and not c.minimized:
			self.became_active(c)
			self.restack()

	def layer(self, c):
		if c.role == "popup":
			return 6
		if c.role == "desktop" or "DESKTOP" in c.types:
			return 0
		if c.fullscreen and c is self.active:
			return 5
		if c.role == "taskbar" or "DOCK" in c.types:
			return 4
		if c.types & {"NOTIFICATION", "SPLASH"}:
			return 4
		if c.above:
			return 3
		return 1

	def restack(self):
		order = [c for c in self.stack if c.mapped]
		others = [c for c in self.clients.values() if c not in self.stack and c.mapped]
		# A dialog stays above its owner whatever was raised after it.
		ordered = []
		for c in order:
			ordered.append(c)
		ordered = others + ordered
		ordered.sort(key=self.layer)  # stable: within a layer the stack order stays
		top_down = list(reversed(ordered))
		prev = None
		for c in top_down:
			try:
				if prev is None:
					c.outer.configure(stack_mode=X.Above)
				else:
					c.outer.configure(sibling=prev.outer, stack_mode=X.Below)
			except error.XError:
				continue
			prev = c
		self.root.change_property(
			self.atoms["_NET_CLIENT_LIST_STACKING"], Xatom.WINDOW, 32, [c.id for c in ordered]
		)
		self.dpy.flush()

	def update_client_list(self):
		ids = [c.id for c in sorted(self.clients.values(), key=lambda c: c.created)]
		self.root.change_property(self.atoms["_NET_CLIENT_LIST"], Xatom.WINDOW, 32, ids)

	def grab_buttons(self, c):
		"""Click to focus: a click on a window without the focus is held, the window activated, and
		the click passed on."""
		try:
			c.outer.ungrab_button(X.AnyButton, X.AnyModifier)
			if c is not self.active and c.role != "taskbar":
				for button in (1, 2, 3):
					c.outer.grab_button(
						button, X.AnyModifier, False, X.ButtonPressMask, X.GrabModeSync, X.GrabModeAsync,
						X.NONE, X.NONE,
					)
		except error.XError:
			pass

	def on_button_press(self, ev):
		if self.drag:
			return
		c = self.clients.get(ev.window.id) or self.frames.get(ev.window.id)
		if c is not None and c is not self.active and c.accepts_focus():
			self.activate(c)
		if c is not None and c.frame is not None and ev.window.id == c.frame.id and 0 <= ev.event_y < c.top():
			# The title bar: the click is the window manager's.
			self.dpy.allow_events(X.AsyncPointer, ev.time)
			self.title_click(c, ev)
		else:
			self.dpy.allow_events(X.ReplayPointer, ev.time)
		self.dpy.flush()

	def title_click(self, c, ev):
		button = frames.button_at(c.geom[2], c.top(), ev.event_x)
		if ev.detail == 1 and button is not None:
			self.pending_title = (c, button)
			return
		if ev.detail == 3:
			self.pending_title = (c, "menu")
			return
		if ev.detail != 1:
			return
		now = time.monotonic()
		if now - c.last_title_click < 0.4:
			c.last_title_click = 0
			self.pending_title = (c, "maximize")
			return
		c.last_title_click = now
		self.drag_start(c, MR_MOVE, ev.root_x, ev.root_y)

	def on_button_release(self, ev):
		if self.drag:
			self.drag_end()
		pending, self.pending_title = self.pending_title, None
		if pending is None:
			return
		c, action = pending
		if c.id not in self.clients:
			return
		if action == "close":
			self.close(c)
		elif action == "minimize":
			self.minimize(c)
		elif action == "maximize":
			if c.maximized or c.tiled:
				self.restore(c)
			else:
				self.set_maximized(c, True)
		elif action == "menu":
			self.shell_call("title_menu", c)

	# --- Window lists for the shell -----------------------------------------------------------

	def taskbar_clients(self):
		return sorted((c for c in self.clients.values() if c.in_taskbar()), key=lambda c: c.created)

	def switch_list(self):
		"""Alt+Tab's windows, most recently active first; the desktop last, as in Windows 7."""
		wins = [c for c in self.mru if c.in_taskbar()]
		wins += [c for c in self.taskbar_clients() if c not in wins]
		desk = self.shell_client("desktop")
		if desk:
			wins.append(desk)
		return wins

	# --- Show desktop, minimize all -----------------------------------------------------------

	def toggle_desktop(self):
		if self.showing_desktop is not None:
			restore = [c for c in self.showing_desktop if c.id in self.clients]
			self.showing_desktop = None
			self.root.change_property(self.atoms["_NET_SHOWING_DESKTOP"], Xatom.CARDINAL, 32, [0])
			for c in reversed(restore):
				self.unminimize(c)
			if restore:
				# The window that was active before.
				self.activate(restore[0])
			return
		self.show_desktop()

	def show_desktop(self):
		shown = [c for c in self.mru if c.role is None and not c.minimized and c.in_taskbar()]
		shown += [c for c in self.taskbar_clients() if not c.minimized and c not in shown]
		for c in shown:
			self.minimize(c, refocus=False)
		self.showing_desktop = shown
		self.root.change_property(self.atoms["_NET_SHOWING_DESKTOP"], Xatom.CARDINAL, 32, [1])
		self.focus_desktop()

	def minimize_all(self):
		for c in self.taskbar_clients():
			self.minimize(c, refocus=False)
		self.focus_desktop()

	def restore_all(self):
		restored = [c for c in self.taskbar_clients() if c.minimized]
		for c in restored:
			self.unminimize(c)
		order = [c for c in self.mru if c in restored] + [c for c in restored if c not in self.mru]
		if order:
			self.activate(order[0])

	def minimize_others(self):
		"""Windows+Home: every window but the active one minimized, then back."""
		if self.minimized_others is not None:
			for c in self.minimized_others:
				if c.id in self.clients:
					self.unminimize(c)
			self.minimized_others = None
			if self.active:
				self.activate(self.active)
			return
		keep = self.active.owner() if self.active else None
		self.minimized_others = [c for c in self.taskbar_clients() if c is not keep and not c.minimized]
		active = self.active
		for c in self.minimized_others:
			self.minimize(c, refocus=False)
		if active and active.id in self.clients:
			self.activate(active)

	def cycle(self, back=False):
		"""Alt+Esc: the active window to the bottom and the next one activated, in stacking order,
		without the task switcher; Alt+Shift+Esc the other way."""
		wins = [c for c in reversed(self.stack) if c.in_taskbar() and not c.minimized]
		if not wins:
			return
		if back:
			self.activate(wins[-1])
			return
		cur = self.active.owner() if self.active else None
		if cur in wins and len(wins) > 1:
			self.stack.remove(cur)
			self.stack.insert(0, cur)
			wins.remove(cur)
		self.activate(wins[0])

	# --- Keyboard move and size (the window menu's Move and Size) -----------------------------

	def keymode_start(self, c, mode):
		if c.maximized or c.tiled or c.fullscreen:
			if mode == "size":
				self.restore(c)
		self.keymode = {"client": c, "mode": mode, "start": c.geom}
		self.root.grab_keyboard(False, X.GrabModeAsync, X.GrabModeAsync, X.CurrentTime)
		self.dpy.flush()

	def keymode_key(self, code, state):
		km = self.keymode
		c = km["client"]
		name = self.keysym(code, state)
		step = 1 if state & CONTROL else 10
		dx = {"Left": -step, "Right": step}.get(name, 0)
		dy = {"Up": -step, "Down": step}.get(name, 0)
		if name in ("Return", "KP_Enter", "space"):
			self.keymode_end(True)
			return
		if name == "Escape":
			self.keymode_end(False)
			return
		if not (dx or dy):
			return
		x, y, w, h = c.geom
		if km["mode"] == "move":
			c.maximized = False
			c.tiled = None
			self.move_resize(c, x + dx, y + dy, w, h)
		else:
			self.move_resize(c, x, y, max(c.min_size[0], w + dx), max(c.min_size[1], h + dy))
		self.update_net_state(c)

	def keymode_end(self, keep):
		km, self.keymode = self.keymode, None
		self.dpy.ungrab_keyboard(X.CurrentTime)
		c = km["client"]
		if not keep and c.id in self.clients:
			self.move_resize(c, *km["start"])
		self.dpy.flush()

	# --- Pointer move and size (_NET_WM_MOVERESIZE: client-side title bars) -------------------

	def drag_start(self, c, direction, px, py):
		self.drag = {"client": c, "dir": direction, "px": px, "py": py, "geom": c.geom, "moved": False}
		self.root.grab_pointer(
			False, X.PointerMotionMask | X.ButtonReleaseMask, X.GrabModeAsync, X.GrabModeAsync, X.NONE, X.NONE,
			X.CurrentTime,
		)
		self.dpy.flush()

	def on_motion(self, ev):
		if not self.drag:
			return
		d = self.drag
		c = d["client"]
		dx, dy = ev.root_x - d["px"], ev.root_y - d["py"]
		if not d["moved"]:
			# A click is not a drag: nothing changes until the pointer has moved a few pixels.
			if abs(dx) < 5 and abs(dy) < 5:
				return
			d["moved"] = True
			if c.maximized or c.tiled:
				# Dragging a maximized window restores it, under the pointer, as on Windows.
				rx, ry, rw, rh = c.restore_geom or c.geom
				c.maximized = False
				c.tiled = None
				nx = d["px"] - rw // 2
				d["geom"] = (nx, c.geom[1], rw, rh)
				self.move_resize(c, nx, c.geom[1], rw, rh)
				self.update_net_state(c)
		x, y, w, h = d["geom"]
		direction = d["dir"]
		if direction == MR_MOVE:
			self.move_resize(c, x + dx, y + dy, w, h)
			return
		# 0 top-left, 1 top, 2 top-right, 3 right, 4 bottom-right, 5 bottom, 6 bottom-left, 7 left.
		if direction in (2, 3, 4):
			w += dx
		if direction in (0, 6, 7):
			x, w = x + dx, w - dx
		if direction in (4, 5, 6):
			h += dy
		if direction in (0, 1, 2):
			y, h = y + dy, h - dy
		self.move_resize(c, x, y, max(c.min_size[0], w), max(c.min_size[1], h))

	def drag_end(self):
		self.drag = None
		self.dpy.ungrab_pointer(X.CurrentTime)
		self.dpy.flush()

	# --- Events -------------------------------------------------------------------------------

	def shell_call(self, name, *args):
		if self.shell is None:
			return
		try:
			getattr(self.shell, "on_" + name.replace("-", "_"))(*args)
		except Exception:  # noqa: BLE001
			log.exception("shell %s", name)

	def process_events(self):
		while self.dpy.pending_events():
			ev = self.dpy.next_event()
			t = getattr(ev, "time", None)
			if t:
				self.time = t
			try:
				self.handle(ev)
			except error.XError:
				log.debug("X error handling %s", ev.__class__.__name__, exc_info=True)
			except Exception:  # noqa: BLE001
				log.exception("handling %s", ev.__class__.__name__)
		self.dpy.flush()

	def handle(self, ev):
		t = ev.type
		if t == X.MapRequest:
			c = self.clients.get(ev.window.id)
			if c is None:
				self.manage(ev.window)
			else:
				self.unminimize(c)
				self.activate(c)
		elif t == X.UnmapNotify:
			c = self.clients.get(ev.window.id)
			if c is None:
				return
			if c.ignore_unmaps > 0 and not ev.send_event:
				c.ignore_unmaps -= 1
				return
			c.mapped = False
			self.unmanage(c)
		elif t == X.DestroyNotify:
			self.tray_icon_ids.discard(ev.window.id)
			c = self.clients.get(ev.window.id)
			if c is not None:
				self.unmanage(c, destroyed=True)
		elif t == X.ConfigureRequest:
			self.on_configure_request(ev)
		elif t == X.ConfigureNotify:
			if ev.window.id == self.root.id:
				self.on_root_configure(ev)
		elif t == X.PropertyNotify:
			self.on_property(ev)
		elif t == X.ClientMessage:
			self.on_client_message(ev)
		elif getattr(ev, "evtype", None) in (xinput.RawKeyPress, xinput.RawKeyRelease):
			data = ev.data
			if isinstance(data, (bytes, bytearray)):
				# python-xlib leaves raw events unparsed: deviceid, time, detail (the key), sourceid.
				_device, _time, code, _source = struct.unpack_from("=HIIH", data, 0)
			else:
				code = data.detail
			self.on_raw_key(code, ev.evtype == xinput.RawKeyRelease)
		elif t == X.KeyPress:
			self.on_key_press(ev)
		elif t == X.KeyRelease:
			self.on_key_release(ev)
		elif t == X.ButtonPress:
			self.on_button_press(ev)
		elif t == X.ButtonRelease:
			self.on_button_release(ev)
		elif t == X.Expose:
			if ev.count == 0 and ev.window.id in self.frames:
				self.draw_frame(self.frames[ev.window.id])
		elif t == X.MotionNotify:
			self.on_motion(ev)
		elif t == X.FocusIn:
			self.on_focus_in(ev)
		elif t == X.MappingNotify:
			if ev.request in (X.MappingKeyboard, X.MappingModifier):
				log.debug("keyboard mapping changed")
				self.dpy.refresh_keyboard_mapping(ev)
				self.grab_keys()

	def on_property(self, ev):
		if ev.window.id == self.root.id:
			return
		if ev.window.id in self.tray_icon_ids:
			if self.atom_name(ev.atom) in ("_NET_WM_NAME", "WM_NAME"):
				self.shell_call("tray_title", ev.window.id, self.window_title(ev.window))
			return
		c = self.clients.get(ev.window.id)
		if c is None:
			return
		name = self.atom_name(ev.atom)
		if name in ("_NET_WM_NAME", "WM_NAME"):
			old = c.title
			self.read_title(c)
			if c.title != old:
				self.draw_frame(c)
				self.shell_call("title_changed", c)
		elif name in ("WM_HINTS", "WM_NORMAL_HINTS"):
			attention = c.attention
			self.read_hints(c)
			if c.attention != attention:
				self.update_net_state(c)
				self.shell_call("client_changed", c)
		elif name == "WM_TRANSIENT_FOR":
			self.read_transient(c)
			self.shell_call("clients_changed")
		elif name in ("_NET_WM_STRUT", "_NET_WM_STRUT_PARTIAL"):
			self.read_strut(c)
			self.update_geometry_properties()
			self.relayout()
		elif name == "WM_PROTOCOLS":
			self.read_protocols(c)
		elif name == "_NET_WM_WINDOW_TYPE":
			self.read_types(c)

	def on_client_message(self, ev):
		a = self.atoms
		ctype = ev.client_type
		data = ev.data[1]
		if ctype == a["_NET_SHOWING_DESKTOP"]:
			if bool(data[0]) != (self.showing_desktop is not None):
				self.toggle_desktop()
			return
		if ctype == a["_NET_SYSTEM_TRAY_OPCODE"] and getattr(self, "tray_win", None) and ev.window.id == self.tray_win.id:
			if data[1] == 0:  # SYSTEM_TRAY_REQUEST_DOCK
				icon = self.dpy.create_resource_object("window", data[2])
				# Its title can come after it docks (GtkStatusIcon's set_title): followed.
				try:
					icon.change_attributes(event_mask=X.PropertyChangeMask | X.StructureNotifyMask)
				except error.XError:
					pass
				self.tray_icon_ids.add(data[2])
				self.shell_call("tray_dock", data[2], self.window_title(icon))
			return
		if ctype == a["_NET_REQUEST_FRAME_EXTENTS"] and ev.window.id not in self.clients:
			# Asked before the window is shown: the title bar it will most likely get.
			ev.window.change_property(a["_NET_FRAME_EXTENTS"], Xatom.CARDINAL, 32, [0, 0, self.title_height, 0])
			return
		c = self.clients.get(ev.window.id)
		if c is None:
			return
		if ctype == a["_NET_ACTIVE_WINDOW"]:
			self.activate(c)
		elif ctype == a["_NET_CLOSE_WINDOW"]:
			self.close(c)
		elif ctype == a["WM_CHANGE_STATE"]:
			if data[0] == ICONIC:
				self.minimize(c)
		elif ctype == a["_NET_WM_STATE"]:
			action = data[0]
			props = {self.atom_name(p) for p in data[1:3] if p}

			def want(cur):
				return {0: False, 1: True, 2: not cur}.get(action, cur)

			if props & {"_NET_WM_STATE_MAXIMIZED_VERT", "_NET_WM_STATE_MAXIMIZED_HORZ"}:
				self.set_maximized(c, want(c.maximized))
			if "_NET_WM_STATE_FULLSCREEN" in props:
				self.set_fullscreen(c, want(c.fullscreen))
			if "_NET_WM_STATE_ABOVE" in props:
				c.above = want(c.above)
				self.restack()
			if "_NET_WM_STATE_SKIP_TASKBAR" in props:
				c.skip_taskbar = want(c.skip_taskbar)
				self.shell_call("clients_changed")
			if "_NET_WM_STATE_DEMANDS_ATTENTION" in props:
				c.attention = want(c.attention) and c is not self.active
				self.shell_call("client_changed", c)
			if "_NET_WM_STATE_MODAL" in props:
				c.modal = want(c.modal)
			if "_NET_WM_STATE_HIDDEN" in props:
				pass
			self.update_net_state(c)
		elif ctype == a["_NET_MOVERESIZE_WINDOW"]:
			flags = data[0]
			x, y, w, h = c.geom
			if flags & (1 << 8):
				x = data[1]
			if flags & (1 << 9):
				y = data[2]
			if flags & (1 << 10):
				w = data[3]
			if flags & (1 << 11):
				h = data[4]
			if not (c.maximized or c.fullscreen or c.role):
				self.move_resize(c, *self.clamp(c, x, y, w, h))
		elif ctype == a["_NET_WM_MOVERESIZE"]:
			direction = data[2]
			if direction == MR_CANCEL:
				if self.drag:
					self.drag_end()
			elif direction == MR_MOVE_KEYBOARD:
				self.keymode_start(c, "move")
			elif direction == MR_SIZE_KEYBOARD:
				self.keymode_start(c, "size")
			elif 0 <= direction <= MR_MOVE and not c.role:
				self.drag_start(c, direction, data[0], data[1])
		elif ctype == a["_NET_REQUEST_FRAME_EXTENTS"]:
			self.set_frame_extents(c)
		elif ctype == a["_NET_RESTACK_WINDOW"]:
			self.raise_client(c)
			self.restack()
