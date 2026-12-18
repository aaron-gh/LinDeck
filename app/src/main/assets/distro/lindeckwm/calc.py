"""lindeck-calc: Calculator, as Windows XP's, with its Standard and Scientific views and its keys.

The display keeps the focus: its accessible name is the number shown, so a screen reader reads each
new number and result as it appears (a change of the focused object's name).

Keys: digits, . and the operators; Enter or = equals; Escape C; Delete CE; Backspace; F9 +/-; R 1/x;
@ square root (Standard) or x^2 (Scientific); % percent (Standard) or Mod (Scientific); Ctrl+L, R, M,
P: MC, MR, MS, M+; Ctrl+C, Ctrl+V copy and paste. Scientific: S sin, O cos, T tan, N ln, L log,
Y x^y, # x^3, ! n!, P pi, ( and ), I Inv, H Hyp, X Exp, M dms, V F-E, & And, | Or, ^ Xor, ~ Not,
< Lsh, ; Int, F5 to F8 Hex, Dec, Oct, Bin, F2 to F4 Degrees, Radians, Grads."""

import math
import sys
from decimal import Decimal, DivisionByZero, InvalidOperation, getcontext

from . import ui  # noqa: F401  (GTK versions)
from gi.repository import Gdk, Gio, GLib, Gtk  # noqa: E402

getcontext().prec = 32
PRECEDENCE = {"or": 1, "xor": 2, "and": 3, "lsh": 4, "+": 5, "-": 5, "*": 6, "/": 6, "mod": 6, "pow": 7, "root": 7}
BASES = {"hex": 16, "dec": 10, "oct": 8, "bin": 2}
NAMES = {
	"back": "Backspace", "ce": "Clear entry", "c": "Clear", "mc": "Memory clear", "mr": "Memory recall",
	"ms": "Memory store", "m+": "Memory add", "sqrt": "Square root", "%": "Percent", "1/x": "Reciprocal",
	"neg": "Positive negative", ".": "Decimal separator", "*": "Multiply", "/": "Divide", "-": "Subtract",
	"+": "Add", "=": "Equals", "sin": "Sine", "cos": "Cosine", "tan": "Tangent", "ln": "Natural logarithm",
	"log": "Logarithm", "pow": "x to the power of y", "cube": "x cubed", "square": "x squared",
	"fact": "Factorial", "pi": "Pi", "(": "Open parenthesis", ")": "Close parenthesis", "mod": "Modulo",
	"and": "And", "or": "Or", "xor": "Xor", "not": "Not", "lsh": "Left shift", "int": "Integer part",
	"exp": "Exponent", "dms": "Degrees minutes seconds", "fe": "Scientific notation",
}
LABELS = {"back": "Backspace", "ce": "CE", "c": "C", "mc": "MC", "mr": "MR", "ms": "MS", "m+": "M+", "sqrt": "sqrt",
		  "%": "%", "1/x": "1/x", "neg": "+/-", "pow": "x^y", "cube": "x^3", "square": "x^2", "fact": "n!",
		  "fe": "F-E", "mod": "Mod", "and": "And", "or": "Or", "xor": "Xor", "not": "Not", "lsh": "Lsh",
		  "int": "Int", "exp": "Exp", "dms": "dms", "pi": "pi", "sin": "sin", "cos": "cos", "tan": "tan",
		  "ln": "ln", "log": "log"}


def fl(x):
	"""A floating-point result as a Decimal of 15 significant digits: sin 30 is 0.5."""
	return Decimal(f"{x:.15g}")


class CalcError(Exception):
	pass


class Engine:
	def __init__(self):
		self.scientific = False
		self.base = "dec"
		self.angle = "deg"
		self.inv = False
		self.hyp = False
		self.fe = False
		self.memory = Decimal(0)
		self.clear()

	def clear(self):
		self.entry = "0"
		self.new_entry = True
		self.stack = []  # scientific: [(value, op)] and "(" markers
		self.value = None
		self.op = None
		self.last = None  # (op, operand) for = again
		self.error = None

	# --- Numbers ----------------------------------------------------------------------------------

	def current(self):
		if self.base != "dec":
			return Decimal(int(self.entry or "0", BASES[self.base]))
		try:
			return Decimal(self.entry)
		except InvalidOperation:
			return Decimal(0)

	def show(self, value):
		self.entry = self.format(value)
		self.new_entry = True

	def format(self, value):
		if self.base != "dec":
			n = int(value) & 0xFFFFFFFFFFFFFFFF
			return {16: f"{n:X}", 8: f"{n:o}", 2: f"{n:b}"}[BASES[self.base]]
		if value == 0:
			return "0"
		if self.fe or abs(value) >= Decimal("1e32") or (abs(value) < Decimal("1e-20")):
			text = f"{value:.31E}"
			mant, exp = text.split("E")
			mant = mant.rstrip("0").rstrip(".")
			return f"{mant}e{int(exp):+d}"
		text = format(value.normalize(), "f")
		if "." in text:
			text = text.rstrip("0").rstrip(".")
		return text

	def display(self):
		return self.error or self.entry

	# --- Input ------------------------------------------------------------------------------------

	def digit(self, d):
		if self.error:
			self.clear()
		if self.base != "dec" and (d == "." or int(d, 16) >= BASES[self.base]):
			return
		if self.base == "dec" and d in "ABCDEF":
			return
		if self.new_entry:
			self.entry = "0." if d == "." else d
			self.new_entry = False
			return
		if d == "." and "." in self.entry:
			return
		if len(self.entry.replace("-", "").replace(".", "")) >= 32:
			return
		self.entry = d if self.entry == "0" and d != "." else self.entry + d

	def backspace(self):
		if self.new_entry or self.error:
			return
		self.entry = self.entry[:-1] or "0"
		if self.entry == "-":
			self.entry = "0"

	def clear_entry(self):
		self.entry = "0"
		self.new_entry = True
		self.error = None

	def negate(self):
		if self.entry.startswith("-"):
			self.entry = self.entry[1:]
		elif self.entry != "0":
			self.entry = "-" + self.entry

	# --- Operations -------------------------------------------------------------------------------

	def compute(self, a, op, b):
		try:
			if op == "+":
				return a + b
			if op == "-":
				return a - b
			if op == "*":
				return a * b
			if op == "/":
				if b == 0:
					raise CalcError("Cannot divide by zero.")
				return a / b
			if op == "mod":
				if b == 0:
					raise CalcError("Cannot divide by zero.")
				return a % b
			if op == "pow":
				return fl((math.pow(float(a), float(b))))
			if op == "root":
				return fl((math.pow(float(a), 1 / float(b))))
			ia, ib = int(a), int(b)
			if op == "and":
				return Decimal(ia & ib)
			if op == "or":
				return Decimal(ia | ib)
			if op == "xor":
				return Decimal(ia ^ ib)
			if op == "lsh":
				return Decimal(ia >> ib if self.inv else ia << ib)
		except (OverflowError, ValueError, ZeroDivisionError, InvalidOperation, DivisionByZero):
			raise CalcError("Invalid input for function.") from None
		raise CalcError("Invalid input for function.")

	def binary(self, op):
		if self.error:
			return
		if op == "pow" and self.inv:
			op = "root"
		if self.scientific:
			self.binary_scientific(op)
			return
		# Standard view: each operator works on the result so far, left to right.
		if self.op is not None and not self.new_entry:
			self.value = self.compute(self.value, self.op, self.current())
			self.show(self.value)
		elif self.op is None:
			self.value = self.current()
		self.op = op
		self.new_entry = True
		self.last = None

	def binary_scientific(self, op):
		value = self.current()
		while self.stack and self.stack[-1] != "(" and PRECEDENCE[self.stack[-1][1]] >= PRECEDENCE[op]:
			left, lop = self.stack.pop()
			value = self.compute(left, lop, value)
		self.stack.append((value, op))
		self.show(value)

	def paren_open(self):
		if self.scientific:
			self.stack.append("(")
			self.new_entry = True

	def paren_close(self):
		if not self.scientific or "(" not in self.stack:
			return
		value = self.current()
		while self.stack and self.stack[-1] != "(":
			left, lop = self.stack.pop()
			value = self.compute(left, lop, value)
		self.stack.pop()
		self.show(value)

	def equals(self):
		if self.error:
			self.clear()
			return
		if self.scientific:
			value = self.current()
			while self.stack:
				item = self.stack.pop()
				if item == "(":
					continue
				left, lop = item
				value = self.compute(left, lop, value)
			self.show(value)
			return
		if self.op is not None:
			operand = self.current() if not self.new_entry or self.value is None else self.current()
			if self.new_entry and self.last is None:
				operand = self.current()
			result = self.compute(self.value, self.op, operand)
			self.last = (self.op, operand)
			self.op = None
			self.value = result
			self.show(result)
		elif self.last is not None:
			# = again: the last operation again on the result.
			result = self.compute(self.current(), self.last[0], self.last[1])
			self.value = result
			self.show(result)

	def percent(self):
		if self.value is not None:
			self.entry = self.format(self.value * self.current() / 100)
			self.new_entry = False

	def unary(self, fn):
		if self.error:
			return
		x = self.current()
		try:
			if fn == "sqrt":
				if x < 0:
					raise CalcError("Invalid input for function.")
				r = x.sqrt()
			elif fn == "1/x":
				if x == 0:
					raise CalcError("Cannot divide by zero.")
				r = 1 / x
			elif fn == "square":
				r = x.sqrt() if self.inv else x * x
			elif fn == "cube":
				r = fl((math.copysign(abs(float(x)) ** (1 / 3), float(x)))) if self.inv else x * x * x
			elif fn == "fact":
				if x < 0 or x != x.to_integral_value() or x > 3000:
					r = fl((math.gamma(float(x) + 1)))
				else:
					r = Decimal(math.factorial(int(x)))
			elif fn == "ln":
				r = fl((math.exp(float(x)))) if self.inv else x.ln()
			elif fn == "log":
				r = Decimal(10) ** x if self.inv else x.log10()
			elif fn in ("sin", "cos", "tan"):
				r = fl((self.trig(fn, float(x))))
			elif fn == "int":
				r = x - x.to_integral_value(rounding="ROUND_DOWN") if self.inv else x.to_integral_value(rounding="ROUND_DOWN")
			elif fn == "not":
				r = Decimal(~int(x))
			elif fn == "dms":
				r = self.dms(x, self.inv)
			elif fn == "pi":
				r = Decimal("3.1415926535897932384626433832795") * (2 if self.inv else 1)
			else:
				return
		except (ValueError, OverflowError, InvalidOperation, ZeroDivisionError, DivisionByZero):
			raise CalcError("Invalid input for function.") from None
		self.inv = self.hyp = False
		self.show(r)

	def trig(self, fn, x):
		to_rad = {"deg": math.pi / 180, "rad": 1.0, "grad": math.pi / 200}[self.angle]
		if self.inv:
			f = {"sin": math.asinh if self.hyp else math.asin, "cos": math.acosh if self.hyp else math.acos,
				 "tan": math.atanh if self.hyp else math.atan}[fn]
			r = f(x)
			return r if self.hyp else r / to_rad
		if self.hyp:
			return {"sin": math.sinh, "cos": math.cosh, "tan": math.tanh}[fn](x)
		r = {"sin": math.sin, "cos": math.cos, "tan": math.tan}[fn](x * to_rad)
		return 0.0 if abs(r) < 1e-15 else r

	@staticmethod
	def dms(x, back):
		"""dms: degrees to degrees.minutesseconds; Inv dms back."""
		sign = -1 if x < 0 else 1
		x = abs(x)
		if back:
			d = int(x)
			m = int((x - d) * 100)
			s = ((x - d) * 100 - m) * 100
			return sign * (Decimal(d) + Decimal(m) / 60 + s / 3600)
		d = int(x)
		mins = (x - d) * 60
		m = int(mins)
		s = (mins - m) * 60
		return sign * (Decimal(d) + Decimal(m) / 100 + s / 10000)

	def exp(self):
		"""Exp: the exponent of the number typed next."""
		if self.base == "dec" and "e" not in self.entry:
			self.entry = self.current().__str__() + "e+"
			self.new_entry = False

	# --- Memory -----------------------------------------------------------------------------------

	def memory_op(self, op):
		if op == "mc":
			self.memory = Decimal(0)
		elif op == "mr":
			self.show(self.memory)
		elif op == "ms":
			self.memory = self.current()
			self.new_entry = True
		elif op == "m+":
			self.memory += self.current()
			self.new_entry = True

	def set_base(self, base):
		value = self.current()
		self.base = base
		self.show(Decimal(int(value)) if base != "dec" else value)


class Calculator:
	def __init__(self, app):
		self.e = Engine()
		self.win = Gtk.ApplicationWindow(application=app, title="Calculator")
		self.win.set_resizable(False)
		self.win.connect("key-press-event", self.on_key)
		self.box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
		self.win.add(self.box)
		self.box.pack_start(self.build_menus(), False, False, 0)
		self.display = Gtk.Label(label="0", xalign=1, selectable=True)
		self.display.set_can_focus(True)
		self.display.get_style_context().add_class("lindeck-calc-display")
		ui.acc(self.display, name="0")
		frame = Gtk.Frame()
		frame.add(self.display)
		frame.set_border_width(6)
		self.box.add(frame)
		self.memory_label = Gtk.Label(label="")
		self.pad = Gtk.Box()
		self.box.add(self.pad)
		self.build_standard()
		self.win.show_all()
		self.display.grab_focus()

	def build_menus(self):
		bar = Gtk.MenuBar()
		accel = Gtk.AccelGroup()
		self.win.add_accel_group(accel)

		def menu(label):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			m = Gtk.Menu()
			item.set_submenu(m)
			bar.append(item)
			return m

		e = menu("_Edit")
		for label, cb, key in (("_Copy", self.copy, "<Control>c"), ("_Paste", self.paste, "<Control>v")):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			item.connect("activate", lambda _i, f=cb: f())
			k, m = Gtk.accelerator_parse(key)
			item.get_child().set_accel(k, m)
			e.append(item)
		v = menu("_View")
		self.v_std = Gtk.RadioMenuItem.new_with_mnemonic(None, "S_tandard")
		self.v_sci = Gtk.RadioMenuItem.new_with_mnemonic_from_widget(self.v_std, "_Scientific")
		self.v_std.set_active(True)
		self.v_sci.connect("toggled", lambda i: self.set_scientific(i.get_active()))
		v.append(self.v_std)
		v.append(self.v_sci)
		h = menu("_Help")
		about = Gtk.MenuItem.new_with_mnemonic("_About Calculator")
		about.connect("activate", lambda *_: self.about())
		h.append(about)
		return bar

	def button(self, key, label=None):
		b = Gtk.Button(label=label or LABELS.get(key, key))
		b.set_focus_on_click(False)
		ui.acc(b, name=NAMES.get(key, label or key))
		b.connect("clicked", lambda *_: self.press(key))
		return b

	def build_standard(self):
		for child in self.pad.get_children():
			child.destroy()
		grid = Gtk.Grid(column_spacing=4, row_spacing=4, border_width=6, column_homogeneous=True)
		top = Gtk.Box(spacing=4)
		top.pack_start(self.memory_label, True, True, 0)
		for k in ("back", "ce", "c"):
			top.pack_start(self.button(k), True, True, 0)
		grid.attach(top, 0, 0, 6, 1)
		rows = [("mc", "7", "8", "9", "/", "sqrt"), ("mr", "4", "5", "6", "*", "%"), ("ms", "1", "2", "3", "-", "1/x"),
				("m+", "0", "neg", ".", "+", "=")]
		for r, row in enumerate(rows, start=1):
			for c, k in enumerate(row):
				grid.attach(self.button(k), c, r, 1, 1)
		self.pad.pack_start(grid, True, True, 0)
		self.pad.show_all()

	def build_scientific(self):
		for child in self.pad.get_children():
			child.destroy()
		outer = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4, border_width=6)
		modes = Gtk.Box(spacing=12)
		group = None
		self.base_buttons = {}
		for key, label in (("hex", "_Hex"), ("dec", "_Dec"), ("oct", "_Oct"), ("bin", "_Bin")):
			rb = Gtk.RadioButton.new_with_mnemonic_from_widget(group, label)
			group = group or rb
			rb.set_active(key == self.e.base)
			rb.connect("toggled", lambda b, k=key: b.get_active() and self.set_base(k))
			modes.add(rb)
			self.base_buttons[key] = rb
		modes.add(Gtk.Separator(orientation=Gtk.Orientation.VERTICAL))
		group = None
		self.angle_buttons = {}
		for key, label in (("deg", "D_egrees"), ("rad", "R_adians"), ("grad", "_Grads")):
			rb = Gtk.RadioButton.new_with_mnemonic_from_widget(group, label)
			group = group or rb
			rb.set_active(key == self.e.angle)
			rb.connect("toggled", lambda b, k=key: b.get_active() and setattr(self.e, "angle", k))
			modes.add(rb)
			self.angle_buttons[key] = rb
		outer.add(modes)
		flags = Gtk.Box(spacing=12)
		self.inv_check = Gtk.CheckButton(label="_Inv", use_underline=True)
		self.inv_check.connect("toggled", lambda b: setattr(self.e, "inv", b.get_active()))
		self.hyp_check = Gtk.CheckButton(label="H_yp", use_underline=True)
		self.hyp_check.connect("toggled", lambda b: setattr(self.e, "hyp", b.get_active()))
		flags.add(self.inv_check)
		flags.add(self.hyp_check)
		flags.pack_start(self.memory_label, True, True, 0)
		for k in ("back", "ce", "c"):
			flags.add(self.button(k))
		outer.add(flags)
		grid = Gtk.Grid(column_spacing=4, row_spacing=4, column_homogeneous=True)
		rows = [
			("fe", "(", ")", "mc", "7", "8", "9", "/", "mod", "and"),
			("dms", "exp", "ln", "mr", "4", "5", "6", "*", "or", "xor"),
			("sin", "pow", "log", "ms", "1", "2", "3", "-", "lsh", "not"),
			("cos", "cube", "fact", "m+", "0", "neg", ".", "+", "=", "int"),
			("tan", "square", "1/x", "pi", "A", "B", "C", "D", "E", "F"),
		]
		for r, row in enumerate(rows):
			for c, k in enumerate(row):
				grid.attach(self.button(k), c, r, 1, 1)
		outer.add(grid)
		self.pad.pack_start(outer, True, True, 0)
		self.pad.show_all()

	def set_scientific(self, on):
		self.e.scientific = on
		if not on and self.e.base != "dec":
			self.e.set_base("dec")
		self.e.clear()
		(self.build_scientific if on else self.build_standard)()
		self.update()
		self.display.grab_focus()

	def set_base(self, base):
		self.e.set_base(base)
		self.update()

	def press(self, key):
		e = self.e
		try:
			if len(key) == 1 and key in "0123456789ABCDEF.":
				e.digit(key)
			elif key in ("+", "-", "*", "/", "pow", "mod", "and", "or", "xor", "lsh"):
				e.binary(key)
			elif key == "=":
				e.equals()
			elif key == "c":
				e.clear()
			elif key == "ce":
				e.clear_entry()
			elif key == "back":
				e.backspace()
			elif key == "neg":
				e.negate()
			elif key == "%":
				e.percent()
			elif key in ("mc", "mr", "ms", "m+"):
				e.memory_op(key)
			elif key == "(":
				e.paren_open()
			elif key == ")":
				e.paren_close()
			elif key == "fe":
				e.fe = not e.fe
				e.show(e.current())
			elif key == "exp":
				e.exp()
			else:
				e.unary(key)
		except CalcError as err:
			e.error = str(err)
			e.new_entry = True
		if self.e.scientific:
			self.inv_check.set_active(e.inv)
			self.hyp_check.set_active(e.hyp)
		self.update()

	def update(self):
		text = self.e.display()
		self.display.set_text(text)
		ui.acc(self.display, name=text)
		self.memory_label.set_text("M" if self.e.memory else "")
		ui.acc(self.memory_label, name="Memory" if self.e.memory else "")

	def on_key(self, win, event):
		name = Gdk.keyval_name(event.keyval) or ""
		ctrl = bool(event.state & Gdk.ModifierType.CONTROL_MASK)
		ch = chr(Gdk.keyval_to_unicode(event.keyval)) if Gdk.keyval_to_unicode(event.keyval) else ""
		sci = self.e.scientific
		if ctrl:
			key = {"l": "mc", "r": "mr", "m": "ms", "p": "m+"}.get(name.lower())
			if key:
				self.press(key)
				return True
			if name.lower() == "c":
				self.copy()
				return True
			if name.lower() == "v":
				self.paste()
				return True
			return False
		simple = {"Return": "=", "KP_Enter": "=", "Escape": "c", "Delete": "ce", "KP_Delete": "ce", "BackSpace": "back",
				  "F9": "neg"}
		if name in simple:
			self.press(simple[name])
			return True
		if sci and name in ("F5", "F6", "F7", "F8"):
			self.base_buttons[{"F5": "hex", "F6": "dec", "F7": "oct", "F8": "bin"}[name]].set_active(True)
			return True
		if sci and name in ("F2", "F3", "F4"):
			self.angle_buttons[{"F2": "deg", "F3": "rad", "F4": "grad"}[name]].set_active(True)
			return True
		if ch in "0123456789.,":
			self.press("." if ch == "," else ch)
			return True
		if sci and self.e.base == "hex" and ch.upper() in "ABCDEF" and ch:
			self.press(ch.upper())
			return True
		chars = {"+": "+", "-": "-", "*": "*", "/": "/", "=": "=", "r": "1/x", "R": "1/x"}
		if sci:
			chars.update({"%": "mod", "@": "square", "s": "sin", "o": "cos", "t": "tan", "n": "ln", "l": "log",
						  "y": "pow", "#": "cube", "!": "fact", "p": "pi", "(": "(", ")": ")", "x": "exp", "m": "dms",
						  "v": "fe", "&": "and", "|": "or", "^": "xor", "~": "not", "<": "lsh", ";": "int"})
			if ch in ("i", "I"):
				self.inv_check.set_active(not self.inv_check.get_active())
				return True
			if ch in ("h", "H"):
				self.hyp_check.set_active(not self.hyp_check.get_active())
				return True
		else:
			chars.update({"%": "%", "@": "sqrt"})
		if ch in chars:
			self.press(chars[ch])
			return True
		return False

	def copy(self):
		Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).set_text(self.e.display(), -1)

	def paste(self):
		text = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).wait_for_text() or ""
		for ch in text.strip():
			if ch in "0123456789.":
				self.press(ch)
			elif ch in "+-*/":
				self.press(ch)
			elif ch == "=":
				self.press("=")

	def about(self):
		d = Gtk.AboutDialog(transient_for=self.win, modal=True, program_name="Calculator",
							comments="LinDeck's calculator.", logo_icon_name="accessories-calculator")
		d.run()
		d.destroy()


class CalcApp(Gtk.Application):
	def __init__(self):
		super().__init__(application_id="io.github.aaron_gh.LinDeckCalculator", flags=Gio.ApplicationFlags.NON_UNIQUE)

	def do_activate(self):
		Calculator(self).win.present()


def main():
	GLib.set_prgname("lindeck-calc")
	GLib.set_application_name("Calculator")
	Gtk.Window.set_default_icon_name("accessories-calculator")
	provider = Gtk.CssProvider()
	provider.load_from_data(b".lindeck-calc-display { font-size: 160%; padding: 6px; background: #ffffff; color: #000000; }")
	Gtk.StyleContext.add_provider_for_screen(Gdk.Screen.get_default(), provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
	ui.name_dialogs()
	return CalcApp().run(sys.argv[:1])
