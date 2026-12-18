"""lindeck-pictures: Picture Viewer, as Windows Picture and Fax Viewer.

The picture has the focus; its accessible name is the file's name, size in pixels and place in the
folder ("beach.jpg, 1920 by 1080 pixels, 3 of 12"). Keys: Right and Left (or Page Down and Up) the
next and previous picture, Home and End the first and last, Ctrl+B best fit, Ctrl+A actual size, plus
and minus zoom, Ctrl+K and Ctrl+L rotate clockwise and counterclockwise, F11 slide show, Delete,
Ctrl+C copy the picture, Ctrl+E open with another program, Ctrl+P print."""

import os
import sys

from . import ui  # noqa: F401  (GTK versions)
from gi.repository import Gdk, GdkPixbuf, Gio, GLib, Gtk  # noqa: E402

from . import fileops  # noqa: E402

EXTENSIONS = {".png", ".jpg", ".jpeg", ".gif", ".bmp", ".tif", ".tiff", ".webp", ".svg", ".ico", ".xpm", ".pnm",
			  ".ppm", ".pgm", ".tga", ".avif", ".heic", ".jxl"}


def pictures_in(folder):
	try:
		names = sorted(os.listdir(folder), key=str.casefold)
	except OSError:
		return []
	return [os.path.join(folder, n) for n in names if os.path.splitext(n)[1].lower() in EXTENSIONS]


class PictureViewer:
	def __init__(self, app, path):
		self.win = Gtk.ApplicationWindow(application=app)
		self.win.set_default_size(900, 700)
		self.win.connect("key-press-event", self.on_key)
		box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
		self.win.add(box)
		self.scroll = Gtk.ScrolledWindow()
		self.image = Gtk.Image()
		self.frame = Gtk.EventBox()
		self.frame.set_can_focus(True)
		self.frame.add(self.image)
		self.frame.connect("size-allocate", lambda *_: self.fit and self.render())
		self.scroll.add(self.frame)
		box.pack_start(self.scroll, True, True, 0)
		box.pack_end(self.toolbar(), False, False, 0)
		self.files = pictures_in(os.path.dirname(path)) or [path]
		self.index = self.files.index(path) if path in self.files else 0
		self.fit = True
		self.zoom = 1.0
		self.rotation = 0
		self.pixbuf = None
		self.slideshow = 0
		self.win.show_all()
		self.load()
		self.frame.grab_focus()

	def toolbar(self):
		bar = Gtk.Box(spacing=2, border_width=4)
		bar.set_halign(Gtk.Align.CENTER)
		ui.acc(bar, name="Picture tools", role=ui.Atk.Role.TOOL_BAR)
		for icon, tip, cb in (
			("go-previous", "Previous Image (Left Arrow)", lambda: self.step(-1)),
			("go-next", "Next Image (Right Arrow)", lambda: self.step(1)),
			("zoom-fit-best", "Best Fit (Ctrl+B)", self.best_fit),
			("zoom-original", "Actual Size (Ctrl+A)", self.actual_size),
			("view-fullscreen", "Start Slide Show (F11)", self.toggle_slideshow),
			("zoom-in", "Zoom In (+)", lambda: self.zoom_by(1.25)),
			("zoom-out", "Zoom Out (-)", lambda: self.zoom_by(0.8)),
			("object-rotate-right", "Rotate Clockwise (Ctrl+K)", lambda: self.rotate(90)),
			("object-rotate-left", "Rotate Counterclockwise (Ctrl+L)", lambda: self.rotate(-90)),
			("edit-delete", "Delete (Del)", self.delete),
			("document-print", "Print (Ctrl+P)", self.print_picture),
			("document-open", "Open With (Ctrl+E)", self.open_with),
		):
			b = Gtk.Button.new_from_icon_name(icon, Gtk.IconSize.LARGE_TOOLBAR)
			b.set_relief(Gtk.ReliefStyle.NONE)
			b.set_tooltip_text(tip)
			ui.acc(b, name=tip.split(" (")[0])
			b.connect("clicked", lambda _b, f=cb: (f(), self.frame.grab_focus()))
			bar.add(b)
		return bar

	@property
	def path(self):
		return self.files[self.index] if self.files else None

	def load(self):
		self.rotation = 0
		self.fit = True
		path = self.path
		if path is None:
			self.image.clear()
			self.win.set_title("Picture Viewer")
			ui.acc(self.frame, name="No pictures")
			return
		self.animation = None
		try:
			anim = GdkPixbuf.PixbufAnimation.new_from_file(path)
			if not anim.is_static_image():
				self.animation = anim
			self.pixbuf = anim.get_static_image()
			self.pixbuf = self.pixbuf.apply_embedded_orientation() if self.pixbuf else None
		except GLib.Error as e:
			self.pixbuf = None
			self.image.set_from_icon_name("image-missing", Gtk.IconSize.DIALOG)
			name = os.path.basename(path)
			self.win.set_title(f"{name} - Picture Viewer")
			ui.acc(self.frame, name=f"{name}: cannot be shown. {e.message}")
			return
		self.render()
		self.announce()

	def announce(self):
		name = os.path.basename(self.path)
		self.win.set_title(f"{name} - Picture Viewer")
		w, h = (self.pixbuf.get_width(), self.pixbuf.get_height()) if self.pixbuf else (0, 0)
		if self.rotation % 180:
			w, h = h, w
		ui.acc(self.frame, name=f"{name}, {w} by {h} pixels, {self.index + 1} of {len(self.files)}")

	def render(self):
		if self.pixbuf is None:
			return
		if self.animation is not None and self.rotation == 0 and self.fit:
			self.image.set_from_animation(self.animation)
			return
		pb = self.pixbuf
		if self.rotation:
			pb = pb.rotate_simple({90: GdkPixbuf.PixbufRotation.CLOCKWISE, 180: GdkPixbuf.PixbufRotation.UPSIDEDOWN,
								   270: GdkPixbuf.PixbufRotation.COUNTERCLOCKWISE}[self.rotation % 360])
		w, h = pb.get_width(), pb.get_height()
		if self.fit:
			alloc = self.scroll.get_allocation()
			scale = min(1.0, max(1, alloc.width - 4) / w, max(1, alloc.height - 4) / h)
		else:
			scale = self.zoom
		if abs(scale - 1.0) > 0.001:
			pb = pb.scale_simple(max(1, int(w * scale)), max(1, int(h * scale)), GdkPixbuf.InterpType.BILINEAR)
		self.image.set_from_pixbuf(pb)

	def step(self, delta):
		if self.files:
			self.index = (self.index + delta) % len(self.files)
			self.load()

	def best_fit(self):
		self.fit = True
		self.render()

	def actual_size(self):
		self.fit = False
		self.zoom = 1.0
		self.render()

	def zoom_by(self, factor):
		if self.fit and self.pixbuf is not None:
			alloc = self.scroll.get_allocation()
			self.zoom = min(1.0, alloc.width / self.pixbuf.get_width(), alloc.height / self.pixbuf.get_height())
		self.fit = False
		self.zoom = max(0.05, min(16.0, self.zoom * factor))
		self.render()

	def rotate(self, degrees):
		self.rotation = (self.rotation + degrees) % 360
		self.render()
		self.announce()

	def toggle_slideshow(self):
		if self.slideshow:
			GLib.source_remove(self.slideshow)
			self.slideshow = 0
			self.win.unfullscreen()
			return
		self.win.fullscreen()
		self.slideshow = GLib.timeout_add_seconds(5, lambda: (self.step(1), True)[1])

	def delete(self):
		if self.path is None:
			return
		if fileops.delete_files(self.win, [Gio.File.new_for_path(self.path)]):
			del self.files[self.index]
			if self.files:
				self.index %= len(self.files)
			self.load()

	def open_with(self):
		if self.path is None:
			return
		d = Gtk.AppChooserDialog.new(self.win, Gtk.DialogFlags.MODAL, Gio.File.new_for_path(self.path))
		if d.run() == Gtk.ResponseType.OK and d.get_app_info():
			d.get_app_info().launch([Gio.File.new_for_path(self.path)], None)
		d.destroy()

	def print_picture(self):
		if self.pixbuf is None:
			return
		op = Gtk.PrintOperation()
		op.set_n_pages(1)

		def draw(op, ctx, page):
			cr = ctx.get_cairo_context()
			pb = self.pixbuf
			scale = min(ctx.get_width() / pb.get_width(), ctx.get_height() / pb.get_height(), 1.0)
			cr.scale(scale, scale)
			Gdk.cairo_set_source_pixbuf(cr, pb, 0, 0)
			cr.paint()

		op.connect("draw-page", draw)
		try:
			op.run(Gtk.PrintOperationAction.PRINT_DIALOG, self.win)
		except GLib.Error:
			pass

	def on_key(self, win, event):
		name = Gdk.keyval_name(event.keyval) or ""
		ctrl = bool(event.state & Gdk.ModifierType.CONTROL_MASK)
		if ctrl:
			action = {"b": self.best_fit, "a": self.actual_size, "k": lambda: self.rotate(90),
					  "l": lambda: self.rotate(-90), "e": self.open_with, "p": self.print_picture,
					  "c": lambda: self.pixbuf and Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).set_image(self.pixbuf)}
			f = action.get(name.lower())
			if f:
				f()
				return True
			return False
		simple = {"Right": lambda: self.step(1), "Next": lambda: self.step(1), "space": lambda: self.step(1),
				  "Left": lambda: self.step(-1), "Prior": lambda: self.step(-1), "BackSpace": lambda: self.step(-1),
				  "Home": lambda: self.step(-self.index), "End": lambda: self.step(len(self.files) - 1 - self.index),
				  "plus": lambda: self.zoom_by(1.25), "KP_Add": lambda: self.zoom_by(1.25), "equal": lambda: self.zoom_by(1.25),
				  "minus": lambda: self.zoom_by(0.8), "KP_Subtract": lambda: self.zoom_by(0.8),
				  "F11": self.toggle_slideshow, "Delete": self.delete}
		if name == "Escape" and self.slideshow:
			self.toggle_slideshow()
			return True
		f = simple.get(name)
		if f:
			f()
			return True
		return False


class PicturesApp(Gtk.Application):
	def __init__(self):
		super().__init__(application_id="io.github.aaron_gh.LinDeckPictures",
						 flags=Gio.ApplicationFlags.HANDLES_COMMAND_LINE | Gio.ApplicationFlags.NON_UNIQUE)

	def do_command_line(self, command_line):
		args = [a for a in command_line.get_arguments()[1:] if not a.startswith("-")]
		cwd = command_line.get_cwd() or GLib.get_home_dir()
		if not args:
			d = Gtk.FileChooserDialog(title="Open", action=Gtk.FileChooserAction.OPEN)
			d.add_button("Cancel", Gtk.ResponseType.CANCEL)
			d.add_button("_Open", Gtk.ResponseType.ACCEPT)
			path = d.get_filename() if d.run() == Gtk.ResponseType.ACCEPT else None
			d.destroy()
			if not path:
				return 0
		else:
			a = args[0]
			path = Gio.File.new_for_uri(a).get_path() if "://" in a else os.path.join(cwd, a)
		PictureViewer(self, os.path.abspath(path)).win.present()
		return 0


def main():
	GLib.set_prgname("lindeck-pictures")
	GLib.set_application_name("Picture Viewer")
	Gtk.Window.set_default_icon_name("image-x-generic")
	ui.name_dialogs()
	return PicturesApp().run(sys.argv)
