"""Explorer's Compressed Folders, as Windows XP's: an archive opens as a folder, its files open from it
(extracted to a temporary folder), Copy and dragging extract them, Extract All runs the Extraction
Wizard, and Send To > Compressed (zipped) Folder makes a ZIP file."""

import hashlib
import os
import threading
from urllib.parse import quote, unquote

from . import ui  # noqa: F401,I001  (GTK 3, before anything imports Gtk)
from gi.repository import Gio, GLib, Gtk, Pango  # noqa: E402

from . import archive, fileops  # noqa: E402

SCHEME = "archive:"


def uri_for(path, inner=""):
	return f"{SCHEME}{Gio.File.new_for_path(path).get_uri()}#{quote(inner)}"


def parse(uri):
	"""(archive path, folder inside it) of an archive: URI."""
	rest = uri[len(SCHEME):]
	file_uri, _, inner = rest.partition("#")
	return Gio.File.new_for_uri(file_uri).get_path(), unquote(inner).strip("/")


class ArchiveRef:
	"""An item inside an archive, where Explorer has a Gio.File for files of folders."""

	def __init__(self, path, member, is_dir):
		self.path = path
		self.member = member
		self.is_dir = is_dir

	def get_uri(self):
		return uri_for(self.path, self.member)

	def get_uri_scheme(self):
		return "archive"

	def get_basename(self):
		return self.member.rsplit("/", 1)[-1]

	def get_path(self):
		return None

	def get_parent(self):
		parent = self.member.rsplit("/", 1)[0] if "/" in self.member else ""
		return ArchiveRef(self.path, parent, True)

	def equal(self, other):
		return isinstance(other, ArchiveRef) and (other.path, other.member) == (self.path, self.member)


class Listing:
	"""An archive's folders, read once and again when the file changes."""

	def __init__(self):
		self.cache = {}
		self.passwords = {}

	def folders(self, parent, path):
		mtime = os.stat(path).st_mtime
		cached = self.cache.get(path)
		if cached and cached[0] == mtime:
			return cached[1]
		password = self.passwords.get(path)
		while True:
			try:
				entries = archive.list_entries(path, password)
				break
			except archive.NeedsPassword:
				password = ask_password(parent, os.path.basename(path))
				if password is None:
					raise
				self.passwords[path] = password
		folders = archive.tree(entries)
		self.cache[path] = (mtime, folders)
		return folders

	def forget(self, path):
		self.cache.pop(path, None)


LISTING = Listing()


def ask_password(parent, name):
	d = Gtk.Dialog(title="Password needed", transient_for=parent, modal=True)
	d.add_button("OK", Gtk.ResponseType.OK)
	d.add_button("Cancel", Gtk.ResponseType.CANCEL)
	d.set_default_response(Gtk.ResponseType.OK)
	box = d.get_content_area()
	box.set_border_width(12)
	box.set_spacing(8)
	box.add(Gtk.Label(label=f"The file '{name}' is password protected. Please enter the password below.",
					  wrap=True, max_width_chars=50, xalign=0))
	entry = Gtk.Entry(visibility=False, activates_default=True)
	box.add(Gtk.Label(label="_Password:", use_underline=True, mnemonic_widget=entry, xalign=0))
	box.add(entry)
	d.show_all()
	entry.grab_focus()
	r = d.run()
	text = entry.get_text()
	d.destroy()
	return text if r == Gtk.ResponseType.OK else None


def temp_folder(path):
	"""A folder of the archive's own under ~/.cache, for files opened or copied out of it."""
	key = hashlib.sha1(path.encode()).hexdigest()[:12]
	folder = os.path.join(GLib.get_user_cache_dir(), "lindeck-explorer", key)
	os.makedirs(folder, exist_ok=True)
	return folder


def extract_members(parent, path, members):
	"""The members extracted to the temporary folder; their paths there, or None after an error."""
	dest = temp_folder(path)
	password = LISTING.passwords.get(path)
	while True:
		try:
			archive.extract(path, dest, members, password)
			break
		except archive.NeedsPassword:
			password = ask_password(parent, os.path.basename(path))
			if password is None:
				return None
			LISTING.passwords[path] = password
		except (archive.ArchiveError, OSError) as e:
			fileops.error(parent, f"Cannot extract the files: {e}", title="Compressed (zipped) Folders")
			return None
	if archive.kind(path) == "single":
		return [os.path.join(dest, archive.single_output_name(path))]
	return [os.path.join(dest, archive.safe_member(m)) for m in members]


class ExtractionWizard:
	"""Extract All: Windows XP's Compressed (zipped) Folders Extraction Wizard."""

	def __init__(self, parent, path, on_done=None):
		self.parent = parent
		self.path = path
		self.on_done = on_done
		self.cancel = threading.Event()
		a = Gtk.Assistant(title="Extraction Wizard", modal=True)
		if parent is not None:
			a.set_transient_for(parent)
		a.set_default_size(560, 380)
		self.a = a
		name = os.path.basename(path)

		welcome = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12, border_width=18)
		title = Gtk.Label(xalign=0, wrap=True)
		title.set_markup("<big><b>Welcome to the Compressed (zipped) Folders Extraction Wizard</b></big>")
		welcome.add(title)
		welcome.add(Gtk.Label(label=f"The wizard helps you copy files out of '{name}' to a location you choose. "
							  "To continue, click Next.", xalign=0, wrap=True, max_width_chars=60))
		a.append_page(welcome)
		a.set_page_type(welcome, Gtk.AssistantPageType.INTRO)
		a.set_page_title(welcome, "Welcome")
		a.set_page_complete(welcome, True)

		dest_page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, border_width=18)
		dest_page.add(Gtk.Label(label="Files inside the compressed folder will be extracted to the location you "
								"choose.", xalign=0, wrap=True, max_width_chars=60))
		self.dest = Gtk.Entry(text=archive.default_destination(path), activates_default=True)
		dest_page.add(Gtk.Label(label="_Select a folder to extract files to.", use_underline=True,
								mnemonic_widget=self.dest, xalign=0))
		row = Gtk.Box(spacing=6)
		row.pack_start(self.dest, True, True, 0)
		browse = Gtk.Button(label="B_rowse...", use_underline=True)
		browse.connect("clicked", self.browse)
		row.add(browse)
		dest_page.add(row)
		pw = Gtk.Button(label="_Password...", use_underline=True)
		pw.set_halign(Gtk.Align.START)
		pw.connect("clicked", self.password)
		dest_page.add(pw)
		self.dest.connect("changed", lambda e: a.set_page_complete(dest_page, bool(e.get_text().strip())))
		a.append_page(dest_page)
		a.set_page_type(dest_page, Gtk.AssistantPageType.CONFIRM)
		a.set_page_title(dest_page, "Select a Destination")
		a.set_page_complete(dest_page, True)

		progress_page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, border_width=18)
		self.status = Gtk.Label(label="Extracting...", xalign=0, ellipsize=Pango.EllipsizeMode.MIDDLE)
		self.bar = Gtk.ProgressBar()
		progress_page.add(self.status)
		progress_page.add(self.bar)
		a.append_page(progress_page)
		a.set_page_type(progress_page, Gtk.AssistantPageType.PROGRESS)
		a.set_page_title(progress_page, "Extracting")

		done = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12, border_width=18)
		self.done_title = Gtk.Label(xalign=0, wrap=True)
		self.done_title.set_markup("<big><b>Extraction Complete</b></big>")
		self.done_text = Gtk.Label(xalign=0, wrap=True, max_width_chars=60)
		self.show_files = Gtk.CheckButton(label="_Show extracted files", use_underline=True, active=True)
		done.add(self.done_title)
		done.add(self.done_text)
		done.add(self.show_files)
		a.append_page(done)
		a.set_page_type(done, Gtk.AssistantPageType.SUMMARY)
		a.set_page_title(done, "Extraction Complete")
		self.pages = (welcome, dest_page, progress_page, done)

		a.connect("prepare", self.on_prepare)
		a.connect("cancel", lambda *_: self.close(False))
		a.connect("close", lambda *_: self.close(True))
		a.show_all()
		a.set_title("Extraction Wizard")
		self.password_text = LISTING.passwords.get(path)

	def browse(self, *_):
		d = Gtk.FileChooserDialog(title="Select a destination", transient_for=self.a,
								  action=Gtk.FileChooserAction.SELECT_FOLDER)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.add_button("_Select", Gtk.ResponseType.ACCEPT)
		d.set_current_folder(os.path.dirname(self.path))
		if d.run() == Gtk.ResponseType.ACCEPT and d.get_filename():
			self.dest.set_text(d.get_filename())
		d.destroy()

	def password(self, *_):
		pw = ask_password(self.a, os.path.basename(self.path))
		if pw is not None:
			self.password_text = pw

	def on_prepare(self, a, page):
		# GTK names the window after the page: XP's wizard keeps its name.
		GLib.idle_add(lambda: (a.set_title("Extraction Wizard"), False)[1])
		if page is self.pages[2]:
			threading.Thread(target=self.run, args=(self.dest.get_text().strip(),), daemon=True).start()
			GLib.timeout_add(150, self.pulse)

	def pulse(self):
		if self.a.get_current_page() != 2:
			return False
		self.bar.pulse()
		return True

	def run(self, dest):
		error = None
		password = self.password_text
		while True:
			try:
				archive.extract(self.path, dest, None, password, self.cancel)
				break
			except archive.NeedsPassword:
				result = {}
				ev = threading.Event()

				def ask():
					result["pw"] = ask_password(self.a, os.path.basename(self.path))
					ev.set()

				GLib.idle_add(lambda: (ask(), False)[1])
				ev.wait()
				password = result.get("pw")
				if password is None:
					error = "The files were not extracted: no password."
					break
				LISTING.passwords[self.path] = password
			except (archive.ArchiveError, OSError) as e:
				error = str(e)
				break
		GLib.idle_add(self.finished, dest, error)

	def finished(self, dest, error):
		self.dest_done = dest
		if error:
			self.done_title.set_markup("<big><b>The files could not be extracted</b></big>")
			self.done_text.set_text(error)
			self.show_files.set_active(False)
			self.show_files.set_sensitive(False)
		else:
			self.done_text.set_text(f"Files have been successfully extracted to the following directory:\n{dest}\n\n"
									"To see your extracted files, check the box below.")
		self.a.set_page_complete(self.pages[2], True)
		self.a.next_page()
		return False

	def close(self, finished):
		self.cancel.set()
		show = finished and self.show_files.get_active() and getattr(self, "dest_done", None)
		self.a.destroy()
		if self.on_done:
			self.on_done(self.dest_done if show else None)


def send_to_zip(parent, paths, done=None):
	"""Send To > Compressed (zipped) Folder: name.zip beside the first item, a free name."""
	if not paths:
		return
	folder = os.path.dirname(paths[0])
	base = os.path.basename(paths[0])
	if not os.path.isdir(paths[0]):
		base = os.path.splitext(base)[0]
	target = os.path.join(folder, base + ".zip")
	n = 2
	while os.path.exists(target):
		target = os.path.join(folder, f"{base} ({n}).zip")
		n += 1
	error = {}

	def work():
		try:
			archive.create_zip(paths, target)
		except OSError as e:
			error["e"] = str(e)
		GLib.idle_add(finish)

	def finish():
		if "e" in error:
			fileops.error(parent, f"Cannot make the compressed folder: {error['e']}", title="Compressed (zipped) Folders")
		elif done:
			done(target)
		return False

	threading.Thread(target=work, daemon=True).start()
