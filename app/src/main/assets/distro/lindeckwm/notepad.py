"""lindeck-notepad: a text editor as Windows XP's Notepad.

File (New, Open, Save, Save As, Print, Exit), Edit (Undo, Cut, Copy, Paste, Delete, Find, Find Next,
Replace, Go To, Select All, Time/Date), Format (Word Wrap, Font), View (Status Bar), Help. The file's
encoding (UTF-8, UTF-16 or Latin-1, with or without a byte order mark) and line endings (LF or CRLF)
are kept as they were found."""

import codecs
import datetime
import os
import sys

from . import ui  # noqa: F401  (GTK versions)
import gi  # noqa: E402

gi.require_version("PangoCairo", "1.0")
from gi.repository import Gdk, Gio, GLib, Gtk, Pango, PangoCairo  # noqa: E402

ENCODINGS = [("utf-8", "UTF-8"), ("utf-8-sig", "UTF-8 with BOM"), ("utf-16", "Unicode"),
			 ("utf-16-be", "Unicode big endian"), ("latin-1", "ANSI (Latin-1)")]


def decode(data):
	"""(text, encoding, newline) of a file's bytes."""
	if data.startswith(codecs.BOM_UTF8):
		enc = "utf-8-sig"
	elif data.startswith((codecs.BOM_UTF16_LE, codecs.BOM_UTF16_BE)):
		enc = "utf-16"
	else:
		try:
			data.decode("utf-8")
			enc = "utf-8"
		except UnicodeDecodeError:
			enc = "latin-1"
	text = data.decode(enc)
	newline = "\r\n" if "\r\n" in text else "\n"
	return text.replace("\r\n", "\n"), enc, newline


class Undo:
	"""Edit > Undo and Redo: typing grouped into words, as one step each."""

	def __init__(self, buf):
		self.buf = buf
		self.done = []
		self.undone = []
		self.busy = False
		buf.connect("insert-text", self.on_insert)
		buf.connect("delete-range", self.on_delete)

	def on_insert(self, buf, it, text, length):
		if self.busy:
			return
		self.undone.clear()
		pos = it.get_offset()
		last = self.done[-1] if self.done else None
		if (last and last[0] == "insert" and last[1] + len(last[2]) == pos and len(text) == 1
				and not text.isspace() and not last[2].endswith((" ", "\n"))):
			self.done[-1] = ("insert", last[1], last[2] + text)
		else:
			self.done.append(("insert", pos, text))

	def on_delete(self, buf, start, end):
		if self.busy:
			return
		self.undone.clear()
		self.done.append(("delete", start.get_offset(), buf.get_text(start, end, True)))

	def apply(self, step, reverse):
		kind, pos, text = step
		b = self.buf
		self.busy = True
		try:
			if (kind == "insert") == reverse:
				b.insert(b.get_iter_at_offset(pos), text)
				b.place_cursor(b.get_iter_at_offset(pos + len(text)))
			else:
				b.delete(b.get_iter_at_offset(pos), b.get_iter_at_offset(pos + len(text)))
				b.place_cursor(b.get_iter_at_offset(pos))
		finally:
			self.busy = False

	def undo(self):
		if self.done:
			step = self.done.pop()
			self.apply(step, True)
			self.undone.append(step)

	def redo(self):
		if self.undone:
			step = self.undone.pop()
			self.apply(step, False)
			self.done.append(step)

	def clear(self):
		self.done.clear()
		self.undone.clear()


class Notepad:
	def __init__(self, app, path=None):
		self.app = app
		self.path = None
		self.encoding = "utf-8"
		self.newline = "\n"
		self.find_text = ""
		self.match_case = False
		self.search_down = True
		self.win = Gtk.ApplicationWindow(application=app)
		self.win.set_default_size(800, 600)
		self.win.connect("delete-event", lambda *_: not self.may_close())
		self.accel = Gtk.AccelGroup()
		self.win.add_accel_group(self.accel)
		box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
		self.win.add(box)
		box.pack_start(self.build_menus(), False, False, 0)
		self.buf = Gtk.TextBuffer()
		self.view = Gtk.TextView(buffer=self.buf, wrap_mode=Gtk.WrapMode.NONE, monospace=True,
								 left_margin=4, right_margin=4)
		ui.acc(self.view, name="Text Editor")
		self.sw = Gtk.ScrolledWindow()
		self.sw.add(self.view)
		box.pack_start(self.sw, True, True, 0)
		self.status = Gtk.Statusbar()
		box.pack_end(self.status, False, False, 0)
		self.undo = Undo(self.buf)
		self.buf.connect("modified-changed", lambda *_: self.update_title())
		self.buf.connect("mark-set", lambda *_: self.update_status())
		self.buf.connect("changed", lambda *_: self.update_status())
		self.font = Pango.FontDescription.from_string("Monospace 11")
		self.view.override_font(self.font)
		self.win.show_all()
		self.status.set_visible(False)
		if path:
			self.load(path)
		self.update_title()
		self.view.grab_focus()

	# --- Menus ------------------------------------------------------------------------------------

	def build_menus(self):
		bar = Gtk.MenuBar()

		def menu(label):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			m = Gtk.Menu()
			m.set_accel_group(self.accel)
			item.set_submenu(m)
			bar.append(item)
			return m

		def add(m, label, cb, accel=None):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			item.connect("activate", lambda *_: cb())
			if accel:
				key, mods = Gtk.accelerator_parse(accel)
				item.add_accelerator("activate", self.accel, key, mods, Gtk.AccelFlags.VISIBLE)
			m.append(item)
			return item

		f = menu("_File")
		add(f, "_New", self.new, "<Control>n")
		add(f, "_Open...", self.open, "<Control>o")
		add(f, "_Save", self.save, "<Control>s")
		add(f, "Save _As...", self.save_as)
		f.append(Gtk.SeparatorMenuItem())
		add(f, "_Print...", self.print_text, "<Control>p")
		f.append(Gtk.SeparatorMenuItem())
		add(f, "E_xit", self.exit)
		e = menu("_Edit")
		add(e, "_Undo", self.undo_step, "<Control>z")
		add(e, "_Redo", lambda: self.undo.redo(), "<Control>y")
		e.append(Gtk.SeparatorMenuItem())
		add(e, "Cu_t", lambda: self.buf.cut_clipboard(Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD), True), "<Control>x")
		add(e, "_Copy", lambda: self.buf.copy_clipboard(Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)), "<Control>c")
		add(e, "_Paste", lambda: self.buf.paste_clipboard(Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD), None, True),
			"<Control>v")
		add(e, "De_lete", lambda: self.buf.delete_selection(True, True), "Delete")
		e.append(Gtk.SeparatorMenuItem())
		add(e, "_Find...", self.find_dialog, "<Control>f")
		add(e, "Find _Next", self.find_next, "F3")
		add(e, "R_eplace...", self.replace_dialog, "<Control>h")
		add(e, "_Go To...", self.goto_dialog, "<Control>g")
		e.append(Gtk.SeparatorMenuItem())
		add(e, "Select _All", lambda: self.buf.select_range(self.buf.get_start_iter(), self.buf.get_end_iter()),
			"<Control>a")
		add(e, "Time/_Date", self.time_date, "F5")
		fm = menu("F_ormat")
		self.wrap = Gtk.CheckMenuItem.new_with_mnemonic("_Word Wrap")
		self.wrap.connect("toggled", lambda i: self.view.set_wrap_mode(
			Gtk.WrapMode.WORD_CHAR if i.get_active() else Gtk.WrapMode.NONE))
		fm.append(self.wrap)
		add(fm, "_Font...", self.font_dialog)
		v = menu("_View")
		self.status_item = Gtk.CheckMenuItem.new_with_mnemonic("_Status Bar")
		self.status_item.connect("toggled", lambda i: self.status.set_visible(i.get_active()))
		v.append(self.status_item)
		h = menu("_Help")
		add(h, "_About Notepad", self.about)
		return bar

	# --- Files ------------------------------------------------------------------------------------

	def name(self):
		return os.path.basename(self.path) if self.path else "Untitled"

	def update_title(self):
		self.win.set_title(f"{self.name()} - Notepad")

	def update_status(self):
		it = self.buf.get_iter_at_mark(self.buf.get_insert())
		self.status.remove_all(0)
		self.status.push(0, f"Ln {it.get_line() + 1}, Col {it.get_line_offset() + 1}")

	def load(self, path):
		try:
			with open(path, "rb") as f:
				data = f.read()
		except FileNotFoundError:
			# As Notepad: "Cannot find the file. Do you want to create a new file?"
			if self.ask(f"Cannot find the {os.path.basename(path)} file.\n\nDo you want to create a new file?",
						Gtk.ButtonsType.YES_NO) != Gtk.ResponseType.YES:
				return False
			open(path, "w").close()
			data = b""
		except OSError as e:
			self.error(f"Cannot open {os.path.basename(path)}: {e.strerror}")
			return False
		text, self.encoding, self.newline = decode(data)
		self.undo.busy = True
		self.buf.set_text(text)
		self.undo.busy = False
		self.undo.clear()
		self.buf.place_cursor(self.buf.get_start_iter())
		self.buf.set_modified(False)
		self.path = os.path.abspath(path)
		self.update_title()
		Gtk.RecentManager.get_default().add_item(Gio.File.new_for_path(self.path).get_uri())
		return True

	def write(self, path, encoding=None):
		encoding = encoding or self.encoding
		text = self.buf.get_text(self.buf.get_start_iter(), self.buf.get_end_iter(), True)
		data = text.replace("\n", self.newline).encode(encoding, "replace")
		try:
			tmp = path + ".lindeck-save"
			with open(tmp, "wb") as f:
				f.write(data)
			if os.path.exists(path):
				os.chmod(tmp, os.stat(path).st_mode & 0o7777)
			os.replace(tmp, path)
		except OSError as e:
			self.error(f"Cannot save {os.path.basename(path)}: {e.strerror}")
			return False
		self.path = os.path.abspath(path)
		self.encoding = encoding
		self.buf.set_modified(False)
		self.update_title()
		return True

	def may_close(self):
		"""Notepad's question about unsaved changes: Yes saves, No discards, Cancel goes back."""
		if not self.buf.get_modified():
			return True
		d = Gtk.MessageDialog(transient_for=self.win, modal=True, message_type=Gtk.MessageType.WARNING,
							  buttons=Gtk.ButtonsType.NONE,
							  text=f"The text in the {self.name()} file has changed.\n\nDo you want to save the changes?")
		d.set_title("Notepad")
		d.add_button("_Yes", Gtk.ResponseType.YES)
		d.add_button("_No", Gtk.ResponseType.NO)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(Gtk.ResponseType.YES)
		r = d.run()
		d.destroy()
		if r == Gtk.ResponseType.YES:
			return self.save()
		return r == Gtk.ResponseType.NO

	def new(self):
		if not self.may_close():
			return
		self.undo.busy = True
		self.buf.set_text("")
		self.undo.busy = False
		self.undo.clear()
		self.buf.set_modified(False)
		self.path = None
		self.encoding, self.newline = "utf-8", "\n"
		self.update_title()

	def chooser(self, title, action):
		d = Gtk.FileChooserDialog(title=title, transient_for=self.win, action=action)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.add_button("_Open" if action == Gtk.FileChooserAction.OPEN else "_Save", Gtk.ResponseType.ACCEPT)
		d.set_default_response(Gtk.ResponseType.ACCEPT)
		for name, pattern in (("Text Documents (*.txt)", "*.txt"), ("All Files", "*")):
			flt = Gtk.FileFilter()
			flt.set_name(name)
			flt.add_pattern(pattern)
			d.add_filter(flt)
		if action == Gtk.FileChooserAction.OPEN:
			d.set_filter(d.list_filters()[1])
		folder = os.path.dirname(self.path) if self.path else (
			GLib.get_user_special_dir(GLib.UserDirectory.DIRECTORY_DOCUMENTS) or GLib.get_home_dir())
		d.set_current_folder(folder)
		return d

	def open(self):
		if not self.may_close():
			return
		d = self.chooser("Open", Gtk.FileChooserAction.OPEN)
		if d.run() == Gtk.ResponseType.ACCEPT:
			path = d.get_filename()
			d.destroy()
			self.load(path)
		else:
			d.destroy()

	def save(self):
		if self.path is None:
			return self.save_as()
		return self.write(self.path)

	def save_as(self):
		d = self.chooser("Save As", Gtk.FileChooserAction.SAVE)
		d.set_do_overwrite_confirmation(True)
		d.set_current_name(self.name() if self.path else "Untitled.txt")
		enc = Gtk.ComboBoxText()
		for key, label in ENCODINGS:
			enc.append(key, label)
		enc.set_active_id(self.encoding if self.encoding in dict(ENCODINGS) else "utf-8")
		row = Gtk.Box(spacing=8)
		row.add(Gtk.Label(label="_Encoding:", use_underline=True, mnemonic_widget=enc))
		row.add(enc)
		row.show_all()
		d.set_extra_widget(row)
		ok = False
		if d.run() == Gtk.ResponseType.ACCEPT:
			path, encoding = d.get_filename(), enc.get_active_id()
			text_filter = d.get_filter() is d.list_filters()[0]
			d.destroy()
			# As Notepad: a name without an extension, with Text Documents chosen, gets .txt.
			if text_filter and not os.path.splitext(path)[1]:
				path += ".txt"
			ok = self.write(path, encoding)
			if ok:
				Gtk.RecentManager.get_default().add_item(Gio.File.new_for_path(path).get_uri())
		else:
			d.destroy()
		return ok

	def exit(self):
		if self.may_close():
			self.win.destroy()

	def print_text(self):
		text = self.buf.get_text(self.buf.get_start_iter(), self.buf.get_end_iter(), True)
		op = Gtk.PrintOperation()
		op.set_job_name(self.name())
		state = {}

		def begin(op, ctx):
			layout = ctx.create_pango_layout()
			layout.set_font_description(self.font)
			layout.set_width(int(ctx.get_width() * Pango.SCALE))
			layout.set_wrap(Pango.WrapMode.WORD_CHAR)
			layout.set_text(text, -1)
			lines_per_page = max(1, int(ctx.get_height() // (layout.get_pixel_extents()[1].height / max(1, layout.get_line_count()))))
			state["layout"] = layout
			state["per_page"] = lines_per_page
			op.set_n_pages(max(1, (layout.get_line_count() + lines_per_page - 1) // lines_per_page))

		def draw(op, ctx, page):
			cr = ctx.get_cairo_context()
			layout = state["layout"]
			first = page * state["per_page"]
			y = 0
			for i in range(first, min(first + state["per_page"], layout.get_line_count())):
				line = layout.get_line_readonly(i)
				_ink, logical = line.get_pixel_extents()
				cr.move_to(0, y - logical.y)
				PangoCairo.show_layout_line(cr, line)
				y += logical.height

		op.connect("begin-print", begin)
		op.connect("draw-page", draw)
		try:
			op.run(Gtk.PrintOperationAction.PRINT_DIALOG, self.win)
		except GLib.Error as e:
			self.error(f"Cannot print: {e.message}")

	# --- Editing ----------------------------------------------------------------------------------

	def undo_step(self):
		self.undo.undo()

	def time_date(self):
		now = datetime.datetime.now()
		self.buf.insert_at_cursor(now.strftime("%I:%M %p ").lstrip("0") + now.strftime("%x"))

	def find_dialog(self, replace=False):
		d = Gtk.Dialog(title="Replace" if replace else "Find", transient_for=self.win, modal=False)
		d.set_resizable(False)
		grid = Gtk.Grid(column_spacing=8, row_spacing=8, border_width=10)
		d.get_content_area().add(grid)
		what = Gtk.Entry(text=self.find_text or self.selected_text(), activates_default=True)
		grid.attach(Gtk.Label(label="Fi_nd what:", use_underline=True, mnemonic_widget=what, xalign=0), 0, 0, 1, 1)
		grid.attach(what, 1, 0, 1, 1)
		repl = Gtk.Entry(activates_default=True)
		if replace:
			grid.attach(Gtk.Label(label="Re_place with:", use_underline=True, mnemonic_widget=repl, xalign=0), 0, 1, 1, 1)
			grid.attach(repl, 1, 1, 1, 1)
		case = Gtk.CheckButton(label="Match _case", use_underline=True, active=self.match_case)
		grid.attach(case, 0, 2, 2, 1)
		up = down = None
		if not replace:
			up = Gtk.RadioButton.new_with_mnemonic(None, "_Up")
			down = Gtk.RadioButton.new_with_mnemonic_from_widget(up, "_Down")
			(down if self.search_down else up).set_active(True)
			dir_box = Gtk.Box(spacing=8)
			dir_box.add(Gtk.Label(label="Direction:"))
			dir_box.add(up)
			dir_box.add(down)
			grid.attach(dir_box, 0, 3, 2, 1)
		d.add_button("_Find Next", 1)
		if replace:
			d.add_button("_Replace", 2)
			d.add_button("Replace _All", 3)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(1)

		def on_response(dlg, r):
			self.find_text = what.get_text()
			self.match_case = case.get_active()
			if down is not None:
				self.search_down = down.get_active()
			if r == 1:
				self.find_next(dlg)
			elif r == 2:
				if self.selected_text() and self.same(self.selected_text(), self.find_text):
					self.buf.delete_selection(True, True)
					self.buf.insert_at_cursor(repl.get_text())
				self.find_next(dlg)
			elif r == 3:
				self.replace_all(repl.get_text())
			else:
				dlg.destroy()

		d.connect("response", on_response)
		d.show_all()
		what.grab_focus()

	def replace_dialog(self):
		self.find_dialog(replace=True)

	def selected_text(self):
		b = self.buf.get_selection_bounds()
		return self.buf.get_text(b[0], b[1], True) if b else ""

	def same(self, a, b):
		return a == b if self.match_case else a.casefold() == b.casefold()

	def find_next(self, parent=None):
		if not self.find_text:
			self.find_dialog()
			return
		text = self.buf.get_text(self.buf.get_start_iter(), self.buf.get_end_iter(), True)
		hay, needle = (text, self.find_text) if self.match_case else (text.casefold(), self.find_text.casefold())
		bounds = self.buf.get_selection_bounds()
		cursor = self.buf.get_iter_at_mark(self.buf.get_insert()).get_offset()
		if self.search_down:
			start = bounds[1].get_offset() if bounds else cursor
			pos = hay.find(needle, start)
		else:
			start = bounds[0].get_offset() if bounds else cursor
			pos = hay.rfind(needle, 0, start)
		if pos < 0:
			self.error(f'Cannot find "{self.find_text}"', parent=parent, kind=Gtk.MessageType.INFO)
			return
		a = self.buf.get_iter_at_offset(pos)
		b = self.buf.get_iter_at_offset(pos + len(self.find_text))
		self.buf.select_range(a, b)
		self.view.scroll_to_iter(a, 0.1, False, 0, 0)

	def replace_all(self, replacement):
		text = self.buf.get_text(self.buf.get_start_iter(), self.buf.get_end_iter(), True)
		if not self.find_text:
			return
		import re

		flags = 0 if self.match_case else re.IGNORECASE
		new, n = re.subn(re.escape(self.find_text), lambda m: replacement, text, flags=flags)
		if n:
			self.buf.begin_user_action()
			self.buf.delete(self.buf.get_start_iter(), self.buf.get_end_iter())
			self.buf.insert(self.buf.get_start_iter(), new)
			self.buf.end_user_action()

	def goto_dialog(self):
		d = Gtk.Dialog(title="Go To Line", transient_for=self.win, modal=True)
		d.add_button("OK", Gtk.ResponseType.OK)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(Gtk.ResponseType.OK)
		box = d.get_content_area()
		box.set_border_width(10)
		line = Gtk.SpinButton.new_with_range(1, max(1, self.buf.get_line_count()), 1)
		line.set_value(self.buf.get_iter_at_mark(self.buf.get_insert()).get_line() + 1)
		line.set_activates_default(True)
		box.add(Gtk.Label(label="_Line number:", use_underline=True, mnemonic_widget=line, xalign=0))
		box.add(line)
		d.show_all()
		if d.run() == Gtk.ResponseType.OK:
			it = self.buf.get_iter_at_line(int(line.get_value()) - 1)
			self.buf.place_cursor(it)
			self.view.scroll_to_iter(it, 0.1, False, 0, 0)
		d.destroy()

	def font_dialog(self):
		d = Gtk.FontChooserDialog(title="Font", transient_for=self.win)
		d.set_font_desc(self.font)
		if d.run() == Gtk.ResponseType.OK:
			self.font = d.get_font_desc()
			self.view.override_font(self.font)
		d.destroy()

	def about(self):
		d = Gtk.AboutDialog(transient_for=self.win, modal=True, program_name="Notepad",
							comments="LinDeck's text editor.", logo_icon_name="accessories-text-editor")
		d.run()
		d.destroy()

	def ask(self, text, buttons):
		d = Gtk.MessageDialog(transient_for=self.win, modal=True, message_type=Gtk.MessageType.QUESTION,
							  buttons=buttons, text=text)
		d.set_title("Notepad")
		r = d.run()
		d.destroy()
		return r

	def error(self, text, parent=None, kind=Gtk.MessageType.ERROR):
		d = Gtk.MessageDialog(transient_for=parent or self.win, modal=True, message_type=kind,
							  buttons=Gtk.ButtonsType.OK, text=text)
		d.set_title("Notepad")
		d.run()
		d.destroy()


class NotepadApp(Gtk.Application):
	def __init__(self):
		super().__init__(application_id="io.github.aaron_gh.LinDeckNotepad",
						 flags=Gio.ApplicationFlags.HANDLES_COMMAND_LINE | Gio.ApplicationFlags.NON_UNIQUE)

	def do_command_line(self, command_line):
		args = [a for a in command_line.get_arguments()[1:] if not a.startswith("-")]
		cwd = command_line.get_cwd() or GLib.get_home_dir()
		path = None
		if args:
			a = args[0]
			path = Gio.File.new_for_uri(a).get_path() if "://" in a else os.path.join(cwd, os.path.expanduser(a))
		Notepad(self, path).win.present()
		return 0


def main():
	GLib.set_prgname("lindeck-notepad")
	GLib.set_application_name("Notepad")
	Gtk.Window.set_default_icon_name("accessories-text-editor")
	ui.name_dialogs()
	return NotepadApp().run(sys.argv)
