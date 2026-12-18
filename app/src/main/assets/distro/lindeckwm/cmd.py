"""lindeck-cmd: Command Prompt, a terminal window running the user's shell (VTE, which LINDA reads as it
reads MATE Terminal's). Ctrl+Shift+C and Ctrl+Shift+V copy and paste; the Applications key or a right
click opens Copy, Paste and Select All; Ctrl+plus and Ctrl+minus change the text size.

Usage: lindeck-cmd [--working-directory=DIR] [-e COMMAND [ARGUMENT...]], also as xdg-terminal-exec and
x-terminal-emulator, for programs that run in a terminal."""

import os
import shlex
import sys

from . import ui  # noqa: F401  (GTK versions)
import gi  # noqa: E402

gi.require_version("Vte", "2.91")
from gi.repository import Gdk, Gio, GLib, Gtk, Pango, Vte  # noqa: E402


class CommandPrompt:
	def __init__(self, app, argv, cwd):
		self.win = Gtk.ApplicationWindow(application=app, title="Command Prompt")
		self.term = Vte.Terminal()
		self.term.set_scrollback_lines(10000)
		self.term.set_size(80, 25)
		self.term.set_mouse_autohide(True)
		self.term.set_font(Pango.FontDescription.from_string("Monospace 11"))
		self.term.set_colors(Gdk.RGBA(0.85, 0.85, 0.85, 1), Gdk.RGBA(0, 0, 0, 1), None)
		self.term.connect("child-exited", lambda *_: self.win.destroy())
		self.term.connect("key-press-event", self.on_key)
		self.term.connect("button-press-event", self.on_button)
		self.term.connect("popup-menu", lambda *_: self.menu() or True)
		self.term.connect("window-title-changed", lambda t: self.set_title())
		sw = Gtk.ScrolledWindow()
		sw.add(self.term)
		self.win.add(sw)
		self.command = argv
		shell = os.environ.get("SHELL") or "/bin/bash"
		self.term.spawn_async(Vte.PtyFlags.DEFAULT, cwd, argv or [shell], None, GLib.SpawnFlags.SEARCH_PATH, None,
							  None, -1, None, None)
		self.win.show_all()
		self.term.grab_focus()

	def set_title(self):
		"""The program the window runs, after "Command Prompt", as Windows does for a running program."""
		title = self.term.get_window_title()
		self.win.set_title(f"Command Prompt - {title}" if self.command and title else "Command Prompt")

	def on_key(self, term, event):
		ctrl = bool(event.state & Gdk.ModifierType.CONTROL_MASK)
		shift = bool(event.state & Gdk.ModifierType.SHIFT_MASK)
		name = Gdk.keyval_name(event.keyval) or ""
		if ctrl and shift and name in ("C", "c"):
			term.copy_clipboard_format(Vte.Format.TEXT)
			return True
		if ctrl and shift and name in ("V", "v"):
			term.paste_clipboard()
			return True
		if ctrl and name in ("plus", "equal", "KP_Add"):
			term.set_font_scale(min(4.0, term.get_font_scale() * 1.1))
			return True
		if ctrl and name in ("minus", "KP_Subtract"):
			term.set_font_scale(max(0.4, term.get_font_scale() / 1.1))
			return True
		return False

	def on_button(self, term, event):
		if event.button == 3:
			self.menu()
			return True
		return False

	def menu(self):
		menu = Gtk.Menu()
		for label, cb in (("_Copy", lambda: self.term.copy_clipboard_format(Vte.Format.TEXT)),
						  ("_Paste", self.term.paste_clipboard), ("Select _All", self.term.select_all)):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			item.connect("activate", lambda _i, f=cb: f())
			menu.append(item)
		ui.popup_menu(menu, self.term)


class CmdApp(Gtk.Application):
	def __init__(self):
		super().__init__(application_id="io.github.aaron_gh.LinDeckCommandPrompt",
						 flags=Gio.ApplicationFlags.HANDLES_COMMAND_LINE | Gio.ApplicationFlags.NON_UNIQUE)

	def do_command_line(self, command_line):
		args = command_line.get_arguments()[1:]
		cwd = command_line.get_cwd() or GLib.get_home_dir()
		argv = None
		while args:
			a = args.pop(0)
			if a.startswith("--working-directory="):
				cwd = a.split("=", 1)[1]
			elif a in ("--working-directory", "--dir") and args:
				cwd = args.pop(0)
			elif a in ("-e", "-x", "--", "--command", "--execute"):
				# -e with one argument is a command line (xterm's), with more an argument list.
				argv = shlex.split(args[0]) if a == "-e" and len(args) == 1 else args
				break
			elif not a.startswith("-"):
				argv = [a] + args
				break
		CommandPrompt(self, argv, cwd if os.path.isdir(cwd) else GLib.get_home_dir()).win.present()
		return 0


def main():
	GLib.set_prgname("lindeck-cmd")
	GLib.set_application_name("Command Prompt")
	Gtk.Window.set_default_icon_name("utilities-terminal")
	ui.name_dialogs()
	return CmdApp().run(sys.argv)
