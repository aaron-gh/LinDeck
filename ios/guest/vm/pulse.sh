#!/bin/sh
# The VM's PulseAudio server, as LinDeck runs its own on Android (PulseServer.java): programs connect
# to /run/lindeck/pulse.sock (session.sh's PULSE_SERVER). Its pipe sink writes the sound to
# /run/lindeck/audio-out, which lindeck-agent sends to the app; its pipe source reads the app's audio
# input from /run/lindeck/audio-in. Alpine Linux's PulseAudio with its own libraries and musl, so it
# runs in every distribution. Runs as the Linux user.
P=/run/lindeck/vm/pulse
export HOME=/tmp/lindeck-pulse-$(id -u)
export XDG_RUNTIME_DIR=$HOME/run
mkdir -p "$XDG_RUNTIME_DIR"
chmod 700 "$HOME" "$XDG_RUNTIME_DIR"
rm -f /run/lindeck/pulse.sock /run/lindeck/audio-out /run/lindeck/audio-in
cat >"$HOME/default.pa" <<'PA'
load-module module-native-protocol-unix auth-anonymous=1 auth-cookie-enabled=false socket=/run/lindeck/pulse.sock
load-module module-pipe-sink sink_name=lindeck file=/run/lindeck/audio-out format=s16le rate=48000 channels=2 use_system_clock_for_timing=yes sink_properties='device.description="iOS Audio Output"'
.nofail
load-module module-pipe-source source_name=lindeck_input file=/run/lindeck/audio-in format=s16le rate=48000 channels=2 source_properties='device.description="iOS Audio Input"'
.fail
set-default-sink lindeck
PA
modules=$(ls -d $P/usr/lib/pulseaudio/modules 2>/dev/null || ls -d $P/usr/lib/pulse-*/modules)
exec $P/lib/ld-musl-aarch64.so.1 --library-path "$P/lib:$P/usr/lib:$P/usr/lib/pulseaudio:$modules" \
	$P/usr/bin/pulseaudio --system=false -n --file="$HOME/default.pa" --daemonize=false \
	--use-pid-file=false --exit-idle-time=-1 --disable-shm=false --enable-memfd=true \
	--dl-search-path="$modules"
