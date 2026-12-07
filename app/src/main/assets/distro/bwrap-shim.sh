#!/bin/sh
# Installed by LinDeck as /usr/local/bin/bwrap. Bubblewrap needs user namespaces, which proot doesn't
# provide. This runs the command without a sandbox, so programs that start helpers through bwrap
# (glycin's image loaders, in GTK and gdk-pixbuf 2.44 and later) work. Sandbox options are ignored.
while [ $# -gt 0 ]; do
	case "$1" in
	--)
		shift
		break
		;;
	--unshare-* | --share-* | --die-with-parent | --clearenv | --new-session | --as-pid-1 | \
		--disable-userns | --assert-userns-disabled | --level-prefix)
		shift
		;;
	--unsetenv | --chdir | --dir | --dev | --proc | --tmpfs | --mqueue | --seccomp | --add-seccomp-fd | \
		--uid | --gid | --hostname | --info-fd | --json-status-fd | --sync-fd | --block-fd | \
		--userns-block-fd | --lock-file | --remount-ro | --exec-label | --file-label | --cap-add | \
		--cap-drop | --perms | --size | --argv0 | --userns | --userns2 | --pidns | --overlay-src | \
		--tmp-overlay | --ro-overlay)
		shift 2
		;;
	--setenv | --bind | --bind-try | --ro-bind | --ro-bind-try | --dev-bind | --dev-bind-try | \
		--symlink | --file | --bind-data | --ro-bind-data | --chmod | --bind-fd | --ro-bind-fd | --overlay)
		shift 3
		;;
	-*)
		echo "bwrap (LinDeck): unknown option $1" >&2
		exit 1
		;;
	*)
		break
		;;
	esac
done
[ $# -gt 0 ] || exit 0
exec "$@"
