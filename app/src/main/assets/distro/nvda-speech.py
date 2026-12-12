#!/usr/bin/python3
"""Text-to-speech for Windows programs that use NVDA's controller library (nvdaControllerClient).

A server for the nvdaControllerClient DLLs of nvda2speechd (Rastislav Kish), which LinDeck installs for
Wine: each program connects by WebSocket to 127.0.0.1:3457 (NVDA2SPEECHD_HOST), and sends requests in
MessagePack. Text goes to Speech Dispatcher. Exits when the port is in use (Cthulhu has its own
server on it). -v: requests on standard output. Python's standard library only, with speechd (Speech Dispatcher's Python module) or
spd-say.
"""

import base64
import hashlib
import os
import socket
import struct
import subprocess
import sys
import threading
import urllib.parse

GUID = b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
REQUESTS = ("SpeakText", "CancelSpeech", "BrailleMessage")


def port():
	host = os.environ.get("NVDA2SPEECHD_HOST", "")
	try:
		return urllib.parse.urlparse(host).port or 3457
	except ValueError:
		return 3457


def spd_say(*args):
	try:
		subprocess.run(["spd-say", *args], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
	except OSError:
		pass


class Speech:
	"""A Speech Dispatcher connection for one program."""

	def __init__(self):
		self.client = None
		try:
			import speechd
			self.client = speechd.SSIPClient("nvda2speechd")
			self.client.set_priority(speechd.Priority.TEXT)
		except Exception:
			self.client = None

	def speak(self, text):
		if not text:
			return
		if self.client:
			try:
				self.client.speak(text)
				return
			except Exception:
				self.client = None
		spd_say("-P", "text", "--", text)

	def cancel(self):
		if self.client:
			try:
				self.client.cancel()
				return
			except Exception:
				self.client = None
		spd_say("-C")

	def close(self):
		if self.client:
			try:
				self.client.close()
			except Exception:
				pass


def unpack(data, i=0):
	"""One MessagePack value at data[i]: (value, next index)."""
	b = data[i]
	i += 1
	if b <= 0x7F:
		return b, i
	if 0x80 <= b <= 0x8F or b in (0xDE, 0xDF):
		if b <= 0x8F:
			n = b & 0x0F
		elif b == 0xDE:
			n, i = struct.unpack_from(">H", data, i)[0], i + 2
		else:
			n, i = struct.unpack_from(">I", data, i)[0], i + 4
		out = {}
		for _ in range(n):
			k, i = unpack(data, i)
			v, i = unpack(data, i)
			out[k if isinstance(k, (str, int)) else str(k)] = v
		return out, i
	if 0x90 <= b <= 0x9F or b in (0xDC, 0xDD):
		if b <= 0x9F:
			n = b & 0x0F
		elif b == 0xDC:
			n, i = struct.unpack_from(">H", data, i)[0], i + 2
		else:
			n, i = struct.unpack_from(">I", data, i)[0], i + 4
		out = []
		for _ in range(n):
			v, i = unpack(data, i)
			out.append(v)
		return out, i
	if 0xA0 <= b <= 0xBF or b in (0xD9, 0xDA, 0xDB, 0xC4, 0xC5, 0xC6):
		if 0xA0 <= b <= 0xBF:
			n = b & 0x1F
		elif b in (0xD9, 0xC4):
			n, i = data[i], i + 1
		elif b in (0xDA, 0xC5):
			n, i = struct.unpack_from(">H", data, i)[0], i + 2
		else:
			n, i = struct.unpack_from(">I", data, i)[0], i + 4
		raw = bytes(data[i:i + n])
		return (raw.decode("utf-8", "replace") if b not in (0xC4, 0xC5, 0xC6) else raw), i + n
	if b == 0xC0:
		return None, i
	if b in (0xC2, 0xC3):
		return b == 0xC3, i
	sizes = {0xCC: ">B", 0xCD: ">H", 0xCE: ">I", 0xCF: ">Q", 0xD0: ">b", 0xD1: ">h", 0xD2: ">i", 0xD3: ">q",
		0xCA: ">f", 0xCB: ">d"}
	if b in sizes:
		v = struct.unpack_from(sizes[b], data, i)[0]
		return v, i + struct.calcsize(sizes[b])
	if b >= 0xE0:
		return b - 0x100, i
	raise ValueError(f"MessagePack type {b:#x}")


def request(message):
	"""(name, text) of a request: {"SpeakText": text}, "CancelSpeech", or [index, [text]]."""
	value, _ = unpack(message)
	if isinstance(value, str):
		return value, ""
	if isinstance(value, dict) and len(value) == 1:
		name, arg = next(iter(value.items()))
		if isinstance(name, int) and 0 <= name < len(REQUESTS):
			name = REQUESTS[name]
		if isinstance(arg, list):
			arg = arg[0] if arg else ""
		return name, arg if isinstance(arg, str) else ""
	if isinstance(value, list) and value and isinstance(value[0], int) and value[0] < len(REQUESTS):
		arg = value[1] if len(value) > 1 else ""
		if isinstance(arg, list):
			arg = arg[0] if arg else ""
		return REQUESTS[value[0]], arg if isinstance(arg, str) else ""
	return None, ""


def read_exactly(conn, n):
	data = b""
	while len(data) < n:
		chunk = conn.recv(n - len(data))
		if not chunk:
			raise ConnectionError
		data += chunk
	return data


def send_frame(conn, opcode, payload=b""):
	header = bytes([0x80 | opcode])
	n = len(payload)
	if n < 126:
		header += bytes([n])
	elif n < 65536:
		header += bytes([126]) + struct.pack(">H", n)
	else:
		header += bytes([127]) + struct.pack(">Q", n)
	conn.sendall(header + payload)


def handshake(conn):
	data = b""
	while b"\r\n\r\n" not in data:
		chunk = conn.recv(4096)
		if not chunk or len(data) > 65536:
			raise ConnectionError
		data += chunk
	key = None
	for line in data.split(b"\r\n")[1:]:
		name, _, value = line.partition(b":")
		if name.strip().lower() == b"sec-websocket-key":
			key = value.strip()
	if not key:
		raise ConnectionError
	accept = base64.b64encode(hashlib.sha1(key + GUID).digest())
	conn.sendall(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
		b"Sec-WebSocket-Accept: " + accept + b"\r\n\r\n")


VERBOSE = "-v" in sys.argv[1:]


def serve(conn):
	speech = Speech()
	try:
		handshake(conn)
		message, message_opcode = b"", 0
		while True:
			b0, b1 = read_exactly(conn, 2)
			opcode, fin = b0 & 0x0F, b0 & 0x80
			n = b1 & 0x7F
			if n == 126:
				n = struct.unpack(">H", read_exactly(conn, 2))[0]
			elif n == 127:
				n = struct.unpack(">Q", read_exactly(conn, 8))[0]
			mask = read_exactly(conn, 4) if b1 & 0x80 else None
			payload = read_exactly(conn, n) if n else b""
			if mask:
				payload = bytes(c ^ mask[i % 4] for i, c in enumerate(payload))
			if opcode == 8:
				send_frame(conn, 8, payload[:2])
				return
			if opcode == 9:
				send_frame(conn, 10, payload)
				continue
			if opcode == 10:
				continue
			if opcode != 0:
				message, message_opcode = b"", opcode
			message += payload
			if not fin:
				continue
			if message_opcode == 2 and message:
				try:
					name, text = request(message)
				except (ValueError, IndexError, struct.error):
					name, text = None, ""
				if VERBOSE:
					print(name, text, flush=True)
				if name == "SpeakText":
					speech.speak(text)
				elif name == "CancelSpeech":
					speech.cancel()
			message = b""
	except (ConnectionError, OSError) as e:
		if VERBOSE:
			print("connection:", repr(e), flush=True)
	finally:
		speech.close()
		conn.close()


def main():
	server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
	# Connections of an earlier server in TIME_WAIT don't hold the port.
	server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
	try:
		server.bind(("127.0.0.1", port()))
	except OSError as e:
		print(f"nvda-speech: port {port()}: {e.strerror}", file=sys.stderr)
		return 0
	server.listen(16)
	while True:
		conn, _ = server.accept()
		threading.Thread(target=serve, args=(conn,), daemon=True).start()


if __name__ == "__main__":
	sys.exit(main())
