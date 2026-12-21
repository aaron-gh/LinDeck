#!/usr/bin/env python3
"""Runs LinDeck's iOS VM on a Mac with Homebrew's QEMU and stands in for the app: the same devices
and kernel command line as the app (VMConfiguration.swift), the control port's streams (frame.go)
and the audio port. For testing the guest side (kernel, initramfs, lindeck-agent, distro scripts).

  vm-host.py install --disk D --install DIR        format the disk and extract DIR/install.list
  vm-host.py run --disk D [--exec CMD]...          boot, run each CMD (sh -c, as root), power off
  vm-host.py shell --disk D                        boot and read commands from standard input

--build is the folder of build.sh's Image and initramfs (~/Developer/lindeck-ios-build);
--accel hvf runs at native speed, tcg as on the iPhone.
"""

import argparse
import json
import os
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
DISTRO = os.path.join(REPO, "app", "src", "main", "assets", "distro")
OPEN, DATA, EOF, CLOSE = 1, 2, 3, 4


def qemu_args(a, run, install_dir):
    append = "console=ttyAMA0 root=/dev/vda rw quiet"
    if install_dir:
        append += " lindeck.install=1"
    append += f" lindeck.init={a.init}"
    cpu = "host" if a.accel == "hvf" else "max,pauth-impdef=on"
    args = [
        a.qemu, "-nodefaults", "-no-user-config",
        "-M", "virt", "-cpu", cpu, "-accel", a.accel if a.accel == "hvf" else "tcg,thread=multi,tb-size=512",
        "-smp", str(a.cpus), "-m", str(a.memory),
        "-kernel", os.path.join(a.build, "Image"), "-initrd", os.path.join(a.build, "initramfs"),
        "-append", append,
        "-drive", f"file={a.disk},if=none,id=disk,format=raw,cache=writeback,discard=unmap",
        "-device", "virtio-blk-pci,drive=disk",
        "-fsdev", f"local,id=distro,path={DISTRO},security_model=none,readonly=on",
        "-device", "virtio-9p-pci,fsdev=distro,mount_tag=distro",
        "-netdev", "user,id=net", "-device", "virtio-net-pci,netdev=net",
        "-device", "virtio-rng-pci", "-device", "virtio-balloon-pci",
        "-device", "virtio-serial-pci",
        "-chardev", f"socket,id=control,path={run}/control.sock,server=on,wait=off",
        "-device", "virtserialport,chardev=control,name=lindeck.control",
        "-chardev", f"socket,id=audio,path={run}/audio.sock,server=on,wait=off",
        "-device", "virtserialport,chardev=audio,name=lindeck.audio",
        "-chardev", f"socket,id=console,path={run}/console.sock,server=on,wait=off",
        "-serial", "chardev:console",
        "-device", "virtio-gpu-pci", "-device", "virtio-keyboard-pci", "-device", "virtio-tablet-pci",
        "-display", "none", "-vnc", f"unix:{run}/display.sock",
    ]
    if a.shared:
        args += ["-fsdev", f"local,id=storage,path={a.shared},security_model=mapped-xattr",
                 "-device", "virtio-9p-pci,fsdev=storage,mount_tag=storage"]
    if install_dir:
        args += ["-fsdev", f"local,id=install,path={install_dir},security_model=none,readonly=on",
                 "-device", "virtio-9p-pci,fsdev=install,mount_tag=install"]
    return args


def connect(path, timeout=30):
    deadline = time.time() + timeout
    while True:
        try:
            s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            s.connect(path)
            return s
        except OSError:
            if time.time() > deadline:
                raise
            time.sleep(0.1)


class Control:
    """The app's side of the control port."""

    def __init__(self, sock):
        self.sock = sock
        self.lock = threading.Lock()
        self.next_id = 1
        self.streams = {}
        threading.Thread(target=self._read, daemon=True).start()

    def send(self, stream, kind, payload=b""):
        with self.lock:
            self.sock.sendall(struct.pack("<IBI", stream, kind, len(payload)) + payload)

    def _recv(self, n):
        b = b""
        while len(b) < n:
            c = self.sock.recv(n - len(b))
            if not c:
                raise EOFError
            b += c
        return b

    def _read(self):
        try:
            while True:
                stream, kind, n = struct.unpack("<IBI", self._recv(9))
                payload = self._recv(n)
                s = self.streams.get(stream)
                if kind == DATA and s:
                    s["out"](payload)
                elif kind == CLOSE and s:
                    s["status"] = struct.unpack("<I", payload)[0] if len(payload) == 4 else 0
                    s["done"].set()
                elif kind == OPEN:
                    # A connection to a socket the app listens on (keys.sock, clipboard.sock).
                    got = []
                    self.streams[stream] = {"done": threading.Event(), "status": None, "out": got.append,
                                            "received": got, "request": json.loads(payload)}
                    print("agent opened", stream, payload.decode(), file=sys.stderr)
        except EOFError:
            for s in self.streams.values():
                s["status"] = -1
                s["done"].set()

    def exec(self, argv, user="root", env=None, out=None):
        sid = self.next_id
        self.next_id += 2
        s = {"done": threading.Event(), "status": None,
             "out": out or (lambda b: (sys.stdout.buffer.write(b), sys.stdout.flush()))}
        self.streams[sid] = s
        self.send(sid, OPEN, json.dumps({"op": "exec", "argv": argv, "user": user, "env": env or {}}).encode())
        self.send(sid, EOF)
        s["done"].wait()
        return s["status"]

    def terminal(self, lines):
        """The Terminal screen's shell (Terminal.swift): terminal-pty.py and bash, the lines typed."""
        sid = self.next_id
        self.next_id += 2
        out = []
        s = {"done": threading.Event(), "status": None, "out": out.append}
        self.streams[sid] = s
        argv = ["python3", "/run/lindeck/distro/terminal-pty.py", "/bin/bash", "--noediting", "--rcfile",
                "/run/lindeck/distro/terminal-rc.sh", "-i"]
        self.send(sid, OPEN, json.dumps({"op": "exec", "argv": argv, "user": "root"}).encode())
        for line in lines:
            time.sleep(1.5)
            self.send(sid, DATA, (line + "\n").encode())
        s["done"].wait(30)
        return s["status"], b"".join(out).decode(errors="replace")

    def ping(self, timeout=120):
        deadline = time.time() + timeout
        while time.time() < deadline:
            sid = self.next_id
            self.next_id += 2
            s = {"done": threading.Event(), "status": None, "out": lambda b: None}
            self.streams[sid] = s
            self.send(sid, OPEN, b'{"op":"ping"}')
            if s["done"].wait(2):
                return s["status"] == 0
        return False

    def poweroff(self):
        self.send(self.next_id, OPEN, b'{"op":"poweroff"}')


def pump_console(path, log, until=None):
    s = connect(path)
    buf = b""
    while True:
        c = s.recv(4096)
        if not c:
            return
        log.write(c)
        log.flush()
        buf += c
        while b"\n" in buf:
            line, buf = buf.split(b"\n", 1)
            line = line.decode(errors="replace").strip()
            if line.startswith("lindeck:"):
                print(line, file=sys.stderr)
                if until is not None:
                    until(line)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("command", choices=["install", "run", "shell"])
    p.add_argument("--disk", required=True)
    p.add_argument("--install")
    p.add_argument("--build", default=os.path.expanduser("~/Developer/lindeck-ios-build"))
    p.add_argument("--accel", default="hvf", choices=["hvf", "tcg"])
    p.add_argument("--qemu", default="qemu-system-aarch64")
    p.add_argument("--shared", help="a folder for /sdcard, as the app's shared folder")
    p.add_argument("--init", default="agent", choices=["agent", "systemd"])
    p.add_argument("--cpus", type=int, default=4)
    p.add_argument("--memory", type=int, default=3072)
    p.add_argument("--size", default="64G")
    p.add_argument("--exec", action="append", default=[])
    p.add_argument("--terminal", action="append", default=[], help="lines typed in the Terminal's shell")
    p.add_argument("--console-log", default="/tmp/lindeck-vm-console.log")
    a = p.parse_args()

    if a.command == "install":
        if not a.install:
            p.error("install needs --install")
        if not os.path.exists(a.disk):
            subprocess.check_call(["truncate", "-s", a.size, a.disk])
    run = tempfile.mkdtemp(prefix="lindeck-vm-")
    qemu = subprocess.Popen(qemu_args(a, run, a.install if a.command == "install" else None))
    log = open(a.console_log, "wb")
    failed = []
    threading.Thread(target=pump_console, args=(f"{run}/console.sock", log,
                     lambda l: failed.append(l) if l.startswith("lindeck: failed") else None), daemon=True).start()
    audio = connect(f"{run}/audio.sock")
    audio_bytes = [0]

    def read_audio():
        while True:
            b = audio.recv(65536)
            if not b:
                return
            audio_bytes[0] += len(b)
    threading.Thread(target=read_audio, daemon=True).start()
    ctl = Control(connect(f"{run}/control.sock"))
    t0 = time.time()
    if not ctl.ping(timeout=3600 if a.command == "install" else 300):
        print("The agent didn't answer", file=sys.stderr)
        qemu.kill()
        return 1
    print(f"Agent ready after {time.time() - t0:.1f} s", file=sys.stderr)
    status = 0
    if a.command == "shell":
        for line in sys.stdin:
            if line.strip():
                print("status", ctl.exec(["/bin/sh", "-c", line]), file=sys.stderr)
    elif a.terminal:
        status, text = ctl.terminal(a.terminal)
        print(repr(text))
        print("terminal status", status, file=sys.stderr)
    else:
        for cmd in a.exec:
            before = audio_bytes[0]
            status = ctl.exec(["/bin/sh", "-c", cmd])
            print(f"[{cmd}] status {status}, sound {audio_bytes[0] - before} bytes", file=sys.stderr)
    ctl.poweroff()
    try:
        qemu.wait(30)
    except subprocess.TimeoutExpired:
        qemu.kill()
    return 1 if failed else status


if __name__ == "__main__":
    sys.exit(main())
