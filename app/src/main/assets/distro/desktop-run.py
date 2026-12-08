#!/usr/bin/python3
"""Runs a command in LinDeck's desktop session (proot) from a service in the
gVisor sandbox, and stays in its place: output goes to this process's stdout
and stderr (the journal), stop signals are passed on, and the exit status is
the program's.

  [Service]
  ExecStart=/run/lindeck/distro/desktop-run.py [-e NAME=VALUE]... -- command args...

See desktop-exec.py for the protocol.
"""
import json
import os
import signal
import socket
import struct
import sys

SOCK = "/run/lindeck/desktop-exec.sock"


def main():
    args = sys.argv[1:]
    env = {}
    while args and args[0] != "--":
        if args[0] == "-e" and len(args) > 1:
            k, _, v = args[1].partition("=")
            env[k] = v
            args = args[2:]
        else:
            break
    if args and args[0] == "--":
        args = args[1:]
    if not args:
        sys.exit("usage: desktop-run.py [-e NAME=VALUE]... -- command [args...]")
    conn = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    try:
        conn.connect(SOCK)
    except OSError as e:
        sys.exit(f"desktop-run: no desktop session ({SOCK}: {e.strerror})")

    def frame(kind, data):
        conn.sendall(kind + struct.pack(">I", len(data)) + data)

    def forward(sig, _frame):
        try:
            frame(b"K", struct.pack(">i", sig))
        except OSError:
            pass

    for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP, signal.SIGUSR1, signal.SIGUSR2):
        signal.signal(sig, forward)
    frame(b"R", json.dumps({"argv": args, "cwd": os.environ.get("DESKTOP_RUN_CWD"), "env": env}).encode())

    def recv_exact(n):
        buf = b""
        while len(buf) < n:
            try:
                b = conn.recv(n - len(buf))
            except InterruptedError:
                continue
            if not b:
                return None
            buf += b
        return buf

    out, err = sys.stdout.buffer, sys.stderr.buffer
    while True:
        head = recv_exact(5)
        if head is None:
            sys.exit("desktop-run: connection to the desktop session lost")
        kind, n = head[:1], struct.unpack(">I", head[1:])[0]
        data = recv_exact(n) if n else b""
        if kind == b"O":
            out.write(data)
            out.flush()
        elif kind == b"E":
            err.write(data)
            err.flush()
        elif kind == b"X":
            code = struct.unpack(">i", data)[0]
            if code < 0:
                signal.signal(-code, signal.SIG_DFL)
                os.kill(os.getpid(), -code)
            sys.exit(code)


if __name__ == "__main__":
    main()
