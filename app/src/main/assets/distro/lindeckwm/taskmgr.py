"""lindeck-taskmgr: Task Manager as in Windows XP, with Applications, Processes and Performance tabs.

It reads /proc and the window manager's window list and nothing else, and only while its window
shows. Rows change in place: the focused row stays focused as the numbers change."""

import os
import pwd
import signal
import sys
import time

from . import ui  # noqa: F401  (GTK versions)
from gi.repository import Gdk, GLib, GObject, Gtk  # noqa: E402
from Xlib import X, Xatom, display, error  # noqa: E402
from Xlib.protocol import event as xevent  # noqa: E402

CLK = os.sysconf("SC_CLK_TCK")
PAGE = os.sysconf("SC_PAGE_SIZE")
SPEEDS = {"high": 500, "normal": 1000, "low": 4000, "paused": 0}


def read(path):
	try:
		with open(path, "rb") as f:
			return f.read().decode("utf-8", "replace")
	except OSError:
		return ""


def cpu_times():
	line = read("/proc/stat").split("\n", 1)[0].split()[1:]
	vals = [int(v) for v in line[:8]]
	idle = vals[3] + vals[4]
	return sum(vals), idle


def meminfo():
	out = {}
	for line in read("/proc/meminfo").splitlines():
		k, _, v = line.partition(":")
		parts = v.split()
		if parts:
			out[k] = int(parts[0])
	return out


def kb(n):
	return f"{n:,} K"


class Windows:
	"""The window manager's windows through EWMH: _NET_CLIENT_LIST, titles, close and activate."""

	def __init__(self):
		try:
			self.dpy = display.Display()
		except Exception:  # noqa: BLE001
			self.dpy = None
			return
		self.dpy.set_error_handler(lambda *a: None)
		self.root = self.dpy.screen().root
		self.a = {n: self.dpy.intern_atom(n) for n in (
			"_NET_CLIENT_LIST", "_NET_WM_NAME", "UTF8_STRING", "_NET_WM_STATE", "_NET_WM_STATE_SKIP_TASKBAR",
			"_NET_WM_WINDOW_TYPE", "_NET_WM_WINDOW_TYPE_NORMAL", "_NET_WM_WINDOW_TYPE_DIALOG", "_NET_WM_PID",
			"_NET_CLOSE_WINDOW", "_NET_ACTIVE_WINDOW", "WM_TRANSIENT_FOR")}

	def list(self):
		"""[(window id, title, pid)] of the windows with a taskbar button."""
		if self.dpy is None:
			return []
		out = []
		try:
			prop = self.root.get_full_property(self.a["_NET_CLIENT_LIST"], Xatom.WINDOW)
		except error.XError:
			return []
		for wid in prop.value if prop else ():
			w = self.dpy.create_resource_object("window", wid)
			try:
				state = w.get_full_property(self.a["_NET_WM_STATE"], Xatom.ATOM)
				if state and self.a["_NET_WM_STATE_SKIP_TASKBAR"] in state.value:
					continue
				types = w.get_full_property(self.a["_NET_WM_WINDOW_TYPE"], Xatom.ATOM)
				if types and not set(types.value) & {self.a["_NET_WM_WINDOW_TYPE_NORMAL"], self.a["_NET_WM_WINDOW_TYPE_DIALOG"]}:
					continue
				if w.get_wm_transient_for():
					continue
				name = w.get_full_property(self.a["_NET_WM_NAME"], self.a["UTF8_STRING"])
				title = name.value.decode("utf-8", "replace") if name and name.value else (w.get_wm_name() or "")
				if isinstance(title, bytes):
					title = title.decode("latin-1")
				pid = w.get_full_property(self.a["_NET_WM_PID"], Xatom.CARDINAL)
				out.append((wid, title, pid.value[0] if pid else 0))
			except error.XError:
				continue
		return out

	def message(self, wid, atom, data):
		w = self.dpy.create_resource_object("window", wid)
		ev = xevent.ClientMessage(window=w, client_type=atom, data=(32, data + [0] * (5 - len(data))))
		self.root.send_event(ev, event_mask=X.SubstructureRedirectMask | X.SubstructureNotifyMask)
		self.dpy.flush()

	def close(self, wid):
		self.message(wid, self.a["_NET_CLOSE_WINDOW"], [X.CurrentTime, 2])

	def activate(self, wid):
		self.message(wid, self.a["_NET_ACTIVE_WINDOW"], [2, X.CurrentTime, 0])


class TaskManager:
	def __init__(self, app):
		self.app = app
		self.win = Gtk.ApplicationWindow(application=app, title="Task Manager")
		self.win.set_default_size(560, 520)
		self.win.connect("key-press-event", self.on_key)
		self.windows = Windows()
		self.user = pwd.getpwuid(os.getuid()).pw_name
		self.all_users = False
		self.prev_cpu = cpu_times()
		self.prev_proc = {}
		self.prev_time = time.monotonic()
		self.cpu_percent = 0
		self.history = []
		self.timer = 0
		self.speed = "normal"
		self.users = {}

		box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
		self.win.add(box)
		box.pack_start(self.build_menus(), False, False, 0)
		self.notebook = Gtk.Notebook()
		self.notebook.set_border_width(6)
		box.pack_start(self.notebook, True, True, 0)
		self.notebook.append_page(self.build_apps(), Gtk.Label.new_with_mnemonic("_Applications"))
		self.notebook.append_page(self.build_procs(), Gtk.Label.new_with_mnemonic("_Processes"))
		self.notebook.append_page(self.build_perf(), Gtk.Label.new_with_mnemonic("Pe_rformance"))
		self.notebook.connect("switch-page", lambda *_: GLib.idle_add(self.update))
		self.status = Gtk.Statusbar()
		box.pack_end(self.status, False, False, 0)
		self.win.connect("map", lambda *_: self.start_timer())
		self.win.connect("unmap", lambda *_: self.stop_timer())
		self.win.show_all()
		self.update()
		self.apps_view.grab_focus()

	# --- Building -----------------------------------------------------------------------------

	def build_menus(self):
		bar = Gtk.MenuBar()

		def menu(label):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			m = Gtk.Menu()
			item.set_submenu(m)
			bar.append(item)
			return m

		def add(m, label, cb, accel=None):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			item.connect("activate", lambda *_: cb())
			if accel:
				key, mods = Gtk.accelerator_parse(accel)
				item.get_child().set_accel(key, mods)
			m.append(item)

		f = menu("_File")
		add(f, "_New Task (Run...)", self.new_task)
		f.append(Gtk.SeparatorMenuItem())
		add(f, "E_xit Task Manager", self.win.close)
		o = menu("_Options")
		top = Gtk.CheckMenuItem.new_with_mnemonic("_Always On Top")
		top.set_active(True)
		self.win.set_keep_above(True)
		top.connect("toggled", lambda i: self.win.set_keep_above(i.get_active()))
		o.append(top)
		v = menu("_View")
		add(v, "_Refresh Now", self.update, "F5")
		speed = Gtk.MenuItem.new_with_mnemonic("_Update Speed")
		sub = Gtk.Menu()
		group = None
		for key, label in (("high", "_High"), ("normal", "_Normal"), ("low", "_Low"), ("paused", "_Paused")):
			item = Gtk.RadioMenuItem.new_with_mnemonic_from_widget(group, label)
			group = item
			item.set_active(key == self.speed)
			item.connect("toggled", lambda i, k=key: i.get_active() and self.set_speed(k))
			sub.append(item)
		speed.set_submenu(sub)
		v.append(speed)
		h = menu("_Help")
		add(h, "_About Task Manager", self.about)
		return bar

	def list_view(self, store, columns, name):
		view = Gtk.TreeView(model=store, enable_search=False)
		ui.acc(view, name=name)
		for i, (title, xalign, sort) in enumerate(columns):
			cell = Gtk.CellRendererText(xalign=xalign)
			col = Gtk.TreeViewColumn(title, cell, text=i)
			col.set_resizable(True)
			col.set_sort_column_id(sort)
			if i == 0:
				col.set_expand(True)
			view.append_column(col)
		sw = Gtk.ScrolledWindow()
		sw.add(view)
		return view, sw

	def build_apps(self):
		# Task, Status, window id
		self.apps = Gtk.ListStore(str, str, GObject.TYPE_UINT64)
		self.apps_view, sw = self.list_view(self.apps, [("Task", 0.0, 0), ("Status", 0.0, 1)], "Tasks")
		self.apps_view.connect("row-activated", lambda *_: self.switch_to())
		page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, border_width=6)
		page.pack_start(sw, True, True, 0)
		buttons = Gtk.Box(spacing=6)
		for label, cb in (("_End Task", self.end_task), ("_Switch To", self.switch_to), ("_New Task...", self.new_task)):
			b = Gtk.Button(label=label, use_underline=True)
			b.connect("clicked", lambda *_, c=cb: c())
			buttons.pack_end(b, False, False, 0)
		page.pack_start(buttons, False, False, 0)
		return page

	def build_procs(self):
		# Image Name, User Name, CPU, Mem Usage, pid, cpu number, memory number
		self.procs = Gtk.ListStore(str, str, str, str, int, GObject.TYPE_DOUBLE, GObject.TYPE_INT64)
		self.procs.set_sort_column_id(0, Gtk.SortType.ASCENDING)
		self.procs_view, sw = self.list_view(
			self.procs,
			[("Image Name", 0.0, 0), ("User Name", 0.0, 1), ("CPU", 1.0, 5), ("Mem Usage", 1.0, 6), ("PID", 1.0, 4)],
			"Processes",
		)
		page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, border_width=6)
		page.pack_start(sw, True, True, 0)
		row = Gtk.Box(spacing=6)
		self.all_check = Gtk.CheckButton(label="_Show processes from all users", use_underline=True)
		self.all_check.connect("toggled", lambda c: (setattr(self, "all_users", c.get_active()), self.update()))
		row.pack_start(self.all_check, False, False, 0)
		end = Gtk.Button(label="_End Process", use_underline=True)
		end.connect("clicked", lambda *_: self.end_process())
		row.pack_end(end, False, False, 0)
		page.pack_start(row, False, False, 0)
		return page

	def build_perf(self):
		grid = Gtk.Grid(column_spacing=24, row_spacing=6, border_width=12)
		self.perf = {}
		rows = [
			("CPU Usage", "cpu"), ("CPU Usage History", "history"), ("Totals", None), ("Processes", "procs"),
			("Threads", "threads"), ("Physical Memory (K)", None), ("Total", "mem_total"),
			("Available", "mem_avail"), ("System Cache", "mem_cache"), ("Commit Charge (K)", None),
			("Total", "commit"), ("Limit", "commit_limit"), ("Up Time", "uptime"),
		]
		for i, (label, key) in enumerate(rows):
			if key is None:
				h = Gtk.Label(xalign=0)
				h.set_markup(f"<b>{GLib.markup_escape_text(label)}</b>")
				grid.attach(h, 0, i, 2, 1)
				continue
			name = Gtk.Label(label=label, xalign=0)
			value = Gtk.Label(xalign=1)
			# Each line one focusable item, read with its label as a list item is.
			value.set_can_focus(True)
			value.set_selectable(True)
			grid.attach(name, 0, i, 1, 1)
			grid.attach(value, 1, i, 1, 1)
			self.perf[key] = (value, label)
		sw = Gtk.ScrolledWindow()
		sw.add(grid)
		return sw

	# --- Updating -----------------------------------------------------------------------------

	def start_timer(self):
		self.stop_timer()
		ms = SPEEDS[self.speed]
		if ms:
			self.timer = GLib.timeout_add(ms, self.tick)

	def stop_timer(self):
		if self.timer:
			GLib.source_remove(self.timer)
			self.timer = 0

	def set_speed(self, key):
		self.speed = key
		self.start_timer()

	def tick(self):
		self.update()
		return True

	def username(self, uid):
		if uid not in self.users:
			try:
				self.users[uid] = pwd.getpwuid(uid).pw_name
			except KeyError:
				self.users[uid] = str(uid)
		return self.users[uid]

	def scan(self):
		"""Every process: pid -> (name, uid, cpu ticks, resident kB, threads)."""
		out = {}
		for entry in os.listdir("/proc"):
			if not entry.isdigit():
				continue
			stat = read(f"/proc/{entry}/stat")
			if not stat:
				continue
			r = stat.rfind(")")
			name = stat[stat.find("(") + 1:r]
			fields = stat[r + 2:].split()
			try:
				ticks = int(fields[11]) + int(fields[12])
				threads = int(fields[17])
				rss = int(fields[21]) * PAGE // 1024
				uid = os.stat(f"/proc/{entry}").st_uid
			except (IndexError, ValueError, OSError):
				continue
			out[int(entry)] = (name, uid, ticks, rss, threads)
		return out

	def update(self):
		now = time.monotonic()
		total, idle = cpu_times()
		ptotal, pidle = self.prev_cpu
		dt = total - ptotal
		# The first reading, or one right after another, says nothing yet.
		if dt >= CLK // 10:
			self.cpu_percent = max(0, min(100, round(100 * (dt - (idle - pidle)) / dt)))
		self.prev_cpu = (total, idle)
		self.history = (self.history + [self.cpu_percent])[-10:]
		page = self.notebook.get_current_page()
		procs = self.scan()
		elapsed_ticks = max(1e-6, (now - self.prev_time) * CLK * (os.cpu_count() or 1))
		if page == 0:
			self.update_apps()
		elif page == 1:
			self.update_procs(procs, elapsed_ticks)
		self.prev_proc = {pid: p[2] for pid, p in procs.items()}
		self.prev_time = now
		mem = meminfo()
		commit = mem.get("Committed_AS", 0)
		if page == 2:
			self.update_perf(procs, mem)
		self.status.remove_all(0)
		self.status.push(0, f"Processes: {len(procs)}    CPU Usage: {self.cpu_percent}%    "
							f"Commit Charge: {commit // 1024}M / {mem.get('CommitLimit', 0) // 1024}M")
		return False

	def update_apps(self):
		# As in Windows XP, Task Manager's own window is not in the list.
		wins = [w for w in self.windows.list() if w[2] != os.getpid()]
		by_id = {wid: title for wid, title, _pid in wins}
		it = self.apps.get_iter_first()
		seen = set()
		while it is not None:
			wid = self.apps[it][2]
			if wid not in by_id:
				if not self.apps.remove(it):
					it = None
				continue
			if self.apps[it][0] != by_id[wid]:
				self.apps[it][0] = by_id[wid]
			seen.add(wid)
			it = self.apps.iter_next(it)
		for wid, title, _pid in wins:
			if wid not in seen:
				self.apps.append([title, "Running", wid])
		if self.apps_view.get_cursor()[0] is None and len(self.apps):
			self.apps_view.set_cursor(Gtk.TreePath.new_first(), None, False)

	def update_procs(self, procs, elapsed_ticks):
		shown = {}
		for pid, (name, uid, ticks, rss, _threads) in procs.items():
			if not self.all_users and self.username(uid) != self.user:
				continue
			prev = self.prev_proc.get(pid, ticks)
			cpu = 100.0 * (ticks - prev) / elapsed_ticks
			shown[pid] = (name, self.username(uid), cpu, rss)
		it = self.procs.get_iter_first()
		while it is not None:
			pid = self.procs[it][4]
			if pid not in shown:
				if not self.procs.remove(it):
					it = None
				continue
			name, user, cpu, rss = shown.pop(pid)
			row = self.procs[it]
			cpu_text = f"{round(cpu):02d}"
			if row[2] != cpu_text:
				row[2] = cpu_text
				row[5] = cpu
			mem_text = kb(rss)
			if row[3] != mem_text:
				row[3] = mem_text
				row[6] = rss
			it = self.procs.iter_next(it)
		for pid, (name, user, cpu, rss) in shown.items():
			self.procs.append([name, user, f"{round(cpu):02d}", kb(rss), pid, cpu, rss])
		if self.procs_view.get_cursor()[0] is None and len(self.procs):
			self.procs_view.set_cursor(Gtk.TreePath.new_first(), None, False)

	def update_perf(self, procs, mem):
		uptime = float(read("/proc/uptime").split()[0] or 0)
		h, rem = divmod(int(uptime), 3600)
		m, s = divmod(rem, 60)
		values = {
			"cpu": f"{self.cpu_percent} %",
			"history": ", ".join(f"{v}%" for v in self.history[-5:]),
			"procs": f"{len(procs):,}",
			"threads": f"{sum(p[4] for p in procs.values()):,}",
			"mem_total": f"{mem.get('MemTotal', 0):,}",
			"mem_avail": f"{mem.get('MemAvailable', 0):,}",
			"mem_cache": f"{mem.get('Cached', 0):,}",
			"commit": f"{mem.get('Committed_AS', 0):,}",
			"commit_limit": f"{mem.get('CommitLimit', 0):,}",
			"uptime": f"{h}:{m:02d}:{s:02d}",
		}
		for key, (label, title) in self.perf.items():
			v = values.get(key, "")
			if label.get_text() != v:
				label.set_text(v)
				ui.acc(label, name=f"{title} {v}")

	# --- Actions ------------------------------------------------------------------------------

	def selected(self, view, col):
		model, it = view.get_selection().get_selected() if view.get_selection().get_mode() != Gtk.SelectionMode.MULTIPLE else (None, None)
		if it is None:
			path, _ = view.get_cursor()
			if path is None:
				return None
			return view.get_model()[path][col]
		return model[it][col]

	def end_task(self):
		wid = self.selected(self.apps_view, 2)
		if wid:
			self.windows.close(wid)
			GLib.timeout_add(500, lambda: (self.update(), False)[1])

	def switch_to(self):
		wid = self.selected(self.apps_view, 2)
		if wid:
			self.windows.activate(wid)

	def end_process(self):
		pid = self.selected(self.procs_view, 4)
		if not pid:
			return
		name = self.selected(self.procs_view, 0)
		d = Gtk.MessageDialog(
			transient_for=self.win, modal=True, message_type=Gtk.MessageType.WARNING, buttons=Gtk.ButtonsType.YES_NO,
			text="WARNING: Terminating a process can cause undesired results including loss of data and system "
				 "instability. The process will not be given the chance to save its state or data before it is "
				 f"terminated. Are you sure you want to terminate the process {name}?",
		)
		d.set_title("Task Manager Warning")
		r = d.run()
		d.destroy()
		if r != Gtk.ResponseType.YES:
			return
		try:
			os.kill(pid, signal.SIGTERM)
			GLib.timeout_add(2000, self.kill_if_alive, pid)
		except OSError as e:
			m = Gtk.MessageDialog(transient_for=self.win, modal=True, message_type=Gtk.MessageType.ERROR,
								  buttons=Gtk.ButtonsType.OK, text=f"Unable to Terminate Process: {e.strerror}")
			m.set_title("Unable to Terminate Process")
			m.run()
			m.destroy()
		self.update()

	@staticmethod
	def kill_if_alive(pid):
		try:
			os.kill(pid, signal.SIGKILL)
		except OSError:
			pass
		return False

	def new_task(self):
		d = Gtk.Dialog(title="Create New Task", transient_for=self.win, modal=True)
		d.add_button("OK", Gtk.ResponseType.OK)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(Gtk.ResponseType.OK)
		box = d.get_content_area()
		box.set_border_width(12)
		box.set_spacing(8)
		box.add(Gtk.Label(label="Type the name of a program, folder, document, or Internet resource, and LinDeck "
								"will open it for you.", wrap=True, max_width_chars=45, xalign=0))
		entry = Gtk.Entry(activates_default=True)
		row = Gtk.Box(spacing=8)
		row.add(Gtk.Label(label="_Open:", use_underline=True, mnemonic_widget=entry))
		row.pack_start(entry, True, True, 0)
		box.add(row)
		d.show_all()
		while d.run() == Gtk.ResponseType.OK:
			from . import apps

			text = entry.get_text().strip()
			if text and apps.run_command(text):
				break
			m = Gtk.MessageDialog(transient_for=d, modal=True, message_type=Gtk.MessageType.ERROR,
								  buttons=Gtk.ButtonsType.OK,
								  text=f"LinDeck cannot find '{text}'. Make sure you typed the name correctly, and then try again.")
			m.run()
			m.destroy()
		d.destroy()

	def about(self):
		d = Gtk.AboutDialog(transient_for=self.win, modal=True, program_name="Task Manager",
							comments="LinDeck's Task Manager.", logo_icon_name="utilities-system-monitor")
		d.run()
		d.destroy()

	def on_key(self, win, event):
		name = Gdk.keyval_name(event.keyval)
		focus = win.get_focus()
		if name in ("Delete", "KP_Delete"):
			if focus is self.procs_view:
				self.end_process()
				return True
			if focus is self.apps_view:
				self.end_task()
				return True
		return False


class TaskManagerApp(Gtk.Application):
	def __init__(self):
		super().__init__(application_id="io.github.aaron_gh.LinDeckTaskManager")
		self.tm = None

	def do_activate(self):
		if self.tm is None:
			self.tm = TaskManager(self)
		self.tm.win.present()


def main():
	GLib.set_prgname("lindeck-taskmgr")
	GLib.set_application_name("Task Manager")
	Gtk.Window.set_default_icon_name("utilities-system-monitor")
	ui.name_dialogs()
	return TaskManagerApp().run(sys.argv[:1])
