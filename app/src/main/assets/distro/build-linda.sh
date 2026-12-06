#!/bin/bash
# Builds LINDA (NVDA for Linux) from source for aarch64 into /opt/linda. Runs as root inside proot.
# LINDA upstream supports x86_64 through Nix only; this build uses Debian's packages instead.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
step() { echo "== $*"; }
SRC=/opt/linda-src
VENV=/opt/linda-venv
REPO=${LINDA_REPO:-https://github.com/getlinda/linda}

step "Install build dependencies"
apt-get install -y build-essential git meson ninja-build pkg-config gettext \
	libpipewire-0.3-dev libgtk-3-dev librsvg2-dev libicu-dev liblouis-dev liblouis-data \
	libespeak-ng-dev libgirepository-2.0-dev libcairo2-dev libdbus-1-dev libffi-dev \
	libxkbcommon-dev unicode-cldr-core libclang-dev

step "Install Rust"
# LINDA's crates need a newer rustc than Debian ships.
export RUSTUP_HOME=/opt/rust/rustup CARGO_HOME=/opt/rust/cargo
if [ ! -x "$CARGO_HOME/bin/rustup" ]; then
	curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs -o /tmp/rustup-init.sh
	sh /tmp/rustup-init.sh -y --no-modify-path --profile minimal --default-toolchain stable
	rm -f /tmp/rustup-init.sh
else
	"$CARGO_HOME/bin/rustup" update stable
fi
export PATH="$CARGO_HOME/bin:$PATH"
rustc --version

step "Fetch source"
if [ -d "$SRC/.git" ]; then
	git -C "$SRC" pull --ff-only
else
	git clone --depth 1 "$REPO" "$SRC"
fi

step "Create Python environment"
# wxPython comes from Debian (python3-wxgtk4.0); PyPI has no aarch64 Linux wheel.
python3 -m venv --system-site-packages "$VENV"
"$VENV/bin/pip" install --upgrade pip
python3 - "$SRC/pyproject.toml" >/tmp/linda-requirements.txt <<'PY'
import sys, tomllib
deps = tomllib.load(open(sys.argv[1], "rb"))["project"]["dependencies"]
print("\n".join(d for d in deps if not d.lower().startswith("wxpython")))
PY
"$VENV/bin/pip" install -r /tmp/linda-requirements.txt xkbcommon python-xlib
SITE=$("$VENV/bin/python3" -c 'import sysconfig; print(sysconfig.get_paths()["purelib"])')
install -m 644 /run/lindeck/distro/lindeck_glib_compat.py "$SITE/"
echo "import lindeck_glib_compat" >"$SITE/lindeck_glib_compat.pth"

step "Build"
cd "$SRC"
rm -rf build-lindeck
PATH="$VENV/bin:$PATH" meson setup build-lindeck --prefix=/opt/linda \
	-Ddoc_languages=en \
	-Despeak_library=/usr/lib/aarch64-linux-gnu/libespeak-ng.so.1 \
	-Despeak_data=/usr/lib/aarch64-linux-gnu/espeak-ng-data \
	-Dlouis_tables=/usr/share/liblouis/tables
PATH="$VENV/bin:$PATH" meson compile -C build-lindeck
PATH="$VENV/bin:$PATH" meson install -C build-lindeck

step "Install LinDeck wrapper"
bash /run/lindeck/distro/wrap-linda.sh

step "Done"
ls -l /opt/linda/bin
