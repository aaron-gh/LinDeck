"""Title bars: the frame window around a client, with its title and the Minimize, Maximize and Close
buttons, drawn with cairo and Pango into an image the X server is given (put_image)."""

import gi
from Xlib import X

try:
	import cairo

	gi.require_version("Pango", "1.0")
	gi.require_version("PangoCairo", "1.0")
	from gi.repository import Pango, PangoCairo
except (ImportError, ValueError):
	# Without pycairo (Orca brings it to the image): the X server's own drawing and font.
	cairo = None

ACTIVE = (0x1c / 255, 0x5f / 255, 0xa8 / 255)
INACTIVE = (0x7a / 255, 0x96 / 255, 0xbf / 255)
CLOSE = (0xc4 / 255, 0x3c / 255, 0x2b / 255)
#: The most bytes one PutImage request takes without the BIG-REQUESTS extension, with room to spare.
MAX_REQUEST = 200_000

BUTTONS = ("minimize", "maximize", "close")


def button_at(width, height, x):
	"""The title bar button at x: "minimize", "maximize", "close" or None."""
	size = height
	right = width
	for name in reversed(BUTTONS):
		if right - size <= x < right:
			return name
		right -= size
	return None


def rgb(colour):
	return (int(colour[0] * 255) << 16) | (int(colour[1] * 255) << 8) | int(colour[2] * 255)


def draw_plain(wm, c, width, top, active):
	frame = c.frame
	gc = frame.create_gc(foreground=rgb(ACTIVE if active else INACTIVE))
	frame.fill_rectangle(gc, 0, 0, width, top)
	white = frame.create_gc(foreground=0xFFFFFF, background=rgb(ACTIVE if active else INACTIVE))
	x = width
	for name in reversed(BUTTONS):
		x -= top
		pad = top // 4
		if name == "close":
			frame.poly_segment(white, [(x + pad, pad, x + top - pad, top - pad), (x + top - pad, pad, x + pad, top - pad)])
		elif name == "maximize":
			frame.rectangle(white, x + pad, pad, top - 2 * pad, top - 2 * pad)
		else:
			frame.line(white, x + pad, top - pad, x + top - pad, top - pad)
	text = c.name.encode("latin-1", "replace").decode("latin-1")[: max(0, (x - 16) // 7)]
	frame.draw_text(white, 8, top // 2 + 5, text)
	gc.free()
	white.free()


def draw(wm, c):
	"""Draws c's title bar on its frame."""
	frame = c.frame
	top = c.top()
	if frame is None or top <= 0:
		return
	width = max(1, c.geom[2])
	if cairo is None:
		active = c is wm.active or (wm.active is not None and wm.active.owner() is c)
		draw_plain(wm, c, width, top, active)
		return
	surface = cairo.ImageSurface(cairo.FORMAT_RGB24, width, top)
	cr = cairo.Context(surface)
	active = c is wm.active or (wm.active is not None and wm.active.owner() is c and wm.active is not c)
	cr.set_source_rgb(*(ACTIVE if active else INACTIVE))
	cr.paint()
	size = top
	# Buttons from the right: Close, Maximize (Restore when maximized), Minimize.
	x = width
	for name in reversed(BUTTONS):
		x -= size
		pad = size // 4
		if name == "close":
			cr.set_source_rgb(*CLOSE)
			cr.rectangle(x + 2, 2, size - 4, size - 4)
			cr.fill()
		cr.set_source_rgb(1, 1, 1)
		cr.set_line_width(max(1.5, size / 14))
		if name == "close":
			cr.move_to(x + pad, pad)
			cr.line_to(x + size - pad, size - pad)
			cr.move_to(x + size - pad, pad)
			cr.line_to(x + pad, size - pad)
		elif name == "maximize":
			if c.maximized or c.tiled:
				cr.rectangle(x + pad + 3, pad, size - 2 * pad - 3, size - 2 * pad - 3)
				cr.rectangle(x + pad, pad + 3, size - 2 * pad - 3, size - 2 * pad - 3)
			else:
				cr.rectangle(x + pad, pad, size - 2 * pad, size - 2 * pad)
		else:
			cr.move_to(x + pad, size - pad)
			cr.line_to(x + size - pad, size - pad)
		cr.stroke()
	# The title, cut to the room left of the buttons.
	layout = PangoCairo.create_layout(cr)
	font = Pango.FontDescription.from_string("Sans Bold")
	font.set_absolute_size(max(8, int(top * 0.5)) * Pango.SCALE)
	layout.set_font_description(font)
	layout.set_text(c.name, -1)
	layout.set_width(max(1, (x - 12)) * Pango.SCALE)
	layout.set_ellipsize(Pango.EllipsizeMode.END)
	_w, h = layout.get_pixel_size()
	cr.set_source_rgb(1, 1, 1)
	cr.move_to(8, (top - h) / 2)
	PangoCairo.show_layout(cr, layout)
	surface.flush()
	data = bytes(surface.get_data())
	stride = surface.get_stride()
	if c.gc is None:
		c.gc = frame.create_gc()
	rows = max(1, MAX_REQUEST // stride)
	for y in range(0, top, rows):
		n = min(rows, top - y)
		frame.put_image(c.gc, 0, y, width, n, X.ZPixmap, wm.screen.root_depth, 0, data[y * stride:(y + n) * stride])
