"""In the session: send key chords through XTEST, then save the X screen as PNG and print the
active window's title. Usage: wmshot.py OUT.png [chord ...] (chords like super, super+e, alt+Tab)."""
import struct, sys, time, zlib
from Xlib import X, XK, Xatom, display
from Xlib.ext import xtest

d = display.Display()
root = d.screen().root

def code(name):
    alias = {"super": "Super_L", "alt": "Alt_L", "ctrl": "Control_L", "shift": "Shift_L"}
    return d.keysym_to_keycode(XK.string_to_keysym(alias.get(name, name)))

for chord in sys.argv[2:]:
    if chord.startswith("sleep"):
        time.sleep(float(chord[5:])); continue
    if chord.startswith(("down:", "up:")):
        kind, name = chord.split(":", 1)
        xtest.fake_input(d, X.KeyPress if kind == "down" else X.KeyRelease, code(name)); d.sync(); time.sleep(0.8)
        continue
    keys = [code(k) for k in chord.split("+")]
    for k in keys:
        xtest.fake_input(d, X.KeyPress, k); d.sync(); time.sleep(0.05)
    for k in reversed(keys):
        xtest.fake_input(d, X.KeyRelease, k); d.sync(); time.sleep(0.05)
    time.sleep(1.5)
g = root.get_geometry()
img = root.get_image(0, 0, g.width, g.height, X.ZPixmap, 0xffffffff)
data = img.data
rows = []
for y in range(g.height):
    line = data[y * g.width * 4:(y + 1) * g.width * 4]
    px = bytearray()
    for x in range(0, len(line), 4):
        px += bytes((line[x + 2], line[x + 1], line[x]))
    rows.append(b"\0" + bytes(px))
raw = zlib.compress(b"".join(rows), 6)
def chunk(t, b): return struct.pack(">I", len(b)) + t + b + struct.pack(">I", zlib.crc32(t + b) & 0xffffffff)
png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", g.width, g.height, 8, 2, 0, 0, 0)) + chunk(b"IDAT", raw) + chunk(b"IEND", b"")
open(sys.argv[1], "wb").write(png)
a = root.get_full_property(d.intern_atom("_NET_ACTIVE_WINDOW"), Xatom.WINDOW)
wid = a.value[0] if a else 0
name = d.create_resource_object("window", wid).get_wm_name() if wid else None
print("active:", hex(wid), name)
