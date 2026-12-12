#!/bin/sh
# Builds nvdaControllerClient32.dll and nvdaControllerClient64.dll into the app's assets: the client
# library of nvda2speechd (Rastislav Kish, LGPL-2.1-only), which Windows programs use to send text
# to NVDA. LinDeck's Windows support installs them as Wine builtin DLLs, which Wine loads in place of
# the copies programs ship; they send the text to nvda-speech.py, which gives it to Speech
# Dispatcher. Built in an arm64 Rust container with MinGW-w64.
# Needs Docker (on an arm64 host, or with arm64 emulation).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
out="$root/app/src/main/assets/distro"
commit=69c62af1b49ab55e8fb5d4b9251fd03fd8dd55c2

rm -f "$out/nvdaControllerClient32.dll" "$out/nvdaControllerClient64.dll"
docker run -i --rm --platform linux/arm64 rust:1-trixie sh -euc '
	exec 3>&1 1>&2
	apt-get update -qq
	DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends gcc-mingw-w64-x86-64 \
		gcc-mingw-w64-i686 git >/dev/null
	rustup target add x86_64-pc-windows-gnu i686-pc-windows-gnu
	git clone -q https://github.com/RastislavKish/nvda2speechd.git /src
	cd /src && git checkout -q "$1" && cd src/client
	# A C library (cdylib) without unwinding: no libgcc_s DLL.
	sed -i "s/crate-type=\[\"dylib\"\]/crate-type=[\"cdylib\"]/" Cargo.toml
	# A request the server does not take (it has exited) drops the connection and fails with -1, as
	# when there is none, instead of ending the program; the next request connects again.
	sed -i "s/\.unwrap()\.into()))\.unwrap();/.unwrap().into())).is_ok() || { self.socket=None; return -1; };/" src/lib.rs
	[ "$(grep -c "self.socket=None; return -1;" src/lib.rs)" = 3 ]
	export CARGO_PROFILE_RELEASE_PANIC=abort CARGO_PROFILE_RELEASE_LTO=true CARGO_PROFILE_RELEASE_STRIP=true \
		CARGO_PROFILE_RELEASE_OPT_LEVEL=s
	for t in x86_64:64 i686:32; do
		cargo build --release --target "${t%:*}-pc-windows-gnu" -q
		f=/tmp/nvdaControllerClient${t#*:}.dll
		cp "target/${t%:*}-pc-windows-gnu/release/nvda2speechd.dll" "$f"
		# Wine loads a DLL from its DLL path as builtin only when the DOS stub at 0x40 has this mark
		# (what winebuild --builtin writes), with its terminating 0.
		printf "Wine builtin DLL\\0" | dd of="$f" bs=1 seek=64 conv=notrunc status=none
	done
	cd /tmp && tar -cf - nvdaControllerClient32.dll nvdaControllerClient64.dll >&3
' sh "$commit" | tar -C "$out" -xf -
[ -f "$out/nvdaControllerClient32.dll" ] && [ -f "$out/nvdaControllerClient64.dll" ] || exit 1
chmod 644 "$out/nvdaControllerClient32.dll" "$out/nvdaControllerClient64.dll"
echo "Installed nvdaControllerClient32.dll and nvdaControllerClient64.dll in $out"
