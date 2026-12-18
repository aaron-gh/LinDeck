"""Windows+L's lock screen and Ctrl+Alt+Delete's security dialog, as in Windows XP.

The Linux user has no password unless one is set (Change Password): without one, Enter unlocks, as
Windows does for an account without a password. With one, the password is checked by unix_chkpwd,
PAM's helper."""

import datetime
import logging
import os
import pwd
import subprocess

from gi.repository import Gdk, GLib, Gtk

from . import ui
from .ui import Atk

log = logging.getLogger("lindeck-wm")


def user_name():
	return pwd.getpwuid(os.getuid()).pw_name


def has_password(user):
	"""Whether the account has a password: its /etc/shadow entry (readable in LinDeck's installations,
	whose files belong to the app's user) has one."""
	try:
		with open("/etc/shadow", encoding="utf-8") as f:
			for line in f:
				parts = line.split(":")
				if parts[0] == user:
					return parts[1] not in ("", "!", "*", "!!") and not parts[1].startswith("!")
	except OSError:
		pass
	return False


def check_password(user, password):
	for helper in ("/usr/bin/unix_chkpwd", "/usr/sbin/unix_chkpwd", "/sbin/unix_chkpwd"):
		if os.path.exists(helper):
			try:
				r = subprocess.run([helper, user, "nonull"], input=password.encode() + b"\0", timeout=10,
								   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
				return r.returncode == 0
			except (OSError, subprocess.SubprocessError):
				break
	log.warning("unix_chkpwd is not available: the password is not checked")
	return True


def set_password(user, password):
	"""Sets the password with chpasswd through sudo (LinDeck's user has sudo without a password); an
	empty password removes it. Returns an error message or None."""
	try:
		if password:
			r = subprocess.run(["sudo", "-n", "chpasswd"], input=f"{user}:{password}\n".encode(), timeout=30,
							   capture_output=True)
		else:
			r = subprocess.run(["sudo", "-n", "passwd", "-d", user], timeout=30, capture_output=True)
	except (OSError, subprocess.SubprocessError) as e:
		return str(e)
	if r.returncode != 0:
		return (r.stderr.decode(errors="replace").strip() or "The password could not be changed.")
	return None


class LockScreen:
	"""A window over the whole screen that takes every key until it is unlocked."""

	def __init__(self, shell):
		self.shell = shell
		self.locked = False
		self.win = Gtk.Window(type=Gtk.WindowType.TOPLEVEL, title="Computer Locked")
		self.win.set_decorated(False)
		self.win.set_skip_taskbar_hint(True)
		self.win.get_style_context().add_class("lindeck-desktop")
		ui.acc(self.win, name="Computer Locked", role=Atk.Role.DIALOG)
		self.win.connect("delete-event", lambda *_: True)
		self.win.connect("key-press-event", self.on_key)
		box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
		box.set_halign(Gtk.Align.CENTER)
		box.set_valign(Gtk.Align.CENTER)
		self.win.add(box)
		self.title = Gtk.Label()
		self.title.set_markup("<big><b>This computer is locked.</b></big>")
		self.text = Gtk.Label(wrap=True, max_width_chars=50, justify=Gtk.Justification.CENTER)
		self.password = Gtk.Entry(visibility=False, activates_default=False)
		self.password.connect("activate", lambda *_: self.unlock())
		self.password_label = Gtk.Label(label="_Password:", use_underline=True, mnemonic_widget=self.password)
		self.error = Gtk.Label()
		self.button = Gtk.Button(label="_Unlock", use_underline=True)
		self.button.connect("clicked", lambda *_: self.unlock())
		for w in (self.title, self.text, self.password_label, self.password, self.error, self.button):
			box.add(w)
		self.xid = ui.xid(self.win)
		shell.wm.register_shell_window(self.xid, "popup")
		shell.popup_geometry[self.xid] = lambda work, screen: (0, 0, screen[0], screen[1])
		self.win.connect("map-event", lambda *_: GLib.timeout_add(150, self.grab) and False)

	def lock(self):
		if self.locked:
			self.shell.activate_shell_window(self.win)
			return
		self.locked = True
		self.user = user_name()
		self.needs_password = has_password(self.user)
		since = datetime.datetime.now().strftime("%x %I:%M %p")
		self.text.set_text(f"Locked by {self.user} on {since}. "
						   + ("Type the password and press Enter to unlock." if self.needs_password
							  else "Press Enter to unlock."))
		self.error.set_text("")
		self.password.set_text("")
		self.win.show_all()
		self.password.set_visible(self.needs_password)
		self.password_label.set_visible(self.needs_password)
		(self.password if self.needs_password else self.button).grab_focus()
		self.shell.activate_shell_window(self.win)

	def grab(self):
		"""Every key and click to the lock screen: the window manager's shortcuts too."""
		if not self.locked or self.win.get_window() is None:
			return False
		seat = Gdk.Display.get_default().get_default_seat()
		status = seat.grab(self.win.get_window(), Gdk.SeatCapabilities.ALL, True, None, None, None, None)
		if status != Gdk.GrabStatus.SUCCESS:
			# Another program holds the keyboard for a moment: again shortly.
			GLib.timeout_add(300, self.grab)
		return False

	def unlock(self):
		if self.needs_password and not check_password(self.user, self.password.get_text()):
			self.error.set_text("The password is incorrect. Please retype your password.")
			ui.acc(self.error, name=self.error.get_text())
			self.password.set_text("")
			self.password.grab_focus()
			return
		Gdk.Display.get_default().get_default_seat().ungrab()
		self.locked = False
		self.win.hide()
		self.shell.wm.focus_fallback()

	def on_key(self, win, event):
		name = Gdk.keyval_name(event.keyval)
		ctrl_alt = event.state & Gdk.ModifierType.CONTROL_MASK and event.state & Gdk.ModifierType.MOD1_MASK
		if name in ("Delete", "KP_Delete") and ctrl_alt:
			(self.password if self.needs_password else self.button).grab_focus()
			return True
		return False


class SecurityDialog:
	"""Ctrl+Alt+Delete: Lock Computer, Log Off, Shut Down, Change Password, Task Manager."""

	def __init__(self, shell):
		self.shell = shell
		self.dialog = None

	def show(self):
		if self.dialog is not None:
			self.shell.activate_shell_window(self.dialog)
			return
		d = Gtk.Dialog(title="LinDeck Security")
		d.set_resizable(False)
		box = d.get_content_area()
		box.set_border_width(12)
		box.set_spacing(8)
		info = Gtk.Label(xalign=0)
		info.set_markup(f"<b>Logon Information</b>\nYou are logged on as {GLib.markup_escape_text(user_name())}.")
		info.set_can_focus(True)
		info.set_selectable(True)
		box.add(info)
		grid = Gtk.Grid(column_spacing=8, row_spacing=8, column_homogeneous=True)
		box.add(grid)
		actions = [
			("_Lock Computer", self.shell.lock),
			("Log _Off...", self.log_off),
			("_Shut Down...", self.shell.shutdown_dialog.show),
			("_Change Password...", self.change_password),
			("_Task Manager", lambda: self.shell.on_binding("task-manager-only")),
			("Cancel", lambda: None),
		]
		first = None
		for i, (label, action) in enumerate(actions):
			b = Gtk.Button(label=label, use_underline=True)
			b.connect("clicked", self.on_action, action)
			grid.attach(b, i % 3, i // 3, 1, 1)
			first = first or b
		d.connect("key-press-event", lambda _d, ev: Gdk.keyval_name(ev.keyval) == "Escape" and (self.close() or True))
		d.connect("delete-event", lambda *_: self.close() or True)
		self.dialog = d
		d.show_all()
		first.grab_focus()
		self.shell.activate_shell_window(d)

	def close(self):
		if self.dialog is not None:
			self.dialog.destroy()
			self.dialog = None

	def on_action(self, _button, action):
		self.close()
		GLib.idle_add(lambda: (action(), False)[1])

	def log_off(self):
		d = Gtk.MessageDialog(modal=True, message_type=Gtk.MessageType.QUESTION, buttons=Gtk.ButtonsType.NONE,
							  text="Are you sure you want to log off?")
		d.set_title("Log Off LinDeck")
		d.format_secondary_text("Logging off ends your session and closes all programs, as Shut Down does.")
		d.add_button("_Log Off", Gtk.ResponseType.OK)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(Gtk.ResponseType.OK)
		r = d.run()
		d.destroy()
		if r == Gtk.ResponseType.OK:
			self.shell.shut_down("shutdown")

	def change_password(self):
		change_password_dialog(None)


def change_password_dialog(parent):
	"""Change Password, from Ctrl+Alt+Delete and from User Accounts."""
	user = user_name()
	d = Gtk.Dialog(title="Change Password", transient_for=parent, modal=True)
	d.add_button("OK", Gtk.ResponseType.OK)
	d.add_button("Cancel", Gtk.ResponseType.CANCEL)
	d.set_default_response(Gtk.ResponseType.OK)
	grid = Gtk.Grid(column_spacing=8, row_spacing=8, border_width=12)
	d.get_content_area().add(grid)
	entries = []
	rows = [("_User name:", None)]
	if has_password(user):
		rows.append(("_Old Password:", "old"))
	rows += [("_New Password:", "new"), ("_Confirm New Password:", "confirm")]
	fields = {}
	for i, (label, key) in enumerate(rows):
		if key is None:
			w = Gtk.Entry(text=user, editable=False)
		else:
			w = Gtk.Entry(visibility=False, activates_default=True)
			fields[key] = w
			entries.append(w)
		grid.attach(Gtk.Label(label=label, use_underline=True, mnemonic_widget=w, xalign=0), 0, i, 1, 1)
		grid.attach(w, 1, i, 1, 1)
	note = Gtk.Label(label="Leave the new password empty to remove the password.", xalign=0, wrap=True)
	grid.attach(note, 0, len(rows), 2, 1)
	d.show_all()
	entries[0].grab_focus()
	while d.run() == Gtk.ResponseType.OK:
		message = None
		if "old" in fields and not check_password(user, fields["old"].get_text()):
			message = "The password is incorrect. Please retype your password."
		elif fields["new"].get_text() != fields["confirm"].get_text():
			message = "The passwords you typed do not match. Type the new password in both text boxes."
		else:
			message = set_password(user, fields["new"].get_text())
			if message is None:
				m = Gtk.MessageDialog(transient_for=d, modal=True, message_type=Gtk.MessageType.INFO,
									  buttons=Gtk.ButtonsType.OK, text="Your password has been changed.")
				m.set_title("Change Password")
				m.run()
				m.destroy()
				break
		m = Gtk.MessageDialog(transient_for=d, modal=True, message_type=Gtk.MessageType.ERROR,
							  buttons=Gtk.ButtonsType.OK, text=message)
		m.set_title("Change Password")
		m.run()
		m.destroy()
	d.destroy()
