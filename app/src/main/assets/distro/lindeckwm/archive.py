"""Archives for Explorer's Compressed Folders, as Windows XP opens ZIP files: listing, extracting and
making ZIP files.

Formats: ZIP (Python's zipfile; 7-Zip for what it can't read, such as AES encryption), tar and its
compressed forms (.tar.gz, .tgz, .tar.bz2, .tar.xz, .tar.zst, .tar.lz4, .tar.lz, .tar.Z, by Python's
tarfile or bsdtar), 7z, RAR (4 and 5), CAB, ISO, ARJ, LZH, CPIO, RPM, DEB, WIM, DMG and the other
formats of 7-Zip and libarchive, and single compressed files (.gz, .bz2, .xz, .zst, .lz4, .lzma, .lz,
.Z), which extract to the file without the extension."""

import bz2
import datetime
import gzip
import lzma
import os
import re
import shutil
import stat
import subprocess
import tarfile
import zipfile

try:
	from compression import zstd
except ImportError:
	zstd = None

TAR_SUFFIXES = (".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz", ".tbz2", ".tb2", ".tar.xz", ".txz", ".tar.zst",
				".tzst", ".tar.lz4", ".tlz4", ".tar.lz", ".tar.lzma", ".tlz", ".tar.z", ".taz")
SINGLE_SUFFIXES = {".gz": "gzip", ".bz2": "bzip2", ".xz": "xz", ".zst": "zstd", ".zstd": "zstd", ".lz4": "lz4",
				   ".lzma": "lzma", ".lz": "lzip", ".z": "compress"}
ZIP_SUFFIXES = (".zip", ".jar", ".xpi", ".apk", ".epub", ".zipx", ".cbz", ".whl")
SEVEN_ZIP_SUFFIXES = (".7z", ".rar", ".cbr", ".cb7", ".cab", ".iso", ".arj", ".lzh", ".lha", ".cpio", ".rpm",
					  ".deb", ".wim", ".dmg", ".msi", ".chm", ".vhd", ".squashfs", ".udf", ".xar", ".ar", ".a",
					  ".001", ".r00", ".nsis", ".ace")
#: The MIME types Explorer opens as Compressed Folders (its desktop entry, lindeck-wm-setup.sh).
MIME_TYPES = [
	"application/zip", "application/x-zip-compressed", "application/x-7z-compressed", "application/vnd.rar",
	"application/x-rar", "application/x-rar-compressed", "application/x-tar", "application/x-compressed-tar",
	"application/x-bzip-compressed-tar", "application/x-xz-compressed-tar", "application/x-zstd-compressed-tar",
	"application/x-lz4-compressed-tar", "application/x-lzip-compressed-tar", "application/x-lzma-compressed-tar",
	"application/x-tarz", "application/gzip", "application/x-gzip", "application/x-bzip", "application/x-bzip2",
	"application/x-xz", "application/zstd", "application/x-zstd", "application/x-lz4", "application/x-lzma",
	"application/x-lzip", "application/x-compress", "application/vnd.ms-cab-compressed", "application/x-cpio",
	"application/x-rpm", "application/vnd.debian.binary-package", "application/x-iso9660-image", "application/x-arj",
	"application/x-lha", "application/x-java-archive", "application/x-archive", "application/x-cd-image",
]


class NeedsPassword(Exception):
	"""The archive, or the files in it, are encrypted: the password is asked for."""


class ArchiveError(Exception):
	pass


class Entry:
	__slots__ = ("name", "is_dir", "size", "mtime", "encrypted")

	def __init__(self, name, is_dir, size=0, mtime=None, encrypted=False):
		self.name = name.strip("/")
		self.is_dir = is_dir
		self.size = size or 0
		self.mtime = mtime
		self.encrypted = encrypted


def lower_name(path):
	return os.path.basename(path).lower()


def kind(path):
	""""zip", "tar", "7z", "single" or None (not an archive Explorer opens)."""
	name = lower_name(path)
	if name.endswith(TAR_SUFFIXES):
		return "tar"
	if name.endswith(ZIP_SUFFIXES):
		return "zip"
	if name.endswith(SEVEN_ZIP_SUFFIXES) or re.search(r"\.(7z|rar|zip)\.0*1$|\.part0*1\.rar$", name):
		return "7z"
	for suffix in SINGLE_SUFFIXES:
		if name.endswith(suffix):
			return "single"
	return None


def is_archive(path):
	return os.path.isfile(path) and kind(path) is not None


def single_output_name(path):
	name = os.path.basename(path)
	for suffix in sorted(SINGLE_SUFFIXES, key=len, reverse=True):
		if name.lower().endswith(suffix):
			return name[: -len(suffix)] or name + ".out"
	return name + ".out"


def default_destination(path):
	"""Windows XP's: a folder named after the archive next to it; a single compressed file extracts beside it."""
	folder = os.path.dirname(path)
	if kind(path) == "single":
		return folder
	name = os.path.basename(path)
	low = name.lower()
	for suffix in sorted(TAR_SUFFIXES + ZIP_SUFFIXES + SEVEN_ZIP_SUFFIXES, key=len, reverse=True):
		if low.endswith(suffix):
			name = name[: -len(suffix)]
			break
	else:
		name = re.sub(r"(\.part0*1)?\.(7z|rar|zip)(\.0*1)?$", "", name, flags=re.I)
	return os.path.join(folder, name or "Extracted")


def seven_zip():
	for name in ("7z", "7zz", "7za"):
		path = shutil.which(name)
		if path:
			return path
	return None


def safe_member(name):
	"""A name inside an archive as a relative path that stays inside the destination."""
	parts = [p for p in name.replace("\\", "/").split("/") if p not in ("", ".", "..")]
	return "/".join(parts)


# --- Listing ----------------------------------------------------------------------------------


def list_entries(path, password=None):
	k = kind(path)
	if k == "single":
		st = os.stat(path)
		return [Entry(single_output_name(path), False, 0, datetime.datetime.fromtimestamp(st.st_mtime))]
	if k == "zip":
		try:
			return _list_zip(path)
		except (zipfile.BadZipFile, NotImplementedError, OSError):
			pass
	if k == "tar":
		try:
			return _list_tar(path)
		except (tarfile.TarError, OSError, EOFError, ValueError, lzma.LZMAError):
			return _list_bsdtar(path)
	return _list_7z(path, password)


def _list_zip(path):
	out = []
	with zipfile.ZipFile(path) as z:
		for info in z.infolist():
			mtime = datetime.datetime(*info.date_time) if info.date_time[0] >= 1980 else None
			out.append(Entry(info.filename, info.is_dir(), info.file_size, mtime, bool(info.flag_bits & 1)))
	return out


def _list_tar(path):
	out = []
	with tarfile.open(path, "r:*") as t:
		for m in t:
			out.append(Entry(m.name, m.isdir(), m.size, datetime.datetime.fromtimestamp(m.mtime)))
	return out


def _list_bsdtar(path):
	r = subprocess.run(["bsdtar", "-tf", path], capture_output=True, text=True)
	if r.returncode != 0:
		raise ArchiveError(r.stderr.strip() or "The archive cannot be read.")
	return [Entry(line, line.endswith("/")) for line in r.stdout.splitlines() if line]


def _list_7z(path, password):
	exe = seven_zip()
	if exe is None:
		return _list_bsdtar(path)
	r = subprocess.run([exe, "l", "-slt", "-ba", f"-p{password or ''}", "--", path], capture_output=True, text=True,
					   stdin=subprocess.DEVNULL)
	text = r.stdout + r.stderr
	if r.returncode != 0:
		if re.search(r"Wrong password|Can not open encrypted archive|encrypted", text, re.I):
			raise NeedsPassword()
		if seven_zip_failed_format(text):
			return _list_bsdtar(path)
		raise ArchiveError(last_line(text) or "The archive cannot be read.")
	out = []
	for block in r.stdout.split("\n\n"):
		fields = dict(line.split(" = ", 1) for line in block.splitlines() if " = " in line)
		name = fields.get("Path")
		if not name:
			continue
		mtime = None
		if fields.get("Modified"):
			try:
				mtime = datetime.datetime.fromisoformat(fields["Modified"][:19])
			except ValueError:
				mtime = None
		size = int(fields.get("Size") or 0) if (fields.get("Size") or "").isdigit() else 0
		out.append(Entry(name, fields.get("Folder") == "+" or "D" in fields.get("Attributes", "")[:1], size, mtime,
						 fields.get("Encrypted") == "+"))
	return out


def seven_zip_failed_format(text):
	return bool(re.search(r"Cannot open the file as archive|Unsupported", text))


def last_line(text):
	lines = [line.strip() for line in text.splitlines() if line.strip()]
	return lines[-1] if lines else ""


def tree(entries):
	"""{folder path: {name: Entry}} with every folder, also those the archive names only through files."""
	folders = {"": {}}
	for e in entries:
		name = safe_member(e.name)
		if not name:
			continue
		parts = name.split("/")
		for i in range(len(parts) - 1):
			parent = "/".join(parts[:i])
			folder = "/".join(parts[: i + 1])
			folders.setdefault(parent, {})
			if parts[i] not in folders[parent]:
				folders[parent][parts[i]] = Entry(folder, True)
			folders.setdefault(folder, {})
		parent = "/".join(parts[:-1])
		folders.setdefault(parent, {})
		folders[parent][parts[-1]] = Entry(name, e.is_dir, e.size, e.mtime, e.encrypted)
		if e.is_dir:
			folders.setdefault(name, {})
	return folders


# --- Extracting -------------------------------------------------------------------------------


def extract(path, dest, members=None, password=None, cancel=None):
	"""Extracts the whole archive, or the named members (files and folders, with what they hold), into
	dest. Raises NeedsPassword when a password is needed or wrong."""
	os.makedirs(dest, exist_ok=True)
	k = kind(path)
	if k == "single":
		_extract_single(path, dest, cancel)
		return
	if k == "zip":
		try:
			_extract_zip(path, dest, members, password, cancel)
			return
		except (NotImplementedError, zipfile.BadZipFile):
			pass
	if k == "tar":
		try:
			_extract_tar(path, dest, members, cancel)
			return
		except (tarfile.TarError, OSError, EOFError, ValueError, lzma.LZMAError) as e:
			if isinstance(e, PermissionError):
				raise ArchiveError(str(e)) from e
			_extract_bsdtar(path, dest, members)
			return
	_extract_7z(path, dest, members, password)


def _wanted(name, members):
	if not members:
		return True
	name = safe_member(name)
	return any(name == m or name.startswith(m + "/") for m in members)


def _extract_zip(path, dest, members, password, cancel):
	with zipfile.ZipFile(path) as z:
		if password:
			z.setpassword(password.encode())
		for info in z.infolist():
			if cancel is not None and cancel.is_set():
				return
			name = safe_member(info.filename)
			if not name or not _wanted(info.filename, members):
				continue
			target = os.path.join(dest, name)
			if info.is_dir():
				os.makedirs(target, exist_ok=True)
				continue
			if info.flag_bits & 1 and not password:
				raise NeedsPassword()
			os.makedirs(os.path.dirname(target), exist_ok=True)
			try:
				with z.open(info) as src, open(target, "wb") as out:
					shutil.copyfileobj(src, out, 1 << 20)
			except RuntimeError as e:
				if "password" in str(e).lower():
					raise NeedsPassword() from e
				raise
			mode = info.external_attr >> 16
			if mode and stat.S_ISREG(mode):
				os.chmod(target, stat.S_IMODE(mode) | 0o600)
			if info.date_time[0] >= 1980:
				t = datetime.datetime(*info.date_time).timestamp()
				os.utime(target, (t, t))


def _extract_tar(path, dest, members, cancel):
	with tarfile.open(path, "r:*") as t:
		chosen = [m for m in t if _wanted(m.name, members)]
		for m in chosen:
			if cancel is not None and cancel.is_set():
				return
			t.extract(m, dest, filter="data")


def _extract_bsdtar(path, dest, members):
	argv = ["bsdtar", "-xf", path, "-C", dest, "--no-same-owner"]
	if members:
		argv += list(members)
	r = subprocess.run(argv, capture_output=True, text=True)
	if r.returncode != 0:
		raise ArchiveError(last_line(r.stderr) or "The files could not be extracted.")


def _extract_7z(path, dest, members, password):
	exe = seven_zip()
	if exe is None:
		_extract_bsdtar(path, dest, members)
		return
	argv = [exe, "x", "-y", f"-o{dest}", f"-p{password or ''}", "--", path]
	if members:
		argv += list(members)
	r = subprocess.run(argv, capture_output=True, text=True, stdin=subprocess.DEVNULL)
	text = r.stdout + r.stderr
	if r.returncode != 0:
		if re.search(r"Wrong password|encrypted", text, re.I):
			raise NeedsPassword()
		if seven_zip_failed_format(text):
			_extract_bsdtar(path, dest, members)
			return
		raise ArchiveError(last_line(text) or "The files could not be extracted.")


def _extract_single(path, dest, cancel):
	target = os.path.join(dest, single_output_name(path))
	low = path.lower()
	opener = None
	if low.endswith(".gz"):
		opener = gzip.open
	elif low.endswith(".bz2"):
		opener = bz2.open
	elif low.endswith((".xz", ".lzma")):
		opener = lzma.open
	elif low.endswith((".zst", ".zstd")) and zstd is not None:
		opener = zstd.open
	if opener is not None:
		with opener(path, "rb") as src, open(target, "wb") as out:
			while True:
				if cancel is not None and cancel.is_set():
					return
				block = src.read(1 << 20)
				if not block:
					break
				out.write(block)
		return
	# lz4, lzip, compress and zstd without Python's module: their own programs, else 7-Zip.
	for argv in (["lz4", "-dc", path], ["lzip", "-dc", path], ["zstd", "-dc", path], ["uncompress", "-c", path],
				 ["gzip", "-dc", path]):
		if shutil.which(argv[0]) and (
			(argv[0] == "lz4" and low.endswith(".lz4")) or (argv[0] == "lzip" and low.endswith(".lz"))
			or (argv[0] == "zstd" and low.endswith((".zst", ".zstd")))
			or (argv[0] in ("uncompress", "gzip") and low.endswith(".z"))
		):
			with open(target, "wb") as out:
				r = subprocess.run(argv, stdout=out, stderr=subprocess.PIPE)
			if r.returncode == 0:
				return
	_extract_7z(path, dest, None, None)


# --- Making ZIP files ----------------------------------------------------------------------------


def create_zip(sources, target, cancel=None):
	"""Send To > Compressed (zipped) Folder: the files and folders, with what they hold, in a new ZIP file."""
	with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
		for src in sources:
			base = os.path.dirname(os.path.abspath(src))
			if os.path.isdir(src):
				for root, dirs, files in os.walk(src):
					dirs.sort()
					rel = os.path.relpath(root, base)
					z.write(root, rel + "/")
					for f in sorted(files):
						if cancel is not None and cancel.is_set():
							return
						full = os.path.join(root, f)
						if os.path.isfile(full):
							z.write(full, os.path.join(rel, f))
			else:
				z.write(src, os.path.basename(src))


def add_to_zip(target, sources, inner=""):
	"""Files pasted into a ZIP file's folder in Explorer."""
	with zipfile.ZipFile(target, "a", zipfile.ZIP_DEFLATED) as z:
		names = set(z.namelist())
		for src in sources:
			base = os.path.dirname(os.path.abspath(src))
			paths = [src]
			if os.path.isdir(src):
				paths = [os.path.join(r, f) for r, _d, fs in os.walk(src) for f in fs]
			for p in paths:
				arc = "/".join(filter(None, [inner, os.path.relpath(p, base)]))
				if arc in names:
					raise ArchiveError(f"The ZIP file already contains a file named '{arc}'.")
				z.write(p, arc)
