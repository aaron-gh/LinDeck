#!/usr/bin/python3
"""Runs commands in the desktop session (proot) for services in LinDeck's
gVisor sandbox (desktop-run.py), on /run/lindeck/desktop-exec.sock.

Frames: 1-byte type, 4-byte big-endian length, payload.
  From the client: R request (JSON: argv, cwd, env), K signal number (4 bytes).
  To the client:   P program started (pid), O stdout, E stderr, X exit status
                   (4 bytes, signed; -N: killed by signal N).
The program runs in its own process group with the session's environment.
If the client goes away (its service was stopped or killed), the group is
sent SIGTERM, and SIGKILL 5 seconds later.
"""
import json
import os
import signal
import socket
import struct
import subprocess
import threading
import time

SOCK = "/run/lindeck/desktop-exec.sock"


def send(conn, lock, kind, data):
    with lock:
        conn.sendall(kind + struct.pack(">I", len(data)) + data)


def recv_exact(conn, n):
    buf = b""
    while len(buf) < n:
        b = conn.recv(n - len(buf))
        if not b:
            return None
        buf += b
    return buf


def recv_frame(conn):
    head = recv_exact(conn, 5)
    if head is None:
        return None, None
    kind, n = head[:1], struct.unpack(">I", head[1:])[0]
    return kind, recv_exact(conn, n) if n else b""


def stop_group(p):
    for sig, wait in ((signal.SIGTERM, 5), (signal.SIGKILL, 0)):
        try:
            os.killpg(p.pid, sig)
        except ProcessLookupError:
            return
        end = time.monotonic() + wait
        while time.monotonic() < end and p.poll() is None:
            time.sleep(0.1)
        if p.poll() is not None:
            return


def serve(conn):
    lock = threading.Lock()
    try:
        kind, data = recv_frame(conn)
        if kind != b"R":
            return
        req = json.loads(data)
        env = dict(os.environ)
        env.update(req.get("env") or {})
        try:
            p = subprocess.Popen(req["argv"], cwd=req.get("cwd") or os.environ.get("HOME", "/"), env=env,
                                 stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                 start_new_session=True)
        except OSError as e:
            send(conn, lock, b"E", f"desktop-exec: {req['argv'][0]}: {e.strerror}\n".encode())
            send(conn, lock, b"X", struct.pack(">i", 127))
            return
        send(conn, lock, b"P", struct.pack(">i", p.pid))

        def pump(stream, kind):
            for chunk in iter(lambda: stream.read1(65536), b""):
                try:
                    send(conn, lock, kind, chunk)
                except OSError:
                    return

        pumps = [threading.Thread(target=pump, args=(p.stdout, b"O"), daemon=True),
                 threading.Thread(target=pump, args=(p.stderr, b"E"), daemon=True)]
        for t in pumps:
            t.start()

        def control():
            while True:
                kind, data = recv_frame(conn)
                if kind is None:  # Client gone: stop the program.
                    if p.poll() is None:
                        stop_group(p)
                    return
                if kind == b"K":
                    try:
                        os.killpg(p.pid, struct.unpack(">i", data)[0])
                    except ProcessLookupError:
                        pass

        threading.Thread(target=control, daemon=True).start()
        code = p.wait()
        for t in pumps:
            t.join(2)
        send(conn, lock, b"X", struct.pack(">i", code))
    except OSError:
        pass
    finally:
        conn.close()


def main():
    try:
        os.unlink(SOCK)
    except FileNotFoundError:
        pass
    srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    srv.bind(SOCK)
    os.chmod(SOCK, 0o600)
    srv.listen(16)
    while True:
        conn, _ = srv.accept()
        threading.Thread(target=serve, args=(conn,), daemon=True).start()


if __name__ == "__main__":
    main()
