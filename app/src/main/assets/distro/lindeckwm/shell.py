"""The shell: what the window manager shows and the keys it takes, as Windows XP and 7 have them."""

import configparser
import logging
import os

from gi.repository import Gdk, GLib, Gtk

from . import apps, dialogs, settings, ui
from .appearance import Appearance
from .notify import NotificationServer
from .security import LockScreen, SecurityDialog
from .desktop import Desktop
from .startmenu import StartMenu
from .switcher import Switcher
from .taskbar import Taskbar
from .tray import Clock, Volume
from .trayicons import TrayIcons

log = logging.getLogger("lindeck-wm")

#: Exit status for Restart, with RESTART_FILE: LinDeck (SessionService) starts the session again.
RESTART_STATUS = 3
#: LinDeck reads it from the installation's /tmp after the session ends: proot does not always pass
#: the desktop's exit status on.
RESTART_FILE = "/tmp/lindeck-restart"


class Settings:
	"""The settings the shell reads itself (settings.py's file); appearance.py applies the others."""

	def __init__(self):
		self.reload(settings.load())

	def reload(self, cp):
		self.maximize_new = settings.get_bool(cp, "general", "maximize_new_windows")
		try:
			self.scale = float(cp.get("general", "scale", fallback="0") or 0)
		except ValueError:
			self.scale = 0


class Shell:
	def __init__(self, wm):
		self.wm = wm
		self.settings = Settings()
		self.popup_geometry = {}
		self.exit_status = 0
		self.closing = None
		ui.setup_css()
		# The desktop first: a screen reader that looks for this program's window among its top-level
		# windows (LINDA, as the focus leaves for a moment while a shortcut's key is grabbed) finds the
		# desktop, which has the focus then, rather than the taskbar.
		self.desktop = Desktop(self)
		self.taskbar = Taskbar(self)
		self.taskbar_xid = ui.xid(self.taskbar.win)
		wm.register_shell_window(self.taskbar_xid, "taskbar")
		self.volume = Volume(self)
		self.clock = Clock(self)
		self.taskbar.add_tray(self.volume.button)
		self.taskbar.add_tray(self.clock.button)
		self.tray_icons = TrayIcons(self, self.taskbar)
		self.start_menu = StartMenu(self)
		self.switcher = Switcher(self)
		self.run = dialogs.RunDialog(self)
		self.shutdown_dialog = dialogs.ShutDownDialog(self)
		self.lock_screen = LockScreen(self)
		self.security = SecurityDialog(self)
		self.desktop_css = Gtk.CssProvider()
		Gtk.StyleContext.add_provider_for_screen(Gdk.Screen.get_default(), self.desktop_css,
												 Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION + 1)
		self.appearance = Appearance(wm, self)
		self.notifications = NotificationServer(self)
		wm.title_height = self.scale(26)
		wm.set_taskbar_height(self.taskbar.height)

	def scale(self, px):
		s = self.settings.scale
		if not s:
			h = self.wm.height
			s = 1.0 if h <= 1200 else h / 1080
		return int(px * s)

	def show(self):
		self.desktop.win.show_all()
		self.taskbar.win.show_all()
		# show_all shows what the settings hide.
		self.on_settings_changed(self.appearance.cfg)

	def quit(self):
		if self.exit_status == RESTART_STATUS:
			try:
				open(RESTART_FILE, "w").close()
			except OSError:
				log.warning("Cannot write %s", RESTART_FILE)
		Gtk.main_quit()

	# --- Window geometry the window manager asks for ------------------------------------------

	def geometry_for(self, role, client, work, screen):
		if role == "taskbar":
			return 0, screen[1] - self.taskbar.height, screen[0], self.taskbar.height
		fn = self.popup_geometry.get(client.id)
		if fn is not None:
			return fn(work, screen)
		return None

	def activate_shell_window(self, gtk_window):
		"""The focus to one of the shell's windows once the window manager manages it."""
		gdk = gtk_window.get_window()
		if gdk is None:
			return
		c = self.wm.clients.get(gdk.get_xid())
		if c is not None:
			self.wm.place(c)
			self.wm.activate(c)
		# Otherwise it is being mapped: the window manager gives it the focus as it manages it.

	# --- Window manager events ----------------------------------------------------------------

	def on_clients_changed(self):
		self.taskbar.update_clients()

	def on_client_changed(self, c):
		self.taskbar.update_button(c)

	def on_title_changed(self, c):
		self.taskbar.update_button(c)

	def on_active_changed(self, c, prev):
		if self.lock_screen.locked and (c is None or c.id != self.lock_screen.xid):
			# Nothing takes the focus from the lock screen.
			GLib.idle_add(lambda: (self.lock_screen.locked and self.activate_shell_window(self.lock_screen.win), False)[1])
		for x in (c, prev):
			if x is not None:
				self.taskbar.update_button(x)
		if c is None or c.role != "taskbar":
			self.taskbar.win.set_focus(None)
		# The shell's popups close when another window takes the focus.
		for popup in (self.start_menu, self.volume, self.clock):
			gdk = popup.win.get_window()
			if popup.visible() and (c is None or gdk is None or c.id != gdk.get_xid()):
				popup.hide()
		if self.switcher.active and (c is None or c.id != self.switcher.xid):
			self.switcher.close()
		if c is not None and c.role == "desktop":
			self.desktop.focus()

	def on_tray_dock(self, xid, title):
		self.tray_icons.dock(xid, title)

	def on_tray_title(self, xid, title):
		self.tray_icons.retitle(xid, title)

	def on_settings_changed(self, cp):
		"""The Control Panel saved its settings (appearance.py applies the rest)."""
		self.settings.reload(cp)
		tb = self.taskbar
		tb.quick.box.set_visible(settings.get_bool(cp, "taskbar", "show_quick_launch"))
		self.clock.button.set_visible(settings.get_bool(cp, "taskbar", "show_clock"))
		self.volume.button.set_visible(settings.get_bool(cp, "taskbar", "show_volume"))
		colour = cp.get("display", "desktop_color", fallback="#2a5d8f")
		if not settings.get_bool(cp, "accessibility", "high_contrast"):
			self.desktop_css.load_from_data(
				f".lindeck-desktop, .lindeck-desktop list, .lindeck-desktop row {{ background: {colour}; }}".encode())
		else:
			self.desktop_css.load_from_data(
				b".lindeck-desktop, .lindeck-desktop list, .lindeck-desktop row { background: #000000; }")

	def on_raw_key(self, code, up):
		self.appearance.on_raw_key(code, up)

	def on_title_menu(self, c):
		self.window_menu(c)

	def on_screen_changed(self, w, h):
		pass

	def on_binding(self, action):
		if self.lock_screen.locked:
			# Locked: Ctrl+Alt+Delete is the only key, and it goes to the lock screen.
			self.lock_screen.lock()
			return
		if action == "security":
			self.start_menu.hide()
			self.security.show()
		elif action == "start":
			self.toggle_start_menu()
		elif action in ("switch", "switch-back"):
			self.switcher.begin(back=action == "switch-back", hold="alt")
		elif action in ("switch-sticky", "switch-sticky-back"):
			self.switcher.begin(back=action.endswith("back"), hold=None)
		elif action in ("cycle", "cycle-back"):
			self.wm.cycle(back=action == "cycle-back")
		elif action == "close":
			self.alt_f4()
		elif action == "window-menu":
			c = self.wm.active
			if c is not None and c.role is None:
				self.window_menu(c)
		elif action in ("task-manager", "task-manager-only"):
			self.run_first(["lindeck-taskmgr"])
		elif action == "terminal":
			self.run_first(["lindeck-cmd"], ["xterm"])
		elif action in ("volume-up", "volume-down", "volume-mute"):
			self.volume_key(action)
		elif action in ("screenshot", "screenshot-window"):
			self.screenshot(action == "screenshot-window")

	def on_super_key(self, name, mods):
		"""A key pressed with a Windows key held."""
		if self.lock_screen.locked:
			return
		shift = bool(mods & 1)
		ctrl = bool(mods & 4)
		c = self.wm.active
		app_window = c if c is not None and c.role is None else None
		key = name.lower() if len(name) == 1 else name
		if key == "d":
			self.wm.toggle_desktop()
		elif key == "m":
			if shift:
				self.wm.restore_all()
			else:
				self.wm.minimize_all()
		elif key == "home":
			self.wm.minimize_others()
		elif key == "e":
			self.open_location("computer:///")
		elif key == "r":
			self.run_dialog()
		elif key == "f" or key == "s":
			self.run_first(["lindeck-explorer", "--search"])
		elif key == "b":
			self.taskbar.focus_tray()
		elif key == "t":
			self.taskbar.focus_running(back=shift)
		elif key in "1234567890" and len(key) == 1:
			self.taskbar.number(10 if key == "0" else int(key), shift=shift, ctrl=ctrl)
		elif key == "Tab":
			self.wm.release_super()
			# Ctrl+Windows+Tab: the switcher stays open until Enter.
			self.switcher.begin(back=shift, hold=None if ctrl else "super")
		elif key == "Up" and app_window:
			self.wm.set_maximized(app_window, True)
		elif key == "Down" and app_window:
			if app_window.maximized or app_window.tiled:
				self.wm.restore(app_window)
			else:
				self.wm.minimize(app_window)
		elif key in ("Left", "Right") and app_window:
			self.wm.tile(app_window, key.lower())
		elif key in ("Pause", "Break"):
			self.run_first(["lindeck-control", "system"])
		elif key == "u":
			self.run_first(["lindeck-control", "accessibility"])
		elif key == "i":
			self.control_panel()
		elif key == "l":
			self.lock()

	# --- Actions ------------------------------------------------------------------------------

	def lock(self):
		"""Windows+L, Lock Computer."""
		self.start_menu.hide()
		if self.switcher.active:
			self.switcher.close()
		self.wm.release_super() if self.wm.super_down is not None else None
		self.lock_screen.lock()

	def toggle_start_menu(self):
		if self.lock_screen.locked:
			return
		if self.switcher.active:
			return
		if self.start_menu.visible():
			self.start_menu.hide()
		else:
			self.start_menu.show()

	def run_dialog(self):
		self.run.show()

	def launch(self, app):
		self.start_menu.recent.add(app.get_id())
		apps.launch(app)

	def after_launch(self, close):
		"""close() once the started program's window has the focus, or after six seconds: the Start menu
		and the Run dialog stay until then, so that the focus goes from them to the new window and not
		through the desktop, which the screen reader would announce."""
		started = __import__("time").monotonic()

		def check():
			c = self.wm.active
			elapsed = __import__("time").monotonic() - started
			if (c is not None and c.role is None and c.created >= started) or elapsed > 6:
				close()
				return False
			return True

		GLib.timeout_add(150, check)

	def open_location(self, location):
		if location.startswith("computer:") or os.path.isdir(os.path.expanduser(location)) or location.startswith(
			("trash:", "file:")
		):
			if GLib.find_program_in_path("lindeck-explorer"):
				apps.run_argv(["lindeck-explorer", location])
				return
		apps.open_location(location)

	def control_panel(self):
		self.run_first(["lindeck-control"])

	def volume_key(self, action):
		"""The keyboard's volume keys, on the default output."""
		import subprocess

		args = {"volume-up": ["set-sink-volume", "@DEFAULT_SINK@", "+5%"],
				"volume-down": ["set-sink-volume", "@DEFAULT_SINK@", "-5%"],
				"volume-mute": ["set-sink-mute", "@DEFAULT_SINK@", "toggle"]}[action]
		try:
			subprocess.run(["pactl", *args], timeout=3, capture_output=True)
		except (OSError, subprocess.SubprocessError):
			pass

	def screenshot(self, window_only):
		"""Print Screen: the screen to the clipboard; Alt+Print Screen the active window, as Windows does."""
		root = Gdk.get_default_root_window()
		x, y, w, h = 0, 0, root.get_width(), root.get_height()
		c = self.wm.active
		if window_only and c is not None and c.role is None:
			x, y, w, h = c.geom
		pixbuf = Gdk.pixbuf_get_from_window(root, x, y, w, h)
		if pixbuf is not None:
			Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).set_image(pixbuf)

	def run_first(self, *argvs):
		for argv in argvs:
			if GLib.find_program_in_path(argv[0]):
				apps.run_argv(argv)
				return True
		return False

	def alt_f4(self):
		c = self.wm.active
		if c is None or c.role in ("desktop", "taskbar"):
			self.shutdown_dialog.show()
		elif c.role == "popup":
			for popup in (self.start_menu, self.volume, self.clock):
				if popup.visible():
					popup.hide()
		else:
			self.wm.close(c)

	def window_menu(self, c, widget=None):
		"""Alt+Space: the window's menu, as Windows' system menu."""
		menu = Gtk.Menu()
		normal = not (c.maximized or c.tiled or c.fullscreen) and not c.minimized
		ui.menu_item(menu, "_Restore", self.wm.restore, c, sensitive=not normal)
		ui.menu_item(menu, "_Move", self.keymode, c, "move", sensitive=not c.minimized)
		ui.menu_item(menu, "_Size", self.keymode, c, "size", sensitive=not c.minimized and not c.fixed_size)
		ui.menu_item(menu, "Mi_nimize", self.wm.minimize, c, sensitive=not c.minimized)
		ui.menu_item(menu, "Ma_ximize", self.wm.set_maximized, c, True, sensitive=not c.maximized and not c.fixed_size)
		menu.append(Gtk.SeparatorMenuItem())
		item = ui.menu_item(menu, "_Close", self.wm.close, c)
		key, mods = Gtk.accelerator_parse("<Alt>F4")
		item.get_child().set_accel(key, mods)
		ui.popup_menu(menu, widget)

	def keymode(self, c, mode):
		GLib.idle_add(lambda: (self.wm.activate(c), self.wm.keymode_start(c, mode), False)[2])

	# --- Shut down ----------------------------------------------------------------------------

	def shut_down(self, choice):
		"""Closes every window as Windows does when it shuts down, then ends the session. A program
		that keeps a window open (to ask about unsaved work) stops it, after a question."""
		self.start_menu.hide()
		self.exit_status = RESTART_STATUS if choice == "restart" else 0
		windows = self.wm.taskbar_clients()
		for c in windows:
			self.wm.close(c)
		self.closing = GLib.get_monotonic_time()
		GLib.timeout_add(250, self.wait_for_windows)

	def wait_for_windows(self):
		left = self.wm.taskbar_clients()
		if not left:
			self.quit()
			return False
		if GLib.get_monotonic_time() - self.closing < 5_000_000:
			return True
		names = "\n".join(c.name for c in left)
		d = Gtk.MessageDialog(
			modal=True, message_type=Gtk.MessageType.WARNING, buttons=Gtk.ButtonsType.NONE,
			text="These programs are still open:",
		)
		d.set_title("Shut Down")
		d.format_secondary_text(names + "\n\nTo save your work, cancel and close these programs.")
		d.add_button("Shut down _anyway", 1)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(Gtk.ResponseType.CANCEL)
		r = d.run()
		d.destroy()
		if r == 1:
			self.quit()
		else:
			self.exit_status = 0
			if left[0].id in self.wm.clients:
				self.wm.activate(left[0])
		return False
