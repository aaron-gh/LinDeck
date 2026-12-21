#!/bin/sh
# Exports the installation, as InstallationArchive.java's layout on Android: a tar archive compressed
# with zstd, with lindeck-export.json first (LINDECK_EXPORT_MANIFEST, JSON), the system under
# "rootfs/", and lindeck-export-end.json last, so an archive cut short is refused. To standard
# output; messages go to /tmp/lindeck-export.log. The mounted file systems (/proc, /sys, /dev, /run,
# /tmp's, /sdcard) are left out. Runs as root.
set -u
# In /run (tmpfs): not in the archive, whose files are those of /.
dir=$(mktemp -d -p /run/lindeck)
printf '%s\n' "${LINDECK_EXPORT_MANIFEST:-{\}}" >"$dir/lindeck-export.json"
echo '{"end":true}' >"$dir/lindeck-export-end.json"
tar -c --numeric-owner --xattrs --xattrs-include='*' --acls --one-file-system --sparse \
	-C "$dir" lindeck-export.json \
	-C / --transform='s,^\./,rootfs/,' --exclude=./tmp/lindeck-export.log . \
	-C "$dir" lindeck-export-end.json 2>>/tmp/lindeck-export.log |
	/run/lindeck/vm/zstd -T0 -3 -q -c
status=$?
rm -rf "$dir"
exit $status
