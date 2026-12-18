"""The Run dialog (Windows+R) and the Shut Down dialog (Alt+F4 on the desktop)."""

import os

from gi.repository import Gdk, Gtk

from . import apps


class RunDialog:
	def __init__(self, shell):
		self.shell = shell
		self.dialog = None
		self.path = os.path.join(apps.config_dir(), "run-history")

	def history(self):
		try:
			with open(self.path, encoding="utf-8") as f:
				return [line.rstrip("\n") for line in f if line.strip()]
		except OSError:
			return []

	def remember(self, text):
		items = [text] + [h for h in self.history() if h != text]
		try:
			with open(self.path, "w", encoding="utf-8") as f:
				f.write("\n".join(items[:26]) + "\n")
		except OSError:
			pass

	def show(self):
		if self.dialog is not None:
			self.shell.activate_shell_window(self.dialog)
			return
		d = Gtk.Dialog(title="Run")
		d.set_resizable(False)
		d.set_icon_name("system-run")
		d.add_button("OK", Gtk.ResponseType.OK)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.add_button("_Browse...", 1)
		d.set_default_response(Gtk.ResponseType.OK)
		box = d.get_content_area()
		box.set_spacing(10)
		box.set_border_width(12)
		top = Gtk.Box(spacing=12)
		top.add(Gtk.Image.new_from_icon_name("system-run", Gtk.IconSize.DIALOG))
		text = Gtk.Label(
			label="Type the name of a program, folder, document, or Internet resource, and LinDeck will open it for you.",
			wrap=True, max_width_chars=45, xalign=0,
		)
		top.add(text)
		box.add(top)
		row = Gtk.Box(spacing=8)
		combo = Gtk.ComboBoxText.new_with_entry()
		for h in self.history():
			combo.append_text(h)
		entry = combo.get_child()
		entry.set_activates_default(True)
		hist = self.history()
		if hist:
			entry.set_text(hist[0])
		label = Gtk.Label(label="_Open:", use_underline=True, mnemonic_widget=entry)
		row.add(label)
		row.pack_start(combo, True, True, 0)
		box.add(row)
		d.connect("response", self.on_response, entry)
		self.dialog = d
		d.show_all()
		entry.grab_focus()
		entry.select_region(0, -1)
		self.shell.activate_shell_window(d)

	def on_response(self, d, response, entry):
		if response == 1:
			chooser = Gtk.FileChooserDialog(title="Browse", transient_for=d, action=Gtk.FileChooserAction.OPEN)
			chooser.add_button("Cancel", Gtk.ResponseType.CANCEL)
			chooser.add_button("_Open", Gtk.ResponseType.ACCEPT)
			if chooser.run() == Gtk.ResponseType.ACCEPT:
				entry.set_text(chooser.get_filename() or "")
			chooser.destroy()
			entry.grab_focus()
			return
		if response == Gtk.ResponseType.OK:
			text = entry.get_text().strip()
			if not text:
				return
			if not apps.run_command(text):
				m = Gtk.MessageDialog(
					transient_for=d, modal=True, message_type=Gtk.MessageType.ERROR, buttons=Gtk.ButtonsType.OK,
					text=f"LinDeck cannot find '{text}'. Make sure you typed the name correctly, and then try again.",
				)
				m.set_title(text)
				m.run()
				m.destroy()
				entry.grab_focus()
				entry.select_region(0, -1)
				return
			self.remember(text)
			# The dialog goes once the program's window has the focus (Shell.after_launch).
			self.dialog = None
			self.shell.after_launch(d.destroy)
			return
		d.destroy()
		self.dialog = None


class ShutDownDialog:
	CHOICES = [
		("shutdown", "Shut down", "Ends your session and closes all programs."),
		("restart", "Restart", "Ends your session and starts it again."),
	]

	def __init__(self, shell):
		self.shell = shell
		self.dialog = None

	def show(self):
		if self.dialog is not None:
			self.shell.activate_shell_window(self.dialog)
			return
		d = Gtk.Dialog(title="Shut Down")
		d.set_resizable(False)
		d.add_button("OK", Gtk.ResponseType.OK)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(Gtk.ResponseType.OK)
		box = d.get_content_area()
		box.set_spacing(8)
		box.set_border_width(12)
		combo = Gtk.ComboBoxText()
		for key, label, _ in self.CHOICES:
			combo.append(key, label)
		combo.set_active(0)
		label = Gtk.Label(label="_What do you want the computer to do?", use_underline=True, mnemonic_widget=combo, xalign=0)
		desc = Gtk.Label(label=self.CHOICES[0][2], xalign=0, wrap=True, max_width_chars=45)
		combo.connect("changed", lambda c: desc.set_text(dict((k, t) for k, _, t in self.CHOICES)[c.get_active_id()]))
		box.add(label)
		box.add(combo)
		box.add(desc)
		d.connect("response", self.on_response, combo)
		# Enter chooses OK, as in Windows: a GTK combo box would open its list.
		combo.connect("key-press-event", lambda _c, ev: ev.keyval in (Gdk.KEY_Return, Gdk.KEY_KP_Enter)
					  and (d.response(Gtk.ResponseType.OK) or True))
		self.dialog = d
		d.show_all()
		combo.grab_focus()
		self.shell.activate_shell_window(d)

	def on_response(self, d, response, combo):
		choice = combo.get_active_id()
		d.destroy()
		self.dialog = None
		if response == Gtk.ResponseType.OK:
			self.shell.shut_down(choice)
