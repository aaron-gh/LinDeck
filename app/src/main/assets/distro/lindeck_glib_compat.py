"""Adds GLib 2.86's GLibUnix names to older GLib typelibs (Debian trixie ships GLib 2.84).

Loaded at interpreter start by lindeck_glib_compat.pth in LINDA's virtual environment. At that point
the system site-packages, which hold gi, are not on sys.path yet, so this installs an import hook
that patches gi.repository.GLibUnix when it is first imported.
"""

import sys

_ALIASES = (
	("signal_add", "unix_signal_add"),
	("signal_add_full", "unix_signal_add_full"),
	("fd_add", "unix_fd_add"),
	("fd_add_full", "unix_fd_add_full"),
	("fd_source_new", "unix_fd_source_new"),
	("signal_source_new", "unix_signal_source_new"),
	("set_fd_nonblocking", "unix_set_fd_nonblocking"),
	("open_pipe", "unix_open_pipe"),
)
_TARGET = "gi.repository.GLibUnix"


def _patch(glibUnix) -> None:
	from gi.repository import GLib

	for name, old in _ALIASES:
		try:
			getattr(glibUnix, name)
		except AttributeError:
			fallback = getattr(GLib, old, None)
			if fallback is not None:
				setattr(glibUnix, name, fallback)


class _Finder:
	"""Finds nothing itself; patches GLibUnix once another finder has loaded it."""

	_busy = False

	def find_spec(self, fullname, path=None, target=None):
		if fullname != _TARGET or self._busy:
			return None
		self._busy = True
		try:
			import importlib

			module = importlib.import_module(fullname)
		finally:
			self._busy = False
		try:
			_patch(module)
		except Exception:  # noqa: BLE001 - leave GLibUnix as it is
			pass
		sys.meta_path[:] = [f for f in sys.meta_path if f is not self]
		import importlib.util

		return importlib.util.spec_from_loader(fullname, _Loaded(module))


class _Loaded:
	def __init__(self, module):
		self._module = module

	def create_module(self, spec):
		return self._module

	def exec_module(self, module):
		pass


sys.meta_path.insert(0, _Finder())
