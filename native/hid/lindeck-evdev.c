/*
 * Input devices as Linux evdev devices, part of liblindeck-hid.so: game controllers, and the
 * keyboard and pointers of Wayland sessions.
 *
 * LinDeck (Gamepads.java, VirtualSeat.java) describes each device in /run/lindeck/input/eventN, N
 * from 16 (game controllers from 64); proot shows that folder as /dev/input. Its events come from
 * /run/lindeck/pads/eventN.sock (SOCK_SEQPACKET, one struct input_event per message). The
 * description has KEY=value lines:
 *
 *   NAME, PHYS, UNIQ    strings
 *   BUS, VENDOR, PRODUCT, VERSION    hexadecimal
 *   KEYS    the EV_KEY codes, in decimal, separated by spaces
 *   REL     the EV_REL codes
 *   ABS     the EV_ABS axes as code:minimum:maximum:fuzz:flat[:resolution], separated by spaces
 *   PROPS   the input properties (INPUT_PROP_*)
 *
 * - open("/dev/input/eventN") connects to the socket; the evdev ioctls are answered from the
 *   description. Descriptors passed from another process (by logind's TakeDevice) are known by the
 *   socket's peer address.
 * - read() returns whole events, with the time of the read on CLOCK_REALTIME or the clock that
 *   EVIOCSCLOCKID sets; after the controller is disconnected, reads fail with ENODEV.
 * - Writes (LEDs) go to LinDeck as events. EVIOCGRAB and EVIOCREVOKE go to LinDeck as an 8-byte
 *   message, GRAB_MAGIC and 1 or 0: while a connection holds a grab, LinDeck sends the device's
 *   events to it alone. A revoked descriptor reads and writes nothing more (ENODEV).
 * - /dev/uinput connects to /run/lindeck/pads/uinput.sock: the virtual keyboard of LINDA's key
 *   helper, linda-keyd. LinDeck has one such device, there from the start of the session, so that
 *   the compositor has it already: UI_DEV_CREATE (CREATE_MAGIC) and UI_DEV_DESTROY (DESTROY_MAGIC)
 *   attach to it and detach, events written go to it, and the lights the compositor writes to it
 *   are read back. UI_GET_SYSNAME gives its name from /run/lindeck/seat/uinput (SYSNAME=inputN).
 * - Programs Valve's Steam client starts (lindeck-steam.c) can't open /dev/uinput, and games it
 *   starts see game controllers as Steam Input's virtual pads (28de:11ff).
 * - stat, lstat, fstatat, statx and fstat report a character device with Linux's evdev major: SDL tells
 *   devices apart by device number.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <linux/input.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#include "lindeck-drm.h"
#include "lindeck-evdev.h"
#include "lindeck-steam.h"

#define EXPORT __attribute__((visibility("default")))
#define FIRST_EVENT 16
#define MAX_FDS 4096
#define INPUT_DIR "/run/lindeck/input"
#define SOCKET_DIR "/run/lindeck/pads"
#define EVDEV_MAJOR 13
#define UINPUT_PATH "/dev/uinput"
#define UINPUT_SOCKET SOCKET_DIR "/uinput.sock"
#define UINPUT_DESCRIPTION "/run/lindeck/seat/uinput"
#define UINPUT_MAJOR 10
#define UINPUT_MINOR 223
/* Control messages to LinDeck: a 32-bit magic and a 32-bit value. */
#define GRAB_MAGIC 0x42415247u /* "GRAB" */
#define CREATE_MAGIC 0x41455243u /* "CREA" */
#define DESTROY_MAGIC 0x54534544u /* "DEST" */

typedef struct {
	dev_t dev;
	ino_t ino;
	int number;
	int clock;
	struct input_id id;
	char name[128];
	char phys[64];
	char uniq[64];
	unsigned char keys[KEY_MAX / 8 + 1];
	unsigned char rels[REL_MAX / 8 + 1];
	unsigned char axes[ABS_MAX / 8 + 1];
	unsigned char props[INPUT_PROP_MAX / 8 + 1];
	unsigned int repeat[2];
	/* A /dev/uinput connection, with the virtual keyboard's name. */
	int uinput;
	char sysname[32];
	/* EVIOCREVOKE was called. */
	int revoked;
	unsigned char leds[LED_MAX / 8 + 1];
	struct input_absinfo absinfo[ABS_CNT];
} Pad;

/* As for hidraw devices (lindeck-hid.c): close() frees nothing. */
static Pad *pads[MAX_FDS];
static Pad *retired[MAX_FDS];

/* "/dev/input/eventN" with N >= FIRST_EVENT: N; otherwise -1. */
static int eventNumber(const char *path) {
	static const char prefix[] = "/dev/input/event";
	if (!path || strncmp(path, prefix, sizeof(prefix) - 1) != 0) return -1;
	const char *s = path + sizeof(prefix) - 1;
	if (!*s) return -1;
	int n = 0;
	for (; *s; s++) {
		if (*s < '0' || *s > '9' || n > 1000000) return -1;
		n = n * 10 + (*s - '0');
	}
	return n >= FIRST_EVENT ? n : -1;
}

static void setBit(unsigned char *bits, size_t size, unsigned long bit) {
	if (bit / 8 < size) bits[bit / 8] |= (unsigned char)(1u << (bit % 8));
}

static int hasBit(const unsigned char *bits, size_t size, unsigned long bit) {
	return bit / 8 < size && (bits[bit / 8] >> (bit % 8)) & 1;
}

static const char *value(const char *text, const char *key, char *out, size_t size) {
	size_t length = strlen(key);
	for (const char *line = text; line && *line;) {
		const char *end = strchr(line, '\n');
		if (!end) end = line + strlen(line);
		if (strncmp(line, key, length) == 0 && line[length] == '=') {
			const char *v = line + length + 1;
			snprintf(out, size, "%.*s", (int)(end - v), v);
			return out;
		}
		line = *end ? end + 1 : NULL;
	}
	if (size) out[0] = 0;
	return NULL;
}

/* Decimal codes separated by spaces, as bits. */
static void codes(char *field, unsigned char *bits, size_t size, unsigned long max) {
	for (char *s = field, *end; *s; s = end) {
		unsigned long code = strtoul(s, &end, 10);
		if (end == s) break;
		if (code <= max) setBit(bits, size, code);
	}
}

static Pad *loadPad(int n) {
	char path[128], text[8192], field[4096];
	snprintf(path, sizeof(path), INPUT_DIR "/event%d", n);
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd == -1) return NULL;
	ssize_t total = 0;
	while ((size_t)total < sizeof(text) - 1) {
		ssize_t r = read(fd, text + total, sizeof(text) - 1 - total);
		if (r < 0 && errno == EINTR) continue;
		if (r <= 0) break;
		total += r;
	}
	close(fd);
	text[total] = 0;
	if (!value(text, "NAME", field, sizeof(field))) return NULL;
	Pad *p = calloc(1, sizeof(*p));
	if (!p) return NULL;
	p->number = n;
	p->clock = CLOCK_REALTIME;
	snprintf(p->name, sizeof(p->name), "%s", field);
	value(text, "PHYS", p->phys, sizeof(p->phys));
	value(text, "UNIQ", p->uniq, sizeof(p->uniq));
	if (value(text, "BUS", field, sizeof(field))) p->id.bustype = (uint16_t)strtoul(field, NULL, 16);
	if (value(text, "VENDOR", field, sizeof(field))) p->id.vendor = (uint16_t)strtoul(field, NULL, 16);
	if (value(text, "PRODUCT", field, sizeof(field))) p->id.product = (uint16_t)strtoul(field, NULL, 16);
	if (value(text, "VERSION", field, sizeof(field))) p->id.version = (uint16_t)strtoul(field, NULL, 16);
	if (value(text, "KEYS", field, sizeof(field))) codes(field, p->keys, sizeof(p->keys), KEY_MAX);
	if (value(text, "REL", field, sizeof(field))) codes(field, p->rels, sizeof(p->rels), REL_MAX);
	if (value(text, "PROPS", field, sizeof(field))) codes(field, p->props, sizeof(p->props), INPUT_PROP_MAX);
	/* Games Steam starts look for Steam Input's virtual pads, and Steam can't make them here (no
	 * uinput for it, below): they see the controller as one. */
	if (n >= 64 && lindeckSteamGame()) {
		p->id = (struct input_id){.bustype = BUS_USB, .vendor = 0x28de, .product = 0x11ff, .version = 1};
		snprintf(p->name, sizeof(p->name), "Microsoft X-Box 360 pad %d", n - 64);
	}
	p->repeat[0] = 250;
	p->repeat[1] = 33;
	if (value(text, "ABS", field, sizeof(field))) {
		for (char *s = field, *end; *s; s = end) {
			long v[6] = {0};
			end = s;
			int i;
			for (i = 0; i < 6; i++) {
				char *after;
				v[i] = strtol(end, &after, 10);
				if (after == end) break;
				end = after;
				if (*end != ':') {
					i++;
					break;
				}
				end++;
			}
			if (i < 3) break;
			if (v[0] >= 0 && v[0] <= ABS_MAX) {
				setBit(p->axes, sizeof(p->axes), (unsigned long)v[0]);
				struct input_absinfo *a = &p->absinfo[v[0]];
				a->minimum = (int32_t)v[1];
				a->maximum = (int32_t)v[2];
				a->fuzz = (int32_t)v[3];
				a->flat = (int32_t)v[4];
				a->resolution = (int32_t)v[5];
				/* At rest: the middle of a stick's range, a trigger's minimum. */
				a->value = a->minimum < 0 ? 0 : a->minimum;
			}
		}
	}
	return p;
}

static Pad *loadUinput(void) {
	char text[256];
	int fd = open(UINPUT_DESCRIPTION, O_RDONLY | O_CLOEXEC);
	if (fd == -1) return NULL;
	ssize_t r = read(fd, text, sizeof(text) - 1);
	close(fd);
	if (r <= 0) return NULL;
	text[r] = 0;
	Pad *p = calloc(1, sizeof(*p));
	if (!p) return NULL;
	if (!value(text, "SYSNAME", p->sysname, sizeof(p->sysname))) {
		free(p);
		return NULL;
	}
	p->number = -1;
	p->uinput = 1;
	p->clock = CLOCK_MONOTONIC;
	return p;
}

int evdevOpen(const char *path, int flags) {
	int n = path && strcmp(path, UINPUT_PATH) == 0 ? -1 : eventNumber(path);
	if (n < 0 && (!path || strcmp(path, UINPUT_PATH) != 0)) return -2;
	/* LinDeck's uinput device is LINDA's keyboard: Steam's virtual pads would type into it. */
	if (n < 0 && lindeckSteamProcess()) {
		errno = ENOENT;
		return -1;
	}
	struct sockaddr_un address = {.sun_family = AF_UNIX};
	if (n >= 0) snprintf(address.sun_path, sizeof(address.sun_path), SOCKET_DIR "/event%d.sock", n);
	else snprintf(address.sun_path, sizeof(address.sun_path), "%s", UINPUT_SOCKET);
	int s = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
	if (s == -1) return -1;
	if (connect(s, (struct sockaddr *)&address, sizeof(address)) == -1) {
		int e = errno;
		close(s);
		errno = e == ECONNREFUSED || e == ENOENT ? ENODEV : e;
		return -1;
	}
	if (s >= MAX_FDS) {
		int low = fcntl(s, F_DUPFD_CLOEXEC, 3);
		close(s);
		s = low;
		if (s == -1) return -1;
	}
	Pad *p = n >= 0 ? loadPad(n) : loadUinput();
	struct stat st;
	if (!p || s >= MAX_FDS || lindeckRealFstat(s, &st) == -1) {
		free(p);
		close(s);
		errno = ENODEV;
		return -1;
	}
	p->dev = st.st_dev;
	p->ino = st.st_ino;
	if (!(flags & O_CLOEXEC)) fcntl(s, F_SETFD, 0);
	if (flags & O_NONBLOCK) fcntl(s, F_SETFL, fcntl(s, F_GETFL) | O_NONBLOCK);
	free(__atomic_exchange_n(&retired[s], NULL, __ATOMIC_ACQ_REL));
	__atomic_store_n(&pads[s], p, __ATOMIC_RELEASE);
	return s;
}

/* The controller opened as fd, while fd is still that connection. */
static Pad *padOf(int fd) {
	if (fd < 0 || fd >= MAX_FDS) return NULL;
	Pad *p = __atomic_load_n(&pads[fd], __ATOMIC_ACQUIRE);
	struct stat st;
	if (!p || lindeckRealFstat(fd, &st) == -1 || st.st_ino != p->ino || st.st_dev != p->dev) return NULL;
	return p;
}

/* A descriptor of a device passed from another process: its socket's peer address names it. */
static Pad *adopt(int fd) {
	if (fd < 0 || fd >= MAX_FDS) return NULL;
	struct sockaddr_un address;
	socklen_t length = sizeof(address);
	memset(&address, 0, sizeof(address));
	if (getpeername(fd, (struct sockaddr *)&address, &length) == -1 || address.sun_family != AF_UNIX) return NULL;
	address.sun_path[sizeof(address.sun_path) - 1] = 0;
	const char *name = strstr(address.sun_path, "/pads/event");
	if (!name) return NULL;
	char *end;
	long n = strtol(name + 11, &end, 10);
	if (end == name + 11 || strcmp(end, ".sock") != 0 || n < FIRST_EVENT || n > 100000) return NULL;
	Pad *p = loadPad((int)n);
	struct stat st;
	if (!p || lindeckRealFstat(fd, &st) == -1) {
		free(p);
		return NULL;
	}
	p->dev = st.st_dev;
	p->ino = st.st_ino;
	free(__atomic_exchange_n(&retired[fd], __atomic_exchange_n(&pads[fd], p, __ATOMIC_ACQ_REL), __ATOMIC_ACQ_REL));
	return p;
}

int evdevHas(int fd) {
	return fd >= 0 && fd < MAX_FDS && __atomic_load_n(&pads[fd], __ATOMIC_RELAXED) && padOf(fd);
}

void evdevDup(int oldFd, int newFd) {
	if (newFd < 0 || newFd >= MAX_FDS || newFd == oldFd) return;
	Pad *old = padOf(oldFd);
	Pad *copy = NULL;
	if (old) {
		copy = malloc(sizeof(*copy));
		if (copy) memcpy(copy, old, sizeof(*copy));
	}
	/* A descriptor number dup2 reused is no longer what it was. */
	Pad *was = __atomic_exchange_n(&pads[newFd], copy, __ATOMIC_ACQ_REL);
	if (was) free(__atomic_exchange_n(&retired[newFd], was, __ATOMIC_ACQ_REL));
}

void evdevClose(int fd) {
	if (fd < 0 || fd >= MAX_FDS || !__atomic_load_n(&pads[fd], __ATOMIC_RELAXED)) return;
	Pad *p = __atomic_exchange_n(&pads[fd], NULL, __ATOMIC_ACQ_REL);
	if (p) (void)__atomic_exchange_n(&retired[fd], p, __ATOMIC_ACQ_REL);
}

ssize_t evdevRead(int fd, void *buffer, size_t size) {
	Pad *p = padOf(fd);
	struct input_event *events = buffer;
	size_t count = size / sizeof(struct input_event), n = 0;
	if (!p || count == 0) {
		errno = EINVAL;
		return -1;
	}
	if (p->revoked) {
		errno = ENODEV;
		return -1;
	}
	while (n < count) {
		ssize_t r = recv(fd, &events[n], sizeof(struct input_event), n ? MSG_DONTWAIT : 0);
		if (r < 0 && errno == EINTR && !n) continue;
		if (r < 0) {
			if (n) break;
			return -1;
		}
		if (r == 0) {
			if (n) break;
			errno = ENODEV;
			return -1;
		}
		if (r != sizeof(struct input_event)) continue;
		struct timespec now;
		clock_gettime(p->clock, &now);
		events[n].input_event_sec = now.tv_sec;
		events[n].input_event_usec = now.tv_nsec / 1000;
		if (events[n].type == EV_ABS && events[n].code <= ABS_MAX) p->absinfo[events[n].code].value = events[n].value;
		n++;
	}
	return (ssize_t)(n * sizeof(struct input_event));
}

void evdevAsDevice(int fd, struct stat *st) {
	Pad *p = padOf(fd);
	if (!p && S_ISSOCK(st->st_mode)) p = adopt(fd);
	if (!p) return;
	st->st_mode = S_IFCHR | 0660;
	st->st_rdev = p->uinput ? makedev(UINPUT_MAJOR, UINPUT_MINOR) : makedev(EVDEV_MAJOR, 64 + p->number);
}

static int copyString(void *argument, unsigned int size, const char *s) {
	size_t length = strlen(s) + 1;
	if (length > size) length = size;
	if (length) {
		memcpy(argument, s, length);
		((char *)argument)[length - 1] = 0;
	}
	return (int)length;
}

/* A bitmap of maxBit + 1 bits, as the kernel copies it: in longs, at most size bytes. */
static int copyBits(void *argument, unsigned int size, const unsigned char *bits, size_t bitsSize, unsigned long maxBit) {
	size_t bytes = (maxBit / 64 + 1) * 8;
	if (bytes > size) bytes = size;
	memset(argument, 0, bytes);
	memcpy(argument, bits, bitsSize < bytes ? bitsSize : bytes);
	return (int)bytes;
}

/* A whole message to LinDeck, waiting while the socket's queue is full (a descriptor may be in
 * non-blocking mode). */
static int sendWhole(int fd, const void *message, size_t size) {
	for (int tries = 0; tries < 100; tries++) {
		ssize_t r = send(fd, message, size, MSG_NOSIGNAL | MSG_DONTWAIT);
		if (r == (ssize_t)size) return 0;
		if (r < 0 && errno == EINTR) continue;
		if (r < 0 && errno != EAGAIN) {
			errno = ENODEV;
			return -1;
		}
		struct pollfd pfd = {.fd = fd, .events = POLLOUT};
		poll(&pfd, 1, 10);
	}
	errno = EAGAIN;
	return -1;
}

static int control(int fd, uint32_t magic, uint32_t value) {
	uint32_t message[2] = {magic, value};
	return sendWhole(fd, message, sizeof(message));
}

static int uinputIoctl(int fd, Pad *p, unsigned long request, void *argument) {
	unsigned int nr = _IOC_NR(request), size = _IOC_SIZE(request), dir = _IOC_DIR(request);
	if (_IOC_TYPE(request) != 'U') {
		errno = EINVAL;
		return -1;
	}
	if (dir == _IOC_NONE && nr == 1) {
		/* UI_DEV_CREATE */
		return control(fd, CREATE_MAGIC, 1);
	}
	if (dir == _IOC_NONE && nr == 2) {
		/* UI_DEV_DESTROY */
		return control(fd, DESTROY_MAGIC, 0);
	}
	if (dir == _IOC_WRITE && (nr == 3 || nr == 4 || (nr >= 100 && nr <= 110))) {
		/* UI_DEV_SETUP, UI_ABS_SETUP, UI_SET_*BIT, UI_SET_PHYS: the device is LinDeck's. */
		return 0;
	}
	if (dir == _IOC_READ && nr == 0x2c) return copyString(argument, size, p->sysname); /* UI_GET_SYSNAME */
	if (dir == _IOC_READ && nr == 0x2d) {
		/* UI_GET_VERSION */
		*(unsigned int *)argument = 5;
		return 0;
	}
	errno = EINVAL;
	return -1;
}

int evdevIoctl(int fd, unsigned long request, void *argument) {
	Pad *p = padOf(fd);
	if (!p) p = adopt(fd);
	if (!p) return -2;
	if (p->revoked) {
		errno = ENODEV;
		return -1;
	}
	if (p->uinput) return uinputIoctl(fd, p, request, argument);
	if (_IOC_TYPE(request) != 'E') {
		errno = EINVAL;
		return -1;
	}
	unsigned int nr = _IOC_NR(request), size = _IOC_SIZE(request), dir = _IOC_DIR(request);
	unsigned char none[KEY_MAX / 8 + 1] = {0};
	if (dir == _IOC_READ) {
		if (nr == _IOC_NR(EVIOCGVERSION)) {
			*(int *)argument = EV_VERSION;
			return 0;
		}
		if (nr == _IOC_NR(EVIOCGID)) {
			memcpy(argument, &p->id, sizeof(p->id));
			return 0;
		}
		if (nr == 0x06) return copyString(argument, size, p->name);
		if (nr == 0x07) return copyString(argument, size, p->phys);
		if (nr == 0x08) return copyString(argument, size, p->uniq);
		if (nr == 0x09) return copyBits(argument, size, p->props, sizeof(p->props), INPUT_PROP_MAX);
		if (nr == _IOC_NR(EVIOCGREP)) {
			memcpy(argument, p->repeat, size < sizeof(p->repeat) ? size : sizeof(p->repeat));
			return 0;
		}
		/* Key, LED, sound and switch states: none on. */
		if (nr == 0x18) return copyBits(argument, size, none, 0, KEY_MAX);
		if (nr == 0x19) return copyBits(argument, size, p->leds, sizeof(p->leds), LED_MAX);
		if (nr == 0x1a) return copyBits(argument, size, none, 0, SND_MAX);
		if (nr == 0x1b) return copyBits(argument, size, none, 0, SW_MAX);
		if (nr >= 0x20 && nr < 0x40) {
			/* EVIOCGBIT(type): the event types, or one type's codes. */
			unsigned int type = nr - 0x20;
			if (type == 0) {
				unsigned char types[4] = {0};
				setBit(types, sizeof(types), EV_SYN);
				if (memcmp(p->keys, none, sizeof(p->keys))) setBit(types, sizeof(types), EV_KEY);
				if (memcmp(p->rels, none, sizeof(p->rels))) setBit(types, sizeof(types), EV_REL);
				if (memcmp(p->axes, none, sizeof(p->axes))) setBit(types, sizeof(types), EV_ABS);
				return copyBits(argument, size, types, sizeof(types), EV_MAX);
			}
			if (type == EV_KEY) return copyBits(argument, size, p->keys, sizeof(p->keys), KEY_MAX);
			if (type == EV_ABS) return copyBits(argument, size, p->axes, sizeof(p->axes), ABS_MAX);
			if (type == EV_REL) return copyBits(argument, size, p->rels, sizeof(p->rels), REL_MAX);
			unsigned long max = type == EV_REL ? REL_MAX : type == EV_MSC ? MSC_MAX : type == EV_LED ? LED_MAX
				: type == EV_SND ? SND_MAX : type == EV_FF ? FF_MAX : type == EV_SW ? SW_MAX : 0;
			if (!max) {
				errno = EINVAL;
				return -1;
			}
			return copyBits(argument, size, none, 0, max);
		}
		if (nr >= 0x40 && nr < 0x40 + ABS_CNT) {
			/* EVIOCGABS(axis) */
			unsigned int axis = nr - 0x40;
			if (!hasBit(p->axes, sizeof(p->axes), axis)) {
				errno = EINVAL;
				return -1;
			}
			memcpy(argument, &p->absinfo[axis], size < sizeof(struct input_absinfo) ? size : sizeof(struct input_absinfo));
			return 0;
		}
		if (nr == _IOC_NR(EVIOCGEFFECTS)) {
			*(int *)argument = 0;
			return 0;
		}
	} else if (dir == _IOC_WRITE) {
		/* EVIOCGRAB: the device's events to this connection alone, or to every one again. */
		if (nr == 0x90) return control(fd, GRAB_MAGIC, argument != NULL);
		/* EVIOCREVOKE: let go, and this descriptor is done. */
		if (nr == 0x91) {
			control(fd, GRAB_MAGIC, 0);
			p->revoked = 1;
			return 0;
		}
		/* EVIOCSMASK: each connection has its own events. */
		if (nr == 0x93) return 0;
		if (nr == _IOC_NR(EVIOCSREP)) {
			memcpy(p->repeat, argument, size < sizeof(p->repeat) ? size : sizeof(p->repeat));
			return 0;
		}
		if (nr == _IOC_NR(EVIOCSCLOCKID)) {
			int clock = *(int *)argument;
			if (clock != CLOCK_REALTIME && clock != CLOCK_MONOTONIC && clock != CLOCK_BOOTTIME) {
				errno = EINVAL;
				return -1;
			}
			p->clock = clock;
			return 0;
		}
		if (nr >= 0xc0 && nr < 0xc0 + ABS_CNT && hasBit(p->axes, sizeof(p->axes), nr - 0xc0)) {
			/* EVIOCSABS(axis): kept for this connection. */
			struct input_absinfo *a = &p->absinfo[nr - 0xc0];
			int32_t current = a->value;
			memcpy(a, argument, size < sizeof(*a) ? size : sizeof(*a));
			a->value = current;
			return 0;
		}
	} else if (dir == (_IOC_READ | _IOC_WRITE) && nr == 0x92) {
		/* EVIOCGMASK */
		return 0;
	}
	errno = EINVAL;
	return -1;
}

/* Each event written goes to LinDeck: the lights of a keyboard, the keys of the virtual keyboard. */
ssize_t evdevWrite(int fd, const void *buffer, size_t size) {
	Pad *p = padOf(fd);
	if (!p || size % sizeof(struct input_event)) {
		errno = EINVAL;
		return -1;
	}
	if (p->revoked) {
		errno = ENODEV;
		return -1;
	}
	const struct input_event *events = buffer;
	size_t count = size / sizeof(struct input_event);
	for (size_t i = 0; i < count; i++) {
		if (events[i].type == EV_LED && events[i].code <= LED_MAX) {
			if (events[i].value) setBit(p->leds, sizeof(p->leds), events[i].code);
			else p->leds[events[i].code / 8] &= (unsigned char)~(1u << (events[i].code % 8));
		}
		if (sendWhole(fd, &events[i], sizeof(events[i])) != 0) {
			if (i) return (ssize_t)(i * sizeof(struct input_event));
			return -1;
		}
	}
	return (ssize_t)size;
}

/* ---- stat ---- */

static void asEvent(const char *path, struct stat *st) {
	if (drmAsNode(path, st)) return;
	int n = eventNumber(path);
	if (n < 0 || !S_ISREG(st->st_mode)) return;
	st->st_mode = S_IFCHR | 0660;
	st->st_rdev = makedev(EVDEV_MAJOR, 64 + n);
	st->st_size = 0;
}

/* fstatat(fd, "", AT_EMPTY_PATH) is fstat. */
static void atPath(int dirfd, const char *path, struct stat *st, int flags) {
	if (path && !*path && (flags & AT_EMPTY_PATH)) lindeckAsDevice(dirfd, st);
	else asEvent(path, st);
}

typedef int (*StatFn)(const char *, struct stat *);
typedef int (*XstatFn)(int, const char *, struct stat *);
typedef int (*StatAtFn)(int, const char *, struct stat *, int);
typedef int (*XstatAtFn)(int, int, const char *, struct stat *, int);

#define REAL_ANY(name, type) \
	static type real_##name; \
	if (!real_##name) real_##name = (type)dlsym(RTLD_NEXT, #name); \
	if (!real_##name) real_##name = (type)dlvsym(RTLD_NEXT, #name, "GLIBC_2.17"); \
	if (!real_##name) { \
		errno = ENOSYS; \
		return -1; \
	}

/* glibc before 2.33 declares these as inline functions in its headers: they are named for the
 * linker only. On arm64, struct stat64 is struct stat. */
EXPORT int hookStat(const char *path, struct stat *st) __asm__("stat");
EXPORT int hookStat64(const char *path, struct stat *st) __asm__("stat64");
EXPORT int hookLstat(const char *path, struct stat *st) __asm__("lstat");
EXPORT int hookLstat64(const char *path, struct stat *st) __asm__("lstat64");
EXPORT int hookFstatat(int dirfd, const char *path, struct stat *st, int flags) __asm__("fstatat");
EXPORT int hookFstatat64(int dirfd, const char *path, struct stat *st, int flags) __asm__("fstatat64");

#define STAT_HOOK(hook, name) \
	EXPORT int hook(const char *path, struct stat *st) { \
		REAL_ANY(name, StatFn); \
		int r = real_##name(path, st); \
		if (r == 0) asEvent(path, st); \
		return r; \
	}

STAT_HOOK(hookStat, stat)
STAT_HOOK(hookStat64, stat64)
STAT_HOOK(hookLstat, lstat)
STAT_HOOK(hookLstat64, lstat64)

#define STATAT_HOOK(hook, name) \
	EXPORT int hook(int dirfd, const char *path, struct stat *st, int flags) { \
		REAL_ANY(name, StatAtFn); \
		int r = real_##name(dirfd, path, st, flags); \
		if (r == 0) atPath(dirfd, path, st, flags); \
		return r; \
	}

STATAT_HOOK(hookFstatat, fstatat)
STATAT_HOOK(hookFstatat64, fstatat64)

EXPORT int hookXstat(int version, const char *path, struct stat *st) __asm__("__xstat");
EXPORT int hookXstat64(int version, const char *path, struct stat *st) __asm__("__xstat64");
EXPORT int hookLxstat(int version, const char *path, struct stat *st) __asm__("__lxstat");
EXPORT int hookLxstat64(int version, const char *path, struct stat *st) __asm__("__lxstat64");
EXPORT int hookFxstatat(int version, int dirfd, const char *path, struct stat *st, int flags) __asm__("__fxstatat");
EXPORT int hookFxstatat64(int version, int dirfd, const char *path, struct stat *st, int flags)
	__asm__("__fxstatat64");

#define XSTAT_HOOK(hook, name) \
	EXPORT int hook(int version, const char *path, struct stat *st) { \
		REAL_ANY(name, XstatFn); \
		int r = real_##name(version, path, st); \
		if (r == 0) asEvent(path, st); \
		return r; \
	}

XSTAT_HOOK(hookXstat, __xstat)
XSTAT_HOOK(hookXstat64, __xstat64)
XSTAT_HOOK(hookLxstat, __lxstat)
XSTAT_HOOK(hookLxstat64, __lxstat64)

#define XSTATAT_HOOK(hook, name) \
	EXPORT int hook(int version, int dirfd, const char *path, struct stat *st, int flags) { \
		REAL_ANY(name, XstatAtFn); \
		int r = real_##name(version, dirfd, path, st, flags); \
		if (r == 0) atPath(dirfd, path, st, flags); \
		return r; \
	}

XSTATAT_HOOK(hookFxstatat, __fxstatat)
XSTATAT_HOOK(hookFxstatat64, __fxstatat64)

typedef int (*StatxFn)(int, const char *, int, unsigned int, struct statx *);

EXPORT int statx(int dirfd, const char *path, int flags, unsigned int mask, struct statx *st) {
	REAL_ANY(statx, StatxFn);
	int r = real_statx(dirfd, path, flags, mask, st);
	if (r != 0) return r;
	struct stat s;
	memset(&s, 0, sizeof(s));
	s.st_mode = st->stx_mode;
	if (!*path && (flags & AT_EMPTY_PATH)) {
		if (!S_ISSOCK(s.st_mode)) return r;
		lindeckAsDevice(dirfd, &s);
	} else {
		asEvent(path, &s);
	}
	if (S_ISCHR(s.st_mode) && !S_ISCHR(st->stx_mode)) {
		st->stx_mode = (uint16_t)s.st_mode;
		st->stx_rdev_major = major(s.st_rdev);
		st->stx_rdev_minor = minor(s.st_rdev);
		st->stx_size = 0;
	}
	return r;
}
