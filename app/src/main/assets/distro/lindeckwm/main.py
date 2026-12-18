"""lindeck-wm: LinDeck's X11 window manager and shell, which work as Windows XP and 7 do."""

import logging
import os
import signal
import sys

from . import ui  # noqa: F401  (GTK versions)
from gi.repository import GLib, Gtk  # noqa: E402


def set_process_name(name):
	try:
		import ctypes

		ctypes.CDLL(None).prctl(15, name.encode(), 0, 0, 0)  # PR_SET_NAME
	except Exception:  # noqa: BLE001
		pass


def main():
	logging.basicConfig(level=logging.INFO if not os.environ.get("LINDECK_WM_DEBUG") else logging.DEBUG,
						format="lindeck-wm: %(levelname)s %(message)s")
	set_process_name("lindeck-wm")
	from .autostart import run as autostart
	from .shell import Shell
	from .xwm import WindowManager

	GLib.set_prgname("lindeck-wm")
	Gtk.init(sys.argv)
	wm = WindowManager()
	wm.start()
	shell = Shell(wm)
	wm.shell = shell
	wm.manage_existing()
	wm.start_tray()
	shell.show()
	# At the start, as on Windows, the desktop has the focus.
	GLib.timeout_add(300, lambda: (wm.active is None and wm.focus_desktop(), False)[1])
	for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
		GLib.unix_signal_add(GLib.PRIORITY_DEFAULT, sig, lambda *_: (Gtk.main_quit(), False)[1])
	if "--no-autostart" not in sys.argv:
		GLib.timeout_add(500, lambda: (autostart(), False)[1])
	Gtk.main()
	wm.shutdown()
	return shell.exit_status


if __name__ == "__main__":
	sys.exit(main())
