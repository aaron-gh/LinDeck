"""Writes AT-SPI focus and window activation events, one line each, as a screen reader would hear
them: the role, the name and, for list items, the position."""
import sys

import pyatspi

out = open(sys.argv[1], "w", buffering=1)


def describe(acc):
	try:
		# Fresh from the application, as LINDA's own AT-SPI client reads it: libatspi's cache can be stale.
		try:
			acc.clearCache()
		except Exception:  # noqa: BLE001
			pass
		role = acc.getRoleName()
		name = acc.name or ""
		if not name and role == "table cell":
			# A column with an icon and a name: the cell's own cells.
			name = " ".join(c.name for c in acc if c is not None and c.name).strip()
		extra = ""
		if role in ("list item", "table cell"):
			parent = acc.parent
			if parent is not None:
				extra = f" {acc.getIndexInParent() + 1} of {parent.childCount}"
		app = acc.getApplication().name if acc.getApplication() else ""
		return f"{role}|{name}|{extra.strip()}|{app}"
	except Exception as e:  # noqa: BLE001
		return f"?|{e}||"


def on_event(ev):
	if ev.type.startswith("object:property-change"):
		# Followed so that AT-SPI's cache of names stays current, as a screen reader's does.
		return
	if ev.type.startswith("object:active-descendant-changed"):
		# A tree view's focused cell: reported as the focus, as screen readers take it.
		child = ev.any_data
		if child is not None:
			try:
				if "focused" in [pyatspi.stateToString(s) for s in ev.source.getState().getStates()]:
					out.write(f"focus|{describe(child)}\n")
			except Exception:  # noqa: BLE001
				pass
		return
	if ev.type.startswith("object:state-changed:focused") and ev.detail1 != 1:
		return
	kind = "focus" if ev.type.startswith("object:state-changed:focused") else "activate"
	source = ev.source
	try:
		states = [pyatspi.stateToString(s) for s in source.getState().getStates()]
		if kind == "focus" and ("manages-descendants" in states or "manages descendants" in states):
			# As LINDA does: a GTK tree view's focus is its focused cell.
			found = None
			for child in source:
				if child is not None and child.getState().contains(pyatspi.STATE_FOCUSED):
					found = child
					break
			if found is None:
				try:
					found = source.querySelection().getSelectedChild(0)
				except Exception:  # noqa: BLE001
					found = None
			source = found or source
	except Exception:  # noqa: BLE001
		pass
	out.write(f"{kind}|{describe(source)}\n")


pyatspi.Registry.registerEventListener(on_event, "object:state-changed:focused", "window:activate",
									   "object:active-descendant-changed", "object:property-change:accessible-name")
pyatspi.Registry.start()
