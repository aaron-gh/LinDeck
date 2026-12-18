"""A GtkStatusIcon (X system tray) for the tests, titled "Status Test"; a click writes to argv[1]."""
import sys
import warnings

warnings.simplefilter("ignore")
import gi  # noqa: E402

gi.require_version("Gtk", "3.0")
from gi.repository import Gtk  # noqa: E402

icon = Gtk.StatusIcon.new_from_icon_name("dialog-information")
icon.set_title("Status Test")
icon.set_tooltip_text("Status Test")
icon.connect("activate", lambda *_: open(sys.argv[1], "a").write("activate\n"))
icon.connect("popup-menu", lambda *_: open(sys.argv[1], "a").write("menu\n"))
Gtk.main()
