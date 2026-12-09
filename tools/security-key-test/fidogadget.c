/* Test stand-in for a USB security key (see gadget.sh), on the gadget side of the emulator's dummy
 * USB controller: answers CTAPHID INIT, PING, MSG (U2F version) and CBOR authenticatorGetInfo on
 * /dev/hidg0, and refuses other CBOR commands with CTAP2_ERR_OPERATION_DENIED. Logs each request to
 * stdout. */
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

static int fd;

static void sendFrames(uint32_t cid, uint8_t cmd, const uint8_t *data, int len) {
	uint8_t r[64];
	int off = 0, seq = 0;
	memset(r, 0, 64);
	r[0] = cid >> 24; r[1] = cid >> 16; r[2] = cid >> 8; r[3] = cid;
	r[4] = cmd; r[5] = len >> 8; r[6] = len;
	int n = len < 57 ? len : 57;
	memcpy(r + 7, data, n);
	write(fd, r, 64);
	off = n;
	while (off < len) {
		memset(r, 0, 64);
		r[0] = cid >> 24; r[1] = cid >> 16; r[2] = cid >> 8; r[3] = cid;
		r[4] = seq++;
		n = len - off < 59 ? len - off : 59;
		memcpy(r + 5, data + off, n);
		write(fd, r, 64);
		off += n;
	}
}

int main(int argc, char **argv) {
	fd = open(argc > 1 ? argv[1] : "/dev/hidg0", O_RDWR);
	if (fd < 0) { perror("open"); return 1; }
	setvbuf(stdout, NULL, _IOLBF, 0);
	printf("ready\n");
	uint8_t msg[7609], in[64];
	uint32_t cid = 0; uint8_t cmd = 0; int need = 0, have = 0;
	for (;;) {
		int n = read(fd, in, 64);
		if (n <= 0) { perror("read"); return 1; }
		uint32_t c = (uint32_t)in[0] << 24 | in[1] << 16 | in[2] << 8 | in[3];
		if (in[4] & 0x80) {
			cid = c; cmd = in[4]; need = in[5] << 8 | in[6]; have = need < 57 ? need : 57;
			memcpy(msg, in + 7, have);
		} else if (c == cid && have < need) {
			int k = need - have < 59 ? need - have : 59;
			memcpy(msg + have, in + 5, k); have += k;
		}
		if (have < need) continue;
		printf("request %02x", cmd);
		for (int i = 0; i < need && i < 16; i++) printf(" %02x", msg[i]);
		printf("\n");
		uint8_t out[128]; int len = 0;
		if (cmd == 0x86) {
			memcpy(out, msg, 8);
			out[8] = 0x11; out[9] = 0x22; out[10] = 0x33; out[11] = 0x44;
			out[12] = 2; out[13] = 1; out[14] = 0; out[15] = 0; out[16] = 0x05;
			len = 17;
		} else if (cmd == 0x81) {
			sendFrames(cid, cmd, msg, need);
			continue;
		} else if (cmd == 0x83) {
			memcpy(out, "U2F_V2\x90\x00", 8); len = 8;
		} else if (cmd == 0x90 && need > 0 && msg[0] == 0x04) {
			static const uint8_t info[] = {0x00, 0xa2, 0x01, 0x82, 0x68, 'F', 'I', 'D', 'O', '_', '2', '_', '0',
				0x66, 'U', '2', 'F', '_', 'V', '2', 0x03, 0x50,
				0x4c, 0x69, 0x6e, 0x44, 0x65, 0x63, 0x6b, 0x20, 0x74, 0x65, 0x73, 0x74, 0x20, 0x6b, 0x65, 0x79};
			memcpy(out, info, sizeof(info)); len = sizeof(info);
		} else if (cmd == 0x90) {
			out[0] = 0x27; len = 1; /* CTAP2_ERR_OPERATION_DENIED */
		} else {
			cmd = 0xbf; out[0] = 0x01; len = 1;
		}
		sendFrames(cid, cmd, out, len);
	}
}
