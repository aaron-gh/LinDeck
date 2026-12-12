/*
 * liblindeck-hid.so: the USB HID devices LinDeck passes through from Android (security keys), as
 * Linux hidraw devices. Loaded into every program of a LinDeck distribution through
 * /etc/ld.so.preload (NixOS: /etc/ld-nix.so.preload).
 *
 * LinDeck (SecurityKeys.java) describes each device in a sysfs-like tree in /run/lindeck/hid
 * (LINDECK_HID_DIR):
 *
 *   class/hidrawN   the hidraw device's folder, relative to the tree
 *   devices/...     folders of the USB device, its interface, the HID device and the hidraw device,
 *                   each with a uevent file (KEY=value lines, with SUBSYSTEM and DEVTYPE) and
 *                   attribute files; the HID device's folder has report_descriptor, and the hidraw
 *                   device's folder a "device" link to it
 *   hidrawN.sock    SOCK_SEQPACKET: one message per report, as hidraw reads and writes reports
 *   events.sock     SOCK_SEQPACKET: "add hidrawN FOLDER" and "remove hidrawN FOLDER" messages
 *
 * - open("/dev/hidrawN") connects to hidrawN.sock; the hidraw ioctls are answered from the files.
 *   N starts at 64: Linux numbers its hidraw devices below 64 (HIDRAW_MAX_DEVICES).
 * - libudev: an enumeration that matches the hidraw subsystem lists these devices too, devices are
 *   made from their folders, and monitors report devices being added and removed (the monitor's
 *   file descriptor is an epoll descriptor with libudev's netlink socket and events.sock). Other
 *   devices go to libudev. Programs that load libudev with dlopen (Firefox, Chromium) get
 *   liblindeck-udev.so, which has no symbols of its own and depends on this library, then on
 *   libudev: symbols are looked up in that order.
 *
 * The same library makes game controllers and the keyboard and pointer of Wayland sessions Linux
 * evdev devices (lindeck-evdev.c), makes LinDeck's display a DRM/KMS device for Wayland compositors
 * (lindeck-drm.c), with their sysfs folders listed in libudev enumerations (below), and makes
 * written file pages executable where Android's policy refuses it, for Wine (lindeck-exec.c), and
 * opens /proc/N/root, which proot can't, as the root (procRoot, below). Valve's Steam client gets
 * the workarounds in lindeck-steam.c.
 *
 * Built by build.sh against glibc 2.31, with glibc 2.17's symbol versions only (the first for
 * arm64), so that it loads into programs with an older glibc too, such as those in snaps with an
 * old base; a library that /etc/ld.so.preload names and that fails to load stops every program.
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <fnmatch.h>
#include <limits.h>
#include <linux/hidraw.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <sys/un.h>
#include <unistd.h>

#include "lindeck-drm.h"
#include "lindeck-evdev.h"
#include "lindeck-steam.h"

#define EXPORT __attribute__((visibility("default")))
#define FIRST_NODE 64
#define MAX_FDS 4096

struct udev;
struct udev_device;
struct udev_enumerate;
struct udev_monitor;
struct udev_list_entry;

/* ---- Files ---- */

static const char *hidDir(void) {
	/* Not in set-user-ID programs (sudo with pam_u2f), where the user sets the environment. */
	const char *d = secure_getenv("LINDECK_HID_DIR");
	return d && *d ? d : "/run/lindeck/hid";
}

/* Reads up to size - 1 bytes and ends them with 0; returns the length, or -1. */
static ssize_t readFile(const char *path, char *buffer, size_t size) {
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd == -1) return -1;
	size_t total = 0;
	while (total + 1 < size) {
		ssize_t n = read(fd, buffer + total, size - 1 - total);
		if (n < 0 && errno == EINTR) continue;
		if (n <= 0) break;
		total += n;
	}
	close(fd);
	buffer[total] = 0;
	return (ssize_t)total;
}

static int exists(const char *path) {
	return access(path, F_OK) == 0;
}

/* "hidrawN" with N >= FIRST_NODE: N; otherwise -1. */
static int nodeNumber(const char *name) {
	if (!name || strncmp(name, "hidraw", 6) != 0 || !name[6]) return -1;
	int n = 0;
	for (const char *s = name + 6; *s; s++) {
		if (*s < '0' || *s > '9' || n > 1000000) return -1;
		n = n * 10 + (*s - '0');
	}
	return n >= FIRST_NODE ? n : -1;
}

/* The folder of hidraw device N (class/hidrawN), in buffer; 0 on success. */
static int nodeFolder(int n, char *buffer, size_t size) {
	char path[PATH_MAX], rel[PATH_MAX];
	snprintf(path, sizeof(path), "%s/class/hidraw%d", hidDir(), n);
	ssize_t len = readFile(path, rel, sizeof(rel));
	if (len <= 0) return -1;
	while (len > 0 && (rel[len - 1] == '\n' || rel[len - 1] == ' ')) rel[--len] = 0;
	if (strstr(rel, "..") || rel[0] == '/') return -1;
	snprintf(buffer, size, "%s/%s", hidDir(), rel);
	return 0;
}

static unsigned long hexValue(const char *s, const char **end) {
	unsigned long v = 0;
	for (;; s++) {
		int d;
		if (*s >= '0' && *s <= '9') d = *s - '0';
		else if (*s >= 'a' && *s <= 'f') d = *s - 'a' + 10;
		else if (*s >= 'A' && *s <= 'F') d = *s - 'A' + 10;
		else break;
		v = v * 16 + d;
	}
	if (end) *end = s;
	return v;
}

static unsigned long decimalValue(const char *s) {
	unsigned long v = 0;
	for (; *s >= '0' && *s <= '9'; s++) v = v * 10 + (*s - '0');
	return v;
}

/* The value of KEY in KEY=value lines, copied to out. */
static int lineValue(const char *text, const char *key, char *out, size_t size) {
	size_t length = strlen(key);
	for (const char *line = text; line && *line;) {
		const char *end = strchr(line, '\n');
		if (!end) end = line + strlen(line);
		if (strncmp(line, key, length) == 0 && line[length] == '=') {
			const char *v = line + length + 1;
			snprintf(out, size, "%.*s", (int)(end - v), v);
			return 0;
		}
		line = *end ? end + 1 : NULL;
	}
	if (size) out[0] = 0;
	return -1;
}

/* ---- hidraw device nodes ---- */

typedef struct {
	dev_t dev;
	ino_t ino;
	/* The device number fstat reports, with a major from Linux's dynamic range. */
	dev_t rdev;
	uint32_t bus;
	uint16_t vendor;
	uint16_t product;
	int size;
	unsigned char descriptor[HID_MAX_DESCRIPTOR_SIZE];
	char name[128];
	char phys[64];
	char uniq[64];
} Node;

/* The device of each open descriptor. close() may run in a fork or vfork child or a signal handler,
 * so it takes no lock and frees nothing: a closed descriptor's device is kept in retired[] until
 * openNode() reuses the descriptor. */
static Node *nodes[MAX_FDS];
static Node *retired[MAX_FDS];
/* For enumerations. */
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

typedef int (*OpenFn)(const char *, int, ...);
typedef int (*OpenAtFn)(int, const char *, int, ...);
typedef int (*OpenCheckFn)(const char *, int);
typedef int (*OpenAtCheckFn)(int, const char *, int);
typedef int (*CloseFn)(int);
typedef int (*FlockFn)(int, int);
typedef int (*IoctlFn)(int, unsigned long, ...);
typedef void *(*DlopenFn)(const char *, int);
typedef int (*FstatFn)(int, struct stat *);
typedef int (*FxstatFn)(int, int, struct stat *);
typedef ssize_t (*ReadFn)(int, void *, size_t);
typedef ssize_t (*ReadChkFn)(int, void *, size_t, size_t);
typedef ssize_t (*WriteFn)(int, const void *, size_t);

/* The next definitions of the functions this library replaces, looked up when it loads (dlsym isn't
 * safe in a signal handler or a fork child), or at the first call before that. */
#define REALS(X) \
	X(open, OpenFn) X(open64, OpenFn) X(openat, OpenAtFn) X(openat64, OpenAtFn) X(__open_2, OpenCheckFn) \
	X(__open64_2, OpenCheckFn) X(__openat_2, OpenAtCheckFn) X(__openat64_2, OpenAtCheckFn) X(close, CloseFn) \
	X(flock, FlockFn) X(ioctl, IoctlFn) X(fstat, FstatFn) X(fstat64, FstatFn) X(read, ReadFn) \
	X(__read_chk, ReadChkFn) X(write, WriteFn)
#define DECLARE_REAL(name, type) static type real_##name;
REALS(DECLARE_REAL)
#define REAL(name, type) \
	if (!real_##name) real_##name = (type)dlsym(RTLD_NEXT, #name)

/* fstat: a function since glibc 2.33, __fxstat (version 0 on arm64) before. */
static FstatFn fstatFn;
static FxstatFn fxstatFn;

static void resolveFstat(void) {
	if (fstatFn || fxstatFn) return;
	fstatFn = (FstatFn)dlsym(RTLD_NEXT, "fstat");
	if (!fstatFn) fxstatFn = (FxstatFn)dlsym(RTLD_NEXT, "__fxstat");
}

int lindeckRealFstat(int fd, struct stat *st) {
	resolveFstat();
	if (fstatFn) return fstatFn(fd, st);
	if (fxstatFn) return fxstatFn(0, fd, st);
	errno = ENOSYS;
	return -1;
}

/* The HID device's attributes, from the folder above the hidraw device's. */
static Node *loadNode(int n) {
	char folder[PATH_MAX], path[PATH_MAX + 32], uevent[4096], id[64];
	if (nodeFolder(n, folder, sizeof(folder)) != 0) return NULL;
	char *slash = strrchr(folder, '/');
	if (!slash) return NULL;
	*slash = 0; /* .../hidraw */
	slash = strrchr(folder, '/');
	if (!slash) return NULL;
	*slash = 0; /* the HID device */
	Node *node = calloc(1, sizeof(*node));
	if (!node) return NULL;
	snprintf(path, sizeof(path), "%s/uevent", folder);
	if (readFile(path, uevent, sizeof(uevent)) < 0) goto fail;
	/* HID_ID=0003:00001050:00000407 */
	if (lineValue(uevent, "HID_ID", id, sizeof(id)) == 0) {
		const char *p = id;
		node->bus = hexValue(p, &p);
		if (*p == ':') node->vendor = hexValue(p + 1, &p);
		if (*p == ':') node->product = hexValue(p + 1, &p);
	}
	lineValue(uevent, "HID_NAME", node->name, sizeof(node->name));
	lineValue(uevent, "HID_PHYS", node->phys, sizeof(node->phys));
	lineValue(uevent, "HID_UNIQ", node->uniq, sizeof(node->uniq));
	snprintf(path, sizeof(path), "%s/report_descriptor", folder);
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd == -1) goto fail;
	ssize_t size = read(fd, node->descriptor, sizeof(node->descriptor));
	close(fd);
	if (size <= 0) goto fail;
	node->size = (int)size;
	return node;
fail:
	free(node);
	return NULL;
}

static int openNode(int n, int flags) {
	struct sockaddr_un address = {.sun_family = AF_UNIX};
	int len = snprintf(address.sun_path, sizeof(address.sun_path), "%s/hidraw%d.sock", hidDir(), n);
	if (len < 0 || (size_t)len >= sizeof(address.sun_path)) {
		errno = ENAMETOOLONG;
		return -1;
	}
	int s = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
	if (s == -1) return -1;
	if (connect(s, (struct sockaddr *)&address, sizeof(address)) == -1) {
		int e = errno;
		close(s);
		errno = e == ECONNREFUSED ? ENODEV : e;
		return -1;
	}
	if (s >= MAX_FDS) {
		/* A program with many descriptors: a low one, for nodes[]. */
		int low = fcntl(s, F_DUPFD_CLOEXEC, 3);
		close(s);
		s = low;
		if (s == -1) return -1;
	}
	Node *node = loadNode(n);
	struct stat st;
	if (!node || s >= MAX_FDS || lindeckRealFstat(s, &st) == -1) {
		free(node);
		close(s);
		errno = ENODEV;
		return -1;
	}
	node->dev = st.st_dev;
	node->ino = st.st_ino;
	node->rdev = makedev(511, n);
	if (!(flags & O_CLOEXEC)) fcntl(s, F_SETFD, 0);
	if (flags & O_NONBLOCK) fcntl(s, F_SETFL, fcntl(s, F_GETFL) | O_NONBLOCK);
	free(__atomic_exchange_n(&retired[s], NULL, __ATOMIC_ACQ_REL));
	/* A device left by a descriptor closed without close() (close_range, dup2) stays allocated:
	 * another thread may still look at it. */
	__atomic_store_n(&nodes[s], node, __ATOMIC_RELEASE);
	return s;
}

/* -2 when the path isn't one of LinDeck's devices. */
static int openOurs(const char *path, int flags) {
	if (path && path[0] == '/' && path[1] == 'p') return lindeckSteamStatus(path, flags);
	if (!path || strncmp(path, "/dev/", 5) != 0) return -2;
	int e = evdevOpen(path, flags);
	if (e != -2) return e;
	e = drmOpen(path, flags);
	if (e != -2) return e;
	int n = nodeNumber(path + 5);
	if (n < 0) return -2;
	return openNode(n, flags);
}

/* The device opened as fd, while fd is still that connection. */
static Node *nodeOf(int fd) {
	if (fd < 0 || fd >= MAX_FDS) return NULL;
	Node *node = __atomic_load_n(&nodes[fd], __ATOMIC_ACQUIRE);
	struct stat st;
	if (!node || lindeckRealFstat(fd, &st) == -1 || st.st_ino != node->ino || st.st_dev != node->dev) return NULL;
	return node;
}

/* A hidraw device is a character device (libfido2 checks); so are LinDeck's display and input
 * devices. */
void lindeckAsDevice(int fd, struct stat *st) {
	drmAsDevice(fd, st);
	evdevAsDevice(fd, st);
	Node *node = nodeOf(fd);
	if (!node) return;
	st->st_mode = S_IFCHR | 0660;
	st->st_rdev = node->rdev;
}

/* proot resolves /proc/N/root to the root's path outside proot, which doesn't exist inside it, so
 * opening it fails with ENOENT; xdg-desktop-portal opens it to tell Flatpak apps from others, and
 * refuses requests without it. Every process under proot has the same root. */
static int procRoot(const char *path, int flags, int r) {
	if (r != -1 || errno != ENOENT || !path || strncmp(path, "/proc/", 6) != 0 ||
		(flags & (O_ACCMODE | O_CREAT)) != O_RDONLY)
		return r;
	const char *p = path + 6;
	if (strncmp(p, "self/", 5) == 0) {
		p += 4;
	} else {
		if (*p < '0' || *p > '9') return r;
		while (*p >= '0' && *p <= '9') p++;
	}
	if (strcmp(p, "/root") != 0 && strcmp(p, "/root/") != 0) return r;
	int fd = (int)syscall(SYS_openat, AT_FDCWD, "/", flags, 0);
	if (fd == -1) errno = ENOENT;
	return fd;
}

#define MODE_ARG(flags) \
	mode_t mode = 0; \
	if ((flags) & (O_CREAT | O_TMPFILE)) { \
		va_list ap; \
		va_start(ap, flags); \
		mode = va_arg(ap, mode_t); \
		va_end(ap); \
	}

EXPORT int open(const char *path, int flags, ...) {
	MODE_ARG(flags);
	int r = openOurs(path, flags);
	if (r != -2) return r;
	REAL(open, OpenFn);
	return procRoot(path, flags, real_open(path, flags, mode));
}

EXPORT int open64(const char *path, int flags, ...) {
	MODE_ARG(flags);
	int r = openOurs(path, flags);
	if (r != -2) return r;
	REAL(open64, OpenFn);
	return procRoot(path, flags, real_open64(path, flags, mode));
}

EXPORT int openat(int dirfd, const char *path, int flags, ...) {
	MODE_ARG(flags);
	int r = openOurs(path, flags);
	if (r != -2) return r;
	REAL(openat, OpenAtFn);
	return procRoot(path, flags, real_openat(dirfd, path, flags, mode));
}

EXPORT int openat64(int dirfd, const char *path, int flags, ...) {
	MODE_ARG(flags);
	int r = openOurs(path, flags);
	if (r != -2) return r;
	REAL(openat64, OpenAtFn);
	return procRoot(path, flags, real_openat64(dirfd, path, flags, mode));
}

EXPORT int __open_2(const char *path, int flags) {
	int r = openOurs(path, flags);
	if (r != -2) return r;
	REAL(__open_2, OpenCheckFn);
	return procRoot(path, flags, real___open_2(path, flags));
}

EXPORT int __open64_2(const char *path, int flags) {
	int r = openOurs(path, flags);
	if (r != -2) return r;
	REAL(__open64_2, OpenCheckFn);
	return procRoot(path, flags, real___open64_2(path, flags));
}

EXPORT int __openat_2(int dirfd, const char *path, int flags) {
	int r = openOurs(path, flags);
	if (r != -2) return r;
	REAL(__openat_2, OpenAtCheckFn);
	return procRoot(path, flags, real___openat_2(dirfd, path, flags));
}

EXPORT int __openat64_2(int dirfd, const char *path, int flags) {
	int r = openOurs(path, flags);
	if (r != -2) return r;
	REAL(__openat64_2, OpenAtCheckFn);
	return procRoot(path, flags, real___openat64_2(dirfd, path, flags));
}

static int ours(int fd) {
	return fd >= 0 && fd < MAX_FDS && __atomic_load_n(&nodes[fd], __ATOMIC_RELAXED);
}

EXPORT int close(int fd) {
	evdevClose(fd);
	drmClose(fd);
	if (ours(fd)) {
		Node *node = __atomic_exchange_n(&nodes[fd], NULL, __ATOMIC_ACQ_REL);
		if (node) {
			/* At most one is retired per descriptor; an older one is left allocated. */
			(void)__atomic_exchange_n(&retired[fd], node, __ATOMIC_ACQ_REL);
		}
	}
	REAL(close, CloseFn);
	return real_close(fd);
}

/* Duplicates of LinDeck's input devices are the same devices (linda-keyd makes its virtual
 * keyboard on a copy of the /dev/uinput descriptor). */
typedef int (*DupFn)(int);
typedef int (*Dup2Fn)(int, int);
typedef int (*Dup3Fn)(int, int, int);
typedef int (*FcntlFn)(int, int, ...);

EXPORT int dup(int fd) {
	static DupFn real;
	if (!real) real = (DupFn)dlsym(RTLD_NEXT, "dup");
	int r = real(fd);
	if (r >= 0) evdevDup(fd, r);
	return r;
}

EXPORT int dup2(int fd, int to) {
	static Dup2Fn real;
	if (!real) real = (Dup2Fn)dlsym(RTLD_NEXT, "dup2");
	int r = real(fd, to);
	if (r >= 0) evdevDup(fd, r);
	return r;
}

EXPORT int dup3(int fd, int to, int flags) {
	static Dup3Fn real;
	if (!real) real = (Dup3Fn)dlsym(RTLD_NEXT, "dup3");
	int r = real(fd, to, flags);
	if (r >= 0) evdevDup(fd, r);
	return r;
}

/* fcntl's third argument, when there is one, is an int or a pointer: passed on as a pointer-sized
 * value, as glibc's own wrapper takes it. */
EXPORT int fcntl(int fd, int cmd, ...) {
	static FcntlFn real;
	va_list ap;
	va_start(ap, cmd);
	void *argument = va_arg(ap, void *);
	va_end(ap);
	if (!real) real = (FcntlFn)dlsym(RTLD_NEXT, "fcntl");
	int r = real(fd, cmd, argument);
	if (r >= 0 && (cmd == F_DUPFD || cmd == F_DUPFD_CLOEXEC)) evdevDup(fd, r);
	return r;
}

EXPORT int fcntl64(int fd, int cmd, ...) __attribute__((alias("fcntl")));

/* After the key is disconnected or the session stops, as hidraw: reads fail with EIO and writes
 * with ENODEV, and a write raises no SIGPIPE. */
EXPORT ssize_t read(int fd, void *buffer, size_t size) {
	if (evdevHas(fd)) return evdevRead(fd, buffer, size);
	REAL(read, ReadFn);
	ssize_t r = real_read(fd, buffer, size);
	drmReadEvents(fd, buffer, r);
	if (r == 0 && size > 0 && ours(fd) && nodeOf(fd)) {
		errno = EIO;
		return -1;
	}
	return r;
}

EXPORT ssize_t __read_chk(int fd, void *buffer, size_t size, size_t bufferSize) {
	if (evdevHas(fd)) {
		if (size > bufferSize) abort();
		return evdevRead(fd, buffer, size);
	}
	REAL(__read_chk, ReadChkFn);
	ssize_t r = real___read_chk(fd, buffer, size, bufferSize);
	drmReadEvents(fd, buffer, r);
	if (r == 0 && size > 0 && ours(fd) && nodeOf(fd)) {
		errno = EIO;
		return -1;
	}
	return r;
}

EXPORT ssize_t write(int fd, const void *buffer, size_t size) {
	if (evdevHas(fd)) return evdevWrite(fd, buffer, size);
	if (ours(fd) && nodeOf(fd)) {
		ssize_t r = send(fd, buffer, size, MSG_NOSIGNAL);
		if (r == -1 && (errno == EPIPE || errno == ECONNRESET || errno == ENOTCONN)) errno = ENODEV;
		return r;
	}
	REAL(write, WriteFn);
	return real_write(fd, buffer, size);
}

/* libfido2 locks the device; sockets in the gVisor sandbox may not take locks. */
EXPORT int flock(int fd, int operation) {
	REAL(flock, FlockFn);
	int r = real_flock(fd, operation);
	if (r == -1 && ours(fd)) {
		int e = errno;
		if (nodeOf(fd)) return 0;
		errno = e;
	}
	return r;
}

/* glibc before 2.33 has inline fstat and fstat64 functions in its headers: these are named for the
 * linker only. */
EXPORT int hookFstat(int fd, struct stat *st) __asm__("fstat");
EXPORT int hookFstat64(int fd, struct stat64 *st) __asm__("fstat64");

EXPORT int hookFstat(int fd, struct stat *st) {
	REAL(fstat, FstatFn);
	if (!real_fstat) {
		errno = ENOSYS;
		return -1;
	}
	int r = real_fstat(fd, st);
	if (r == 0) lindeckAsDevice(fd, st);
	return r;
}

/* On arm64, struct stat64 is struct stat. */
EXPORT int hookFstat64(int fd, struct stat64 *st) {
	REAL(fstat64, FstatFn);
	if (!real_fstat64) {
		errno = ENOSYS;
		return -1;
	}
	int r = real_fstat64(fd, (struct stat *)st);
	if (r == 0) lindeckAsDevice(fd, (struct stat *)st);
	return r;
}

/* Programs built with glibc before 2.33. Since 2.33 these are compatibility symbols, which dlsym
 * doesn't return. */
#define REAL_COMPAT(name, type) \
	static type real_##name; \
	if (!real_##name) real_##name = (type)dlsym(RTLD_NEXT, #name); \
	if (!real_##name) real_##name = (type)dlvsym(RTLD_NEXT, #name, "GLIBC_2.17")

EXPORT int __fxstat(int version, int fd, struct stat *st) {
	REAL_COMPAT(__fxstat, FxstatFn);
	int r = real___fxstat(version, fd, st);
	if (r == 0) lindeckAsDevice(fd, st);
	return r;
}

EXPORT int __fxstat64(int version, int fd, struct stat64 *st) {
	REAL_COMPAT(__fxstat64, FxstatFn);
	int r = real___fxstat64(version, fd, (struct stat *)st);
	if (r == 0) lindeckAsDevice(fd, (struct stat *)st);
	return r;
}

static int copyString(void *argument, unsigned int size, const char *value) {
	size_t length = strlen(value) + 1;
	if (length > size) length = size;
	if (length) {
		memcpy(argument, value, length);
		((char *)argument)[length - 1] = 0;
	}
	return (int)length;
}

static int hidIoctl(int fd, Node *node, unsigned long request, void *argument) {
	unsigned int size = _IOC_SIZE(request);
	switch (_IOC_NR(request)) {
		case _IOC_NR(HIDIOCGRDESCSIZE):
			*(int *)argument = node->size;
			return 0;
		case _IOC_NR(HIDIOCGRDESC): {
			struct hidraw_report_descriptor *d = argument;
			if (d->size > HID_MAX_DESCRIPTOR_SIZE - 1) {
				errno = EINVAL;
				return -1;
			}
			memcpy(d->value, node->descriptor, d->size < (uint32_t)node->size ? d->size : (uint32_t)node->size);
			return 0;
		}
		case _IOC_NR(HIDIOCGRAWINFO): {
			struct hidraw_devinfo *i = argument;
			i->bustype = node->bus;
			i->vendor = (int16_t)node->vendor;
			i->product = (int16_t)node->product;
			return 0;
		}
		case 0x04: /* HIDIOCGRAWNAME(len) */
			return copyString(argument, size, node->name);
		case 0x05: /* HIDIOCGRAWPHYS(len) */
			return copyString(argument, size, node->phys);
		case 0x08: /* HIDIOCGRAWUNIQ(len) */
			return copyString(argument, size, node->uniq);
		case 0x0B: /* HIDIOCSOUTPUT(len): an output report, as written. */
			return (int)send(fd, argument, size, MSG_NOSIGNAL);
		default:
			/* Feature and input reports: LinDeck passes input and output reports only. */
			errno = EIO;
			return -1;
	}
}

EXPORT int ioctl(int fd, unsigned long request, ...) {
	va_list ap;
	va_start(ap, request);
	void *argument = va_arg(ap, void *);
	va_end(ap);
	if (_IOC_TYPE(request) == 'H') {
		Node *node = nodeOf(fd);
		if (node) return hidIoctl(fd, node, request, argument);
	} else if (_IOC_TYPE(request) == 'E' || _IOC_TYPE(request) == 'U') {
		int r = evdevIoctl(fd, request, argument);
		if (r != -2) return r;
	} else if (_IOC_TYPE(request) == 'd') {
		int r = drmIoctl(fd, request, argument);
		if (r != -2) return r;
	}
	REAL(ioctl, IoctlFn);
	int r = real_ioctl(fd, request, argument);
	/* DMA_BUF_IOCTL_SYNC on a buffer of LinDeck's display, a memfd: nothing to synchronize. */
	if (r == -1 && errno == ENOTTY && _IOC_TYPE(request) == 'b' && _IOC_NR(request) == 0) return 0;
	/* DMA_BUF_IOCTL_EXPORT_SYNC_FILE through the gVisor sandbox's device proxy gives the number of a
	 * descriptor outside the sandbox: unsupported, as on kernels without it (Mesa does without). */
	if (r == 0 && _IOC_TYPE(request) == 'b' && _IOC_NR(request) == 2 && argument) {
		int exported = ((int *)argument)[1];
		if (fcntl(exported, F_GETFD) == -1) {
			errno = ENOTTY;
			return -1;
		}
	}
	return r;
}

/* ---- libudev ---- */

static DlopenFn realDlopen(void) {
	static DlopenFn real;
	if (!real) real = (DlopenFn)dlsym(RTLD_NEXT, "dlopen");
	return real;
}

__attribute__((constructor)) static void resolveReals(void) {
#define RESOLVE_REAL(name, type) real_##name = (type)dlsym(RTLD_NEXT, #name);
	REALS(RESOLVE_REAL)
	resolveFstat();
	realDlopen();
}

/* libudev's own function: the next definition, or libudev's when a program loaded it with dlopen. */
static void *udevSymbol(const char *name) {
	void *p = dlsym(RTLD_NEXT, name);
	if (!p) {
		void *h = realDlopen()("libudev.so.1", RTLD_LAZY | RTLD_NOLOAD);
		if (h) {
			p = dlsym(h, name);
			dlclose(h);
		}
	}
	return p;
}

#define UREAL(name, ret, args) \
	static ret(*real) args; \
	if (!real) real = (ret(*) args)udevSymbol(#name)

#define ENTRY_MAGIC 0x4c44484944454e54ULL /* "LDHIDENT" */
#define DEVICE_MAGIC 0x4c44484944444556ULL /* "LDHIDDEV" */
#define MONITOR_MAGIC 0x4c444849444d4f4eULL /* "LDHIDMON" */

typedef struct Entry {
	uint64_t magic;
	char *name;
	char *value;
	struct Entry *next;
} Entry;

typedef struct Device {
	uint64_t magic;
	int refs;
	struct udev *udev;
	char *syspath;
	char *sysname;
	char *devnode;
	char *subsystem;
	char *devtype;
	char *driver;
	char *action;
	Entry *properties;
	Entry *attributes;
	struct Device *parent;
	int parentFound;
} Device;

typedef struct Monitor {
	uint64_t magic;
	int refs;
	struct udev *udev;
	struct udev_monitor *real;
	int epoll;
	int events;
	int filtered;
	int hidraw;
	int tagged;
	int receiving;
} Monitor;

/* An enumeration's conditions, for the devices of LinDeck's seat. */
#define SEAT_MATCHES 8
typedef struct {
	char subsystems[SEAT_MATCHES][32];
	char notSubsystems[SEAT_MATCHES][32];
	char sysnames[SEAT_MATCHES][64];
	char tags[SEAT_MATCHES][32];
	char properties[SEAT_MATCHES][2][64];
	int subsystemCount, notSubsystemCount, sysnameCount, tagCount, propertyCount;
	/* A condition that isn't checked for them (sysattr, parent): they aren't listed. */
	int other;
} SeatMatch;

/* The real enumeration, with what LinDeck adds to its list. */
typedef struct Enumeration {
	struct udev_enumerate *real;
	int refs;
	/* Matches a subsystem; matches hidraw; has a condition LinDeck's devices may not meet. */
	int filtered;
	int hidraw;
	int excluded;
	/* Matches the children of one of LinDeck's devices: libudev's list is not used. */
	int empty;
	/* LinDeck's devices at the last scan, those added by syspath, and libudev's list followed by
	 * copies of them. */
	Entry *ours;
	Entry *added;
	Entry *combined;
	SeatMatch seat;
	struct Enumeration *next;
} Enumeration;

static Enumeration *enumerations;

/* Real libudev objects begin with a pointer, which never has these values (bits 48-55 set). */
static int is(const void *p, uint64_t magic) {
	return p && *(const uint64_t *)p == magic;
}

static Entry *addEntry(Entry **list, const char *name, const char *value) {
	Entry *e = calloc(1, sizeof(*e));
	if (!e) return NULL;
	e->magic = ENTRY_MAGIC;
	e->name = strdup(name ? name : "");
	e->value = value ? strdup(value) : NULL;
	while (*list) list = &(*list)->next;
	*list = e;
	return e;
}

static void freeEntries(Entry *e) {
	while (e) {
		Entry *next = e->next;
		e->magic = 0;
		free(e->name);
		free(e->value);
		free(e);
		e = next;
	}
}

static Entry *findEntry(Entry *e, const char *name) {
	for (; e && name; e = e->next) {
		if (strcmp(e->name, name) == 0) return e;
	}
	return NULL;
}

static const char *devicesRoot(char *buffer, size_t size) {
	snprintf(buffer, size, "%s/devices/", hidDir());
	return buffer;
}

static int ourSyspath(const char *syspath) {
	char root[PATH_MAX];
	devicesRoot(root, sizeof(root));
	return syspath && strncmp(syspath, root, strlen(root)) == 0 && !strstr(syspath, "/../");
}

static void setProperty(Device *d, const char *name, const char *value) {
	Entry *e = findEntry(d->properties, name);
	if (e) {
		free(e->value);
		e->value = strdup(value);
	} else {
		addEntry(&d->properties, name, value);
	}
}

/* A device from its folder; for a removal (action "remove"), from its path alone. */
static Device *deviceAt(struct udev *udev, const char *syspath, const char *action) {
	char path[PATH_MAX + 16], uevent[8192];
	snprintf(path, sizeof(path), "%s/uevent", syspath);
	int found = readFile(path, uevent, sizeof(uevent)) >= 0;
	if (!found && !(action && strcmp(action, "remove") == 0)) {
		errno = ENODEV;
		return NULL;
	}
	Device *d = calloc(1, sizeof(*d));
	if (!d) return NULL;
	d->magic = DEVICE_MAGIC;
	d->refs = 1;
	d->udev = udev;
	d->syspath = strdup(syspath);
	const char *base = strrchr(syspath, '/');
	d->sysname = strdup(base ? base + 1 : syspath);
	if (found) {
		for (char *line = uevent; *line;) {
			char *end = strchr(line, '\n');
			if (end) *end = 0;
			char *eq = strchr(line, '=');
			if (eq && eq != line) {
				*eq = 0;
				addEntry(&d->properties, line, eq + 1);
			}
			if (!end) break;
			line = end + 1;
		}
	} else {
		/* A hidraw device that is gone. */
		addEntry(&d->properties, "SUBSYSTEM", "hidraw");
		addEntry(&d->properties, "DEVNAME", d->sysname);
	}
	char devpath[PATH_MAX];
	snprintf(devpath, sizeof(devpath), "/devices/lindeck/%s", syspath + strlen(hidDir()) + strlen("/devices/"));
	setProperty(d, "DEVPATH", devpath);
	Entry *e;
	if ((e = findEntry(d->properties, "DEVNAME")) && e->value[0]) {
		if (e->value[0] != '/') {
			char node[PATH_MAX];
			snprintf(node, sizeof(node), "/dev/%s", e->value);
			free(e->value);
			e->value = strdup(node);
		}
		d->devnode = strdup(e->value);
	}
	if ((e = findEntry(d->properties, "SUBSYSTEM"))) d->subsystem = strdup(e->value);
	if ((e = findEntry(d->properties, "DEVTYPE"))) d->devtype = strdup(e->value);
	if ((e = findEntry(d->properties, "DRIVER"))) d->driver = strdup(e->value);
	if (action) {
		d->action = strdup(action);
		setProperty(d, "ACTION", action);
	}
	return d;
}

static void freeDevice(Device *d) {
	if (d->parent && --d->parent->refs <= 0) freeDevice(d->parent);
	freeEntries(d->properties);
	freeEntries(d->attributes);
	free(d->syspath);
	free(d->sysname);
	free(d->devnode);
	free(d->subsystem);
	free(d->devtype);
	free(d->driver);
	free(d->action);
	d->magic = 0;
	free(d);
}

/* The nearest folder above with a uevent file, inside the tree. */
static Device *parentOf(Device *d) {
	if (d->parentFound) return d->parent;
	d->parentFound = 1;
	char root[PATH_MAX], path[PATH_MAX], file[PATH_MAX + 16];
	devicesRoot(root, sizeof(root));
	snprintf(path, sizeof(path), "%s", d->syspath);
	for (;;) {
		char *slash = strrchr(path, '/');
		if (!slash) break;
		*slash = 0;
		if (strlen(path) + 1 <= strlen(root)) break;
		snprintf(file, sizeof(file), "%s/uevent", path);
		if (exists(file)) {
			d->parent = deviceAt(d->udev, path, NULL);
			break;
		}
	}
	return d->parent;
}

static Device *deviceOfNode(struct udev *udev, int n) {
	char folder[PATH_MAX];
	if (nodeFolder(n, folder, sizeof(folder)) != 0) {
		errno = ENODEV;
		return NULL;
	}
	return deviceAt(udev, folder, NULL);
}

EXPORT struct udev_device *udev_device_new_from_syspath(struct udev *udev, const char *syspath) {
	if (ourSyspath(syspath)) return (struct udev_device *)deviceAt(udev, syspath, NULL);
	UREAL(udev_device_new_from_syspath, struct udev_device *, (struct udev *, const char *));
	return real ? real(udev, syspath) : NULL;
}

EXPORT struct udev_device *udev_device_new_from_subsystem_sysname(struct udev *udev, const char *subsystem,
	const char *sysname) {
	int n = subsystem && strcmp(subsystem, "hidraw") == 0 ? nodeNumber(sysname) : -1;
	if (n >= 0) return (struct udev_device *)deviceOfNode(udev, n);
	UREAL(udev_device_new_from_subsystem_sysname, struct udev_device *, (struct udev *, const char *, const char *));
	return real ? real(udev, subsystem, sysname) : NULL;
}

EXPORT struct udev_device *udev_device_ref(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) {
		((Device *)device)->refs++;
		return device;
	}
	UREAL(udev_device_ref, struct udev_device *, (struct udev_device *));
	return real ? real(device) : NULL;
}

EXPORT struct udev_device *udev_device_unref(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) {
		Device *d = (Device *)device;
		if (--d->refs <= 0) freeDevice(d);
		return NULL;
	}
	UREAL(udev_device_unref, struct udev_device *, (struct udev_device *));
	return real ? real(device) : NULL;
}

EXPORT struct udev *udev_device_get_udev(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) return ((Device *)device)->udev;
	UREAL(udev_device_get_udev, struct udev *, (struct udev_device *));
	return real ? real(device) : NULL;
}

EXPORT struct udev_device *udev_device_get_parent(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) return (struct udev_device *)parentOf((Device *)device);
	UREAL(udev_device_get_parent, struct udev_device *, (struct udev_device *));
	return real ? real(device) : NULL;
}

EXPORT struct udev_device *udev_device_get_parent_with_subsystem_devtype(struct udev_device *device,
	const char *subsystem, const char *devtype) {
	if (is(device, DEVICE_MAGIC)) {
		for (Device *p = parentOf((Device *)device); p; p = parentOf(p)) {
			if (subsystem && (!p->subsystem || strcmp(p->subsystem, subsystem) != 0)) continue;
			if (devtype && (!p->devtype || strcmp(p->devtype, devtype) != 0)) continue;
			return (struct udev_device *)p;
		}
		errno = ENOENT;
		return NULL;
	}
	UREAL(udev_device_get_parent_with_subsystem_devtype, struct udev_device *,
		(struct udev_device *, const char *, const char *));
	return real ? real(device, subsystem, devtype) : NULL;
}

#define DEVICE_STRING(function, expression) \
	EXPORT const char *function(struct udev_device *device) { \
		if (is(device, DEVICE_MAGIC)) { \
			Device *d = (Device *)device; \
			return expression; \
		} \
		UREAL(function, const char *, (struct udev_device *)); \
		return real ? real(device) : NULL; \
	}

DEVICE_STRING(udev_device_get_devpath, findEntry(d->properties, "DEVPATH")->value)
DEVICE_STRING(udev_device_get_subsystem, d->subsystem)
DEVICE_STRING(udev_device_get_devtype, d->devtype)
DEVICE_STRING(udev_device_get_syspath, d->syspath)
DEVICE_STRING(udev_device_get_sysname, d->sysname)
DEVICE_STRING(udev_device_get_devnode, d->devnode)
DEVICE_STRING(udev_device_get_driver, d->driver)
DEVICE_STRING(udev_device_get_action, d->action)

EXPORT const char *udev_device_get_sysnum(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) {
		const char *s = ((Device *)device)->sysname, *end = s + strlen(s), *p = end;
		while (p > s && p[-1] >= '0' && p[-1] <= '9') p--;
		return p < end ? p : NULL;
	}
	UREAL(udev_device_get_sysnum, const char *, (struct udev_device *));
	return real ? real(device) : NULL;
}

EXPORT int udev_device_get_is_initialized(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) return 1;
	UREAL(udev_device_get_is_initialized, int, (struct udev_device *));
	return real ? real(device) : 0;
}

#define DEVICE_LIST(function, expression) \
	EXPORT struct udev_list_entry *function(struct udev_device *device) { \
		if (is(device, DEVICE_MAGIC)) { \
			Device *d = (Device *)device; \
			(void)d; \
			return (struct udev_list_entry *)(expression); \
		} \
		UREAL(function, struct udev_list_entry *, (struct udev_device *)); \
		return real ? real(device) : NULL; \
	}

DEVICE_LIST(udev_device_get_devlinks_list_entry, NULL)
DEVICE_LIST(udev_device_get_properties_list_entry, d->properties)
DEVICE_LIST(udev_device_get_tags_list_entry, NULL)
DEVICE_LIST(udev_device_get_current_tags_list_entry, NULL)
DEVICE_LIST(udev_device_get_sysattr_list_entry, NULL)

EXPORT const char *udev_device_get_property_value(struct udev_device *device, const char *key) {
	if (is(device, DEVICE_MAGIC)) {
		Entry *e = findEntry(((Device *)device)->properties, key);
		return e ? e->value : NULL;
	}
	UREAL(udev_device_get_property_value, const char *, (struct udev_device *, const char *));
	return real ? real(device, key) : NULL;
}

EXPORT dev_t udev_device_get_devnum(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) {
		Device *d = (Device *)device;
		Entry *major = findEntry(d->properties, "MAJOR"), *minor = findEntry(d->properties, "MINOR");
		return major && minor ? makedev(decimalValue(major->value), decimalValue(minor->value)) : makedev(0, 0);
	}
	UREAL(udev_device_get_devnum, dev_t, (struct udev_device *));
	return real ? real(device) : makedev(0, 0);
}

EXPORT unsigned long long udev_device_get_seqnum(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) return 0;
	UREAL(udev_device_get_seqnum, unsigned long long, (struct udev_device *));
	return real ? real(device) : 0;
}

EXPORT unsigned long long udev_device_get_usec_since_initialized(struct udev_device *device) {
	if (is(device, DEVICE_MAGIC)) return 0;
	UREAL(udev_device_get_usec_since_initialized, unsigned long long, (struct udev_device *));
	return real ? real(device) : 0;
}

/* Attributes are the files in the device's folder. */
EXPORT const char *udev_device_get_sysattr_value(struct udev_device *device, const char *name) {
	if (is(device, DEVICE_MAGIC)) {
		Device *d = (Device *)device;
		if (!name || strstr(name, "..")) return NULL;
		Entry *e = findEntry(d->attributes, name);
		if (e) return e->value;
		char path[PATH_MAX * 2], value[4096];
		snprintf(path, sizeof(path), "%s/%s", d->syspath, name);
		ssize_t n = readFile(path, value, sizeof(value));
		if (n < 0) return NULL;
		while (n > 0 && value[n - 1] == '\n') value[--n] = 0;
		e = addEntry(&d->attributes, name, value);
		return e ? e->value : NULL;
	}
	UREAL(udev_device_get_sysattr_value, const char *, (struct udev_device *, const char *));
	return real ? real(device, name) : NULL;
}

EXPORT int udev_device_set_sysattr_value(struct udev_device *device, const char *name, const char *value) {
	if (is(device, DEVICE_MAGIC)) return -EACCES;
	UREAL(udev_device_set_sysattr_value, int, (struct udev_device *, const char *, const char *));
	return real ? real(device, name, value) : -ENOSYS;
}

EXPORT int udev_device_has_tag(struct udev_device *device, const char *tag) {
	if (is(device, DEVICE_MAGIC)) return 0;
	UREAL(udev_device_has_tag, int, (struct udev_device *, const char *));
	return real ? real(device, tag) : 0;
}

EXPORT int udev_device_has_current_tag(struct udev_device *device, const char *tag) {
	if (is(device, DEVICE_MAGIC)) return 0;
	UREAL(udev_device_has_current_tag, int, (struct udev_device *, const char *));
	return real ? real(device, tag) : 0;
}

EXPORT struct udev_list_entry *udev_list_entry_get_next(struct udev_list_entry *entry) {
	if (is(entry, ENTRY_MAGIC)) return (struct udev_list_entry *)((Entry *)entry)->next;
	UREAL(udev_list_entry_get_next, struct udev_list_entry *, (struct udev_list_entry *));
	return real ? real(entry) : NULL;
}

EXPORT struct udev_list_entry *udev_list_entry_get_by_name(struct udev_list_entry *entry, const char *name) {
	if (is(entry, ENTRY_MAGIC)) return (struct udev_list_entry *)findEntry((Entry *)entry, name);
	UREAL(udev_list_entry_get_by_name, struct udev_list_entry *, (struct udev_list_entry *, const char *));
	return real ? real(entry, name) : NULL;
}

EXPORT const char *udev_list_entry_get_name(struct udev_list_entry *entry) {
	if (is(entry, ENTRY_MAGIC)) return ((Entry *)entry)->name;
	UREAL(udev_list_entry_get_name, const char *, (struct udev_list_entry *));
	return real ? real(entry) : NULL;
}

EXPORT const char *udev_list_entry_get_value(struct udev_list_entry *entry) {
	if (is(entry, ENTRY_MAGIC)) return ((Entry *)entry)->value;
	UREAL(udev_list_entry_get_value, const char *, (struct udev_list_entry *));
	return real ? real(entry) : NULL;
}

/* Enumerations stay libudev's; LinDeck's devices are added to the list of one that matches the
 * hidraw subsystem or no subsystem (Chromium lists every device), and no other condition that they
 * could fail. */

static Enumeration *enumerationOf(struct udev_enumerate *e) {
	for (Enumeration *m = enumerations; m; m = m->next) {
		if (m->real == e) return m;
	}
	return NULL;
}

EXPORT struct udev_enumerate *udev_enumerate_new(struct udev *udev) {
	UREAL(udev_enumerate_new, struct udev_enumerate *, (struct udev *));
	struct udev_enumerate *e = real ? real(udev) : NULL;
	if (!e) return NULL;
	Enumeration *m = calloc(1, sizeof(*m));
	if (m) {
		m->real = e;
		m->refs = 1;
		pthread_mutex_lock(&lock);
		m->next = enumerations;
		enumerations = m;
		pthread_mutex_unlock(&lock);
	}
	return e;
}

EXPORT struct udev_enumerate *udev_enumerate_ref(struct udev_enumerate *e) {
	pthread_mutex_lock(&lock);
	Enumeration *m = enumerationOf(e);
	if (m) m->refs++;
	pthread_mutex_unlock(&lock);
	UREAL(udev_enumerate_ref, struct udev_enumerate *, (struct udev_enumerate *));
	return real ? real(e) : e;
}

EXPORT struct udev_enumerate *udev_enumerate_unref(struct udev_enumerate *e) {
	pthread_mutex_lock(&lock);
	for (Enumeration **p = &enumerations; *p; p = &(*p)->next) {
		Enumeration *m = *p;
		if (m->real != e) continue;
		if (--m->refs <= 0) {
			*p = m->next;
			freeEntries(m->ours);
			freeEntries(m->added);
			freeEntries(m->combined);
			free(m);
		}
		break;
	}
	pthread_mutex_unlock(&lock);
	UREAL(udev_enumerate_unref, struct udev_enumerate *, (struct udev_enumerate *));
	return real ? real(e) : NULL;
}

static void markEnumeration(struct udev_enumerate *e, int filtered, int hidraw, int excluded) {
	pthread_mutex_lock(&lock);
	Enumeration *m = enumerationOf(e);
	if (m) {
		m->filtered |= filtered;
		m->hidraw |= hidraw;
		m->excluded |= excluded;
	}
	pthread_mutex_unlock(&lock);
}

/* Adds value to one of an enumeration's seat conditions; value NULL marks a condition not checked. */
static void seatCondition(struct udev_enumerate *e, int which, const char *value, const char *value2) {
	pthread_mutex_lock(&lock);
	Enumeration *m = enumerationOf(e);
	if (m) {
		SeatMatch *s = &m->seat;
		char(*list)[32] = NULL;
		int *count = NULL;
		if (!value) {
			s->other = 1;
		} else if (which == 0) {
			list = s->subsystems;
			count = &s->subsystemCount;
		} else if (which == 1) {
			list = s->notSubsystems;
			count = &s->notSubsystemCount;
		} else if (which == 2 && s->sysnameCount < SEAT_MATCHES) {
			snprintf(s->sysnames[s->sysnameCount++], sizeof(s->sysnames[0]), "%s", value);
		} else if (which == 3) {
			list = s->tags;
			count = &s->tagCount;
		} else if (which == 4 && s->propertyCount < SEAT_MATCHES) {
			snprintf(s->properties[s->propertyCount][0], sizeof(s->properties[0][0]), "%s", value);
			snprintf(s->properties[s->propertyCount++][1], sizeof(s->properties[0][1]), "%s", value2 ? value2 : "");
		} else {
			s->other = 1;
		}
		if (list && *count < SEAT_MATCHES) snprintf(list[(*count)++], 32, "%s", value);
		else if (list) s->other = 1;
	}
	pthread_mutex_unlock(&lock);
}

EXPORT int udev_enumerate_add_match_subsystem(struct udev_enumerate *e, const char *subsystem) {
	markEnumeration(e, 1, subsystem && strcmp(subsystem, "hidraw") == 0, 0);
	if (subsystem) seatCondition(e, 0, subsystem, NULL);
	UREAL(udev_enumerate_add_match_subsystem, int, (struct udev_enumerate *, const char *));
	return real ? real(e, subsystem) : -ENOSYS;
}

EXPORT int udev_enumerate_add_nomatch_subsystem(struct udev_enumerate *e, const char *subsystem) {
	markEnumeration(e, 0, 0, subsystem && strcmp(subsystem, "hidraw") == 0);
	if (subsystem) seatCondition(e, 1, subsystem, NULL);
	UREAL(udev_enumerate_add_nomatch_subsystem, int, (struct udev_enumerate *, const char *));
	return real ? real(e, subsystem) : -ENOSYS;
}

#define ENUMERATE_EXCLUDES(function, seat) \
	EXPORT int function(struct udev_enumerate *e, const char *a, const char *b) { \
		markEnumeration(e, 0, 0, 1); \
		seatCondition(e, seat, seat == 4 ? a : NULL, b); \
		UREAL(function, int, (struct udev_enumerate *, const char *, const char *)); \
		return real ? real(e, a, b) : -ENOSYS; \
	}

ENUMERATE_EXCLUDES(udev_enumerate_add_match_sysattr, -1)
ENUMERATE_EXCLUDES(udev_enumerate_add_nomatch_sysattr, -1)
ENUMERATE_EXCLUDES(udev_enumerate_add_match_property, 4)

EXPORT int udev_enumerate_add_match_sysname(struct udev_enumerate *e, const char *sysname) {
	markEnumeration(e, 0, 0, 1);
	seatCondition(e, 2, sysname, NULL);
	UREAL(udev_enumerate_add_match_sysname, int, (struct udev_enumerate *, const char *));
	return real ? real(e, sysname) : -ENOSYS;
}

EXPORT int udev_enumerate_add_match_tag(struct udev_enumerate *e, const char *tag) {
	markEnumeration(e, 0, 0, 1);
	seatCondition(e, 3, tag, NULL);
	UREAL(udev_enumerate_add_match_tag, int, (struct udev_enumerate *, const char *));
	return real ? real(e, tag) : -ENOSYS;
}

EXPORT int udev_enumerate_add_match_parent(struct udev_enumerate *e, struct udev_device *parent) {
	markEnumeration(e, 0, 0, 1);
	seatCondition(e, -1, NULL, NULL);
	if (is(parent, DEVICE_MAGIC)) {
		/* libudev doesn't know the device; its hidraw device is listed by syspath, if wanted. */
		pthread_mutex_lock(&lock);
		Enumeration *m = enumerationOf(e);
		if (m) m->empty = 1;
		pthread_mutex_unlock(&lock);
		return 0;
	}
	UREAL(udev_enumerate_add_match_parent, int, (struct udev_enumerate *, struct udev_device *));
	return real ? real(e, parent) : -ENOSYS;
}

EXPORT int udev_enumerate_add_syspath(struct udev_enumerate *e, const char *syspath) {
	markEnumeration(e, 0, 0, 1);
	if (ourSyspath(syspath)) {
		char path[PATH_MAX + 16];
		snprintf(path, sizeof(path), "%s/uevent", syspath);
		if (!exists(path)) return -ENODEV;
		pthread_mutex_lock(&lock);
		Enumeration *m = enumerationOf(e);
		if (m && !findEntry(m->added, syspath)) addEntry(&m->added, syspath, NULL);
		if (m) {
			freeEntries(m->combined);
			m->combined = NULL;
		}
		pthread_mutex_unlock(&lock);
		return 0;
	}
	UREAL(udev_enumerate_add_syspath, int, (struct udev_enumerate *, const char *));
	return real ? real(e, syspath) : -ENOSYS;
}

EXPORT int udev_enumerate_scan_subsystems(struct udev_enumerate *e) {
	markEnumeration(e, 0, 0, 1);
	seatCondition(e, -1, NULL, NULL);
	UREAL(udev_enumerate_scan_subsystems, int, (struct udev_enumerate *));
	return real ? real(e) : -ENOSYS;
}

/* The syspaths of LinDeck's hidraw devices, in order. */
static void addNodes(Entry **list) {
	char path[PATH_MAX], folder[PATH_MAX];
	snprintf(path, sizeof(path), "%s/class", hidDir());
	DIR *dir = opendir(path);
	if (!dir) return;
	int numbers[64], count = 0;
	struct dirent *d;
	while ((d = readdir(dir)) && count < 64) {
		int n = nodeNumber(d->d_name);
		if (n >= 0) numbers[count++] = n;
	}
	closedir(dir);
	for (int i = 1; i < count; i++) {
		for (int j = i; j > 0 && numbers[j - 1] > numbers[j]; j--) {
			int t = numbers[j];
			numbers[j] = numbers[j - 1];
			numbers[j - 1] = t;
		}
	}
	for (int i = 0; i < count; i++) {
		snprintf(path, sizeof(path), "%s/hidraw%d.sock", hidDir(), numbers[i]);
		if (exists(path) && nodeFolder(numbers[i], folder, sizeof(folder)) == 0) addEntry(list, folder, NULL);
	}
}

/*
 * LinDeck's seat (VirtualSeat.java): the display (lindeck-drm.c) and the input devices of Wayland
 * sessions (lindeck-evdev.c) have sysfs folders in /sys/devices/lindeck and udev data in /run/udev,
 * from which libudev makes their devices. Android doesn't let /sys/class and /sys/bus be listed, so
 * enumerations list them here: those whose subsystem, name, tags and properties match.
 */
#define SEAT_SYSFS "/sys/devices/lindeck"

static int listed(const char (*list)[32], int count, const char *value) {
	for (int i = 0; i < count; i++) {
		if (strcmp(list[i], value) == 0) return 1;
	}
	return 0;
}

/* The udev data of the device in folder: E: and G: lines. */
static int seatData(const char *folder, char *data, size_t size) {
	char path[PATH_MAX], dev[32];
	snprintf(path, sizeof(path), "%s/dev", folder);
	ssize_t n = readFile(path, dev, sizeof(dev));
	if (n <= 0) return -1;
	dev[strcspn(dev, "\n")] = 0;
	snprintf(path, sizeof(path), "/run/udev/data/c%s", dev);
	return readFile(path, data, size) < 0 ? -1 : 0;
}

static int seatMatches(const SeatMatch *s, const char *folder, const char *subsystem, const char *sysname) {
	if (s->subsystemCount && !listed(s->subsystems, s->subsystemCount, subsystem)) return 0;
	if (listed(s->notSubsystems, s->notSubsystemCount, subsystem)) return 0;
	if (s->sysnameCount) {
		int any = 0;
		for (int i = 0; i < s->sysnameCount && !any; i++) any = fnmatch(s->sysnames[i], sysname, 0) == 0;
		if (!any) return 0;
	}
	if (!s->tagCount && !s->propertyCount) return 1;
	char data[4096], line[160];
	if (seatData(folder, data, sizeof(data)) != 0) return 0;
	for (int i = 0; i < s->tagCount; i++) {
		snprintf(line, sizeof(line), "\nG:%s\n", s->tags[i]);
		char start[160];
		snprintf(start, sizeof(start), "G:%s\n", s->tags[i]);
		if (!strstr(data, line) && strncmp(data, start, strlen(start)) != 0) return 0;
	}
	if (s->propertyCount) {
		int any = 0;
		for (int i = 0; i < s->propertyCount && !any; i++) {
			snprintf(line, sizeof(line), "E:%s=", s->properties[i][0]);
			for (char *p = strstr(data, line); p && !any; p = strstr(p + 1, line)) {
				if (p != data && p[-1] != '\n') continue;
				char value[96];
				const char *v = p + strlen(line);
				snprintf(value, sizeof(value), "%.*s", (int)strcspn(v, "\n"), v);
				any = fnmatch(s->properties[i][1], value, 0) == 0;
			}
		}
		if (!any) return 0;
	}
	return 1;
}

static void addSeatDevice(Entry **list, const SeatMatch *s, const char *folder, const char *subsystem) {
	char path[PATH_MAX];
	snprintf(path, sizeof(path), "%s/uevent", folder);
	const char *sysname = strrchr(folder, '/') + 1;
	if (exists(path) && seatMatches(s, folder, subsystem, sysname)) addEntry(list, folder, NULL);
}

/* The input devices in folder (inputN, with eventN in it), in order. */
static void addSeatInputs(Entry **list, const SeatMatch *s, const char *base) {
	DIR *dir = opendir(base);
	if (!dir) return;
	int numbers[32], count = 0;
	struct dirent *d;
	while ((d = readdir(dir)) && count < 32) {
		if (strncmp(d->d_name, "input", 5) == 0 && d->d_name[5]) numbers[count++] = atoi(d->d_name + 5);
	}
	closedir(dir);
	for (int i = 1; i < count; i++) {
		for (int j = i; j > 0 && numbers[j - 1] > numbers[j]; j--) {
			int t = numbers[j];
			numbers[j] = numbers[j - 1];
			numbers[j - 1] = t;
		}
	}
	char folder[PATH_MAX];
	for (int i = 0; i < count; i++) {
		snprintf(folder, sizeof(folder), "%s/input%d", base, numbers[i]);
		addSeatDevice(list, s, folder, "input");
		snprintf(folder, sizeof(folder), "%s/input%d/event%d", base, numbers[i], numbers[i]);
		addSeatDevice(list, s, folder, "input");
	}
}

/* The seat's devices in s, in order: the display's card0 and render node, then input devices and their event
 * devices, LinDeck's, then the virtual keyboard of LINDA's key helper, which is where uinput's
 * devices are. */
static void addSeat(Entry **list, const SeatMatch *s) {
	if (s->other) return;
	addSeatDevice(list, s, SEAT_SYSFS "/display/drm/card0", "drm");
	addSeatDevice(list, s, SEAT_SYSFS "/display/drm/renderD128", "drm");
	addSeatInputs(list, s, SEAT_SYSFS "/input");
	addSeatInputs(list, s, "/sys/devices/virtual/input");
}

EXPORT int udev_enumerate_scan_devices(struct udev_enumerate *e) {
	UREAL(udev_enumerate_scan_devices, int, (struct udev_enumerate *));
	int r = real ? real(e) : -ENOSYS;
	Entry *list = NULL, *old = NULL, *oldCombined = NULL;
	SeatMatch seat;
	pthread_mutex_lock(&lock);
	Enumeration *m = enumerationOf(e);
	int wanted = m && (m->hidraw || !m->filtered) && !m->excluded;
	if (m) seat = m->seat;
	pthread_mutex_unlock(&lock);
	if (wanted) addNodes(&list);
	if (m) addSeat(&list, &seat);
	if (list) wanted = 1;
	pthread_mutex_lock(&lock);
	m = enumerationOf(e);
	if (m) {
		old = m->ours;
		oldCombined = m->combined;
		m->ours = list;
		m->combined = NULL;
		list = NULL;
	}
	pthread_mutex_unlock(&lock);
	freeEntries(old);
	freeEntries(oldCombined);
	freeEntries(list);
	/* Under proot libudev fails on Android's /sys, where it may not read every folder. */
	return wanted ? 0 : r;
}

/* libudev's list (unless the enumeration matches the children of one of LinDeck's devices),
 * followed by LinDeck's devices; libudev's own list while there are none. */
EXPORT struct udev_list_entry *udev_enumerate_get_list_entry(struct udev_enumerate *e) {
	UREAL(udev_enumerate_get_list_entry, struct udev_list_entry *, (struct udev_enumerate *));
	struct udev_list_entry *first = real ? real(e) : NULL;
	pthread_mutex_lock(&lock);
	Enumeration *m = enumerationOf(e);
	int empty = m && m->empty, any = m && (m->ours || m->added);
	Entry *combined = m ? m->combined : NULL;
	Entry *ours = NULL;
	if (any) {
		for (Entry *x = m->ours; x; x = x->next) addEntry(&ours, x->name, x->value);
		for (Entry *x = m->added; x; x = x->next) addEntry(&ours, x->name, x->value);
	}
	pthread_mutex_unlock(&lock);
	if (combined || !any) {
		freeEntries(ours);
		if (combined) return (struct udev_list_entry *)combined;
		return empty ? NULL : first;
	}
	Entry *list = NULL;
	if (!empty) {
		for (struct udev_list_entry *x = first; x; x = udev_list_entry_get_next(x)) {
			addEntry(&list, udev_list_entry_get_name(x), udev_list_entry_get_value(x));
		}
	}
	/* LinDeck's devices that libudev listed too (by their tag) are listed once. */
	Entry **tail = &list;
	while (*tail) tail = &(*tail)->next;
	while (ours) {
		Entry *next = ours->next;
		ours->next = NULL;
		if (findEntry(list, ours->name)) {
			freeEntries(ours);
		} else {
			*tail = ours;
			tail = &ours->next;
		}
		ours = next;
	}
	pthread_mutex_lock(&lock);
	m = enumerationOf(e);
	if (m && !m->combined) {
		m->combined = list;
		list = NULL;
	}
	combined = m ? m->combined : NULL;
	pthread_mutex_unlock(&lock);
	freeEntries(list);
	return (struct udev_list_entry *)combined;
}

/* Monitors: LinDeck's object, with libudev's monitor (if it could make one) and events.sock. */

static int monitorWants(Monitor *m) {
	return !m->tagged && (m->hidraw || !m->filtered);
}

EXPORT struct udev_monitor *udev_monitor_new_from_netlink(struct udev *udev, const char *name) {
	UREAL(udev_monitor_new_from_netlink, struct udev_monitor *, (struct udev *, const char *));
	struct udev_monitor *r = real ? real(udev, name) : NULL;
	Monitor *m = calloc(1, sizeof(*m));
	if (!m) return r;
	m->epoll = epoll_create1(EPOLL_CLOEXEC);
	if (m->epoll == -1) {
		free(m);
		return r;
	}
	m->magic = MONITOR_MAGIC;
	m->refs = 1;
	m->udev = udev;
	m->real = r;
	m->events = -1;
	if (r) {
		UREAL(udev_monitor_get_fd, int, (struct udev_monitor *));
		int fd = real ? real(r) : -1;
		struct epoll_event ev = {.events = EPOLLIN, .data.fd = fd};
		if (fd >= 0) epoll_ctl(m->epoll, EPOLL_CTL_ADD, fd, &ev);
	}
	return (struct udev_monitor *)m;
}

EXPORT struct udev_monitor *udev_monitor_ref(struct udev_monitor *monitor) {
	if (is(monitor, MONITOR_MAGIC)) {
		((Monitor *)monitor)->refs++;
		return monitor;
	}
	UREAL(udev_monitor_ref, struct udev_monitor *, (struct udev_monitor *));
	return real ? real(monitor) : NULL;
}

EXPORT struct udev_monitor *udev_monitor_unref(struct udev_monitor *monitor) {
	UREAL(udev_monitor_unref, struct udev_monitor *, (struct udev_monitor *));
	if (is(monitor, MONITOR_MAGIC)) {
		Monitor *m = (Monitor *)monitor;
		if (--m->refs > 0) return NULL;
		if (m->real && real) real(m->real);
		if (m->events >= 0) close(m->events);
		close(m->epoll);
		m->magic = 0;
		free(m);
		return NULL;
	}
	return real ? real(monitor) : NULL;
}

EXPORT struct udev *udev_monitor_get_udev(struct udev_monitor *monitor) {
	if (is(monitor, MONITOR_MAGIC)) return ((Monitor *)monitor)->udev;
	UREAL(udev_monitor_get_udev, struct udev *, (struct udev_monitor *));
	return real ? real(monitor) : NULL;
}

static void disconnectEvents(Monitor *m) {
	if (m->events < 0) return;
	epoll_ctl(m->epoll, EPOLL_CTL_DEL, m->events, NULL);
	close(m->events);
	m->events = -1;
}

/* Connected to events.sock while the monitor receives and its filters allow hidraw devices, so that
 * monitors of other devices (input, block, usb) aren't woken by LinDeck's. */
static void connectEvents(Monitor *m) {
	if (!m->receiving || !monitorWants(m)) {
		disconnectEvents(m);
		return;
	}
	if (m->events >= 0) return;
	struct sockaddr_un address = {.sun_family = AF_UNIX};
	int len = snprintf(address.sun_path, sizeof(address.sun_path), "%s/events.sock", hidDir());
	if (len < 0 || (size_t)len >= sizeof(address.sun_path)) return;
	int s = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
	if (s == -1) return;
	if (connect(s, (struct sockaddr *)&address, sizeof(address)) == -1 && errno != EINPROGRESS) {
		close(s);
		return;
	}
	struct epoll_event ev = {.events = EPOLLIN, .data.fd = s};
	if (epoll_ctl(m->epoll, EPOLL_CTL_ADD, s, &ev) == -1) {
		close(s);
		return;
	}
	m->events = s;
}

EXPORT int udev_monitor_enable_receiving(struct udev_monitor *monitor) {
	UREAL(udev_monitor_enable_receiving, int, (struct udev_monitor *));
	if (is(monitor, MONITOR_MAGIC)) {
		Monitor *m = (Monitor *)monitor;
		int r = m->real && real ? real(m->real) : 0;
		m->receiving = 1;
		connectEvents(m);
		return m->real ? r : 0;
	}
	return real ? real(monitor) : -ENOSYS;
}

EXPORT int udev_monitor_set_receive_buffer_size(struct udev_monitor *monitor, int size) {
	UREAL(udev_monitor_set_receive_buffer_size, int, (struct udev_monitor *, int));
	if (is(monitor, MONITOR_MAGIC)) {
		Monitor *m = (Monitor *)monitor;
		return m->real && real ? real(m->real, size) : 0;
	}
	return real ? real(monitor, size) : -ENOSYS;
}

EXPORT int udev_monitor_get_fd(struct udev_monitor *monitor) {
	if (is(monitor, MONITOR_MAGIC)) return ((Monitor *)monitor)->epoll;
	UREAL(udev_monitor_get_fd, int, (struct udev_monitor *));
	return real ? real(monitor) : -1;
}

/* An event from events.sock that the monitor wants, as a device; NULL if none is waiting. */
static Device *receiveEvent(Monitor *m) {
	while (m->events >= 0) {
		char message[PATH_MAX + 64];
		ssize_t n = recv(m->events, message, sizeof(message) - 1, MSG_DONTWAIT);
		if (n < 0 && errno == EINTR) continue;
		if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) return NULL;
		if (n <= 0) {
			/* LinDeck closed the connection. */
			epoll_ctl(m->epoll, EPOLL_CTL_DEL, m->events, NULL);
			close(m->events);
			m->events = -1;
			return NULL;
		}
		message[n] = 0;
		char *action = message, *name = strchr(action, ' ');
		if (!name) continue;
		*name++ = 0;
		char *rel = strchr(name, ' ');
		if (!rel) continue;
		*rel++ = 0;
		if (nodeNumber(name) < 0 || strncmp(rel, "devices/", 8) != 0 || strstr(rel, "..") || !monitorWants(m)) continue;
		char syspath[PATH_MAX];
		snprintf(syspath, sizeof(syspath), "%s/%s", hidDir(), rel);
		Device *d = deviceAt(m->udev, syspath, action);
		if (d) return d;
	}
	return NULL;
}

EXPORT struct udev_device *udev_monitor_receive_device(struct udev_monitor *monitor) {
	UREAL(udev_monitor_receive_device, struct udev_device *, (struct udev_monitor *));
	if (is(monitor, MONITOR_MAGIC)) {
		Monitor *m = (Monitor *)monitor;
		Device *d = receiveEvent(m);
		if (d) return (struct udev_device *)d;
		if (m->real && real) return real(m->real);
		errno = EAGAIN;
		return NULL;
	}
	return real ? real(monitor) : NULL;
}

EXPORT int udev_monitor_filter_add_match_subsystem_devtype(struct udev_monitor *monitor, const char *subsystem,
	const char *devtype) {
	UREAL(udev_monitor_filter_add_match_subsystem_devtype, int, (struct udev_monitor *, const char *, const char *));
	if (is(monitor, MONITOR_MAGIC)) {
		Monitor *m = (Monitor *)monitor;
		m->filtered = 1;
		if (subsystem && strcmp(subsystem, "hidraw") == 0 && !devtype) m->hidraw = 1;
		return m->real && real ? real(m->real, subsystem, devtype) : 0;
	}
	return real ? real(monitor, subsystem, devtype) : -ENOSYS;
}

EXPORT int udev_monitor_filter_add_match_tag(struct udev_monitor *monitor, const char *tag) {
	UREAL(udev_monitor_filter_add_match_tag, int, (struct udev_monitor *, const char *));
	if (is(monitor, MONITOR_MAGIC)) {
		Monitor *m = (Monitor *)monitor;
		m->tagged = 1;
		return m->real && real ? real(m->real, tag) : 0;
	}
	return real ? real(monitor, tag) : -ENOSYS;
}

EXPORT int udev_monitor_filter_update(struct udev_monitor *monitor) {
	UREAL(udev_monitor_filter_update, int, (struct udev_monitor *));
	if (is(monitor, MONITOR_MAGIC)) {
		Monitor *m = (Monitor *)monitor;
		connectEvents(m);
		return m->real && real ? real(m->real) : 0;
	}
	return real ? real(monitor) : -ENOSYS;
}

EXPORT int udev_monitor_filter_remove(struct udev_monitor *monitor) {
	UREAL(udev_monitor_filter_remove, int, (struct udev_monitor *));
	if (is(monitor, MONITOR_MAGIC)) {
		Monitor *m = (Monitor *)monitor;
		m->filtered = m->hidraw = m->tagged = 0;
		connectEvents(m);
		return m->real && real ? real(m->real) : 0;
	}
	return real ? real(monitor) : -ENOSYS;
}

/* ---- dlopen ---- */

static void *dlopenUdev(const char *file, int mode) {
	void *h = realDlopen()(file, mode);
	if (!h) return NULL;
	Dl_info info;
	char path[PATH_MAX];
	if (!dladdr((void *)dlopenUdev, &info) || !info.dli_fname) return h;
	snprintf(path, sizeof(path), "%s", info.dli_fname);
	char *slash = strrchr(path, '/');
	if (!slash) return h;
	snprintf(slash + 1, sizeof(path) - (slash + 1 - path), "liblindeck-udev.so");
	void *ours = realDlopen()(path, mode);
	if (!ours) return h;
	/* liblindeck-udev.so holds libudev. */
	dlclose(h);
	return ours;
}

static int isLibudev(const char *file) {
	const char *base = strrchr(file, '/');
	return strcmp(base ? base + 1 : file, "libudev.so.1") == 0;
}

/* Other libraries: a tail call, so that libdl sees the program as the caller (its RUNPATH and
 * namespace). */
EXPORT void *dlopen(const char *file, int mode) {
	if (file && isLibudev(file)) return dlopenUdev(file, mode);
	return realDlopen()(file, mode);
}

/* ---- systemd ----
 *
 * Sessions run outside systemd's user units (proot has no systemd; in the gVisor sandbox they are
 * started from outside it). libsystemd finds no unit for a process by its control group in a way
 * that some programs take for an error rather than for "not managed by systemd" (ENODATA): GNOME
 * Shell then fails to start X11 programs' Xwayland. Any failure is reported as ENODATA.
 */
typedef int (*UserUnitFn)(pid_t, char **);

EXPORT int sd_pid_get_user_unit(pid_t pid, char **unit) {
	static UserUnitFn real;
	if (!real) real = (UserUnitFn)dlsym(RTLD_NEXT, "sd_pid_get_user_unit");
	int r = real ? real(pid, unit) : -ENODATA;
	return r < 0 && r != -ENODATA ? -ENODATA : r;
}

/* ---- The seat's bus ----
 *
 * In hybrid installations the system bus is the gVisor sandbox's, which can't pass descriptors
 * between programs outside the sandbox: LinDeck's logind can't give the compositor its devices
 * there. LINDECK_SEAT_BUS names a bus of the session's own where LinDeck's logind is too, and
 * LINDECK_SEAT_BUS_PROGRAMS the programs (by name: gnome-shell, kwin_wayland) that use it as their
 * system bus. Their environment is left as it is, so the programs they start use the sandbox's.
 */
extern char *program_invocation_short_name;
typedef char *(*GetenvFn)(const char *);

static const char *seatBus(void) {
	static int known;
	static const char *bus;
	if (known) return bus;
	static GetenvFn real;
	if (!real) real = (GetenvFn)dlsym(RTLD_NEXT, "getenv");
	const char *address = real ? real("LINDECK_SEAT_BUS") : NULL;
	const char *programs = real ? real("LINDECK_SEAT_BUS_PROGRAMS") : NULL;
	const char *self = program_invocation_short_name;
	if (address && *address && programs && self && *self) {
		size_t n = strlen(self);
		for (const char *p = programs; *p;) {
			size_t len = strcspn(p, " ");
			if (len == n && strncmp(p, self, n) == 0) bus = address;
			p += len;
			while (*p == ' ') p++;
		}
	}
	known = 1;
	return bus;
}

EXPORT char *getenv(const char *name) {
	static GetenvFn real;
	if (!real) real = (GetenvFn)dlsym(RTLD_NEXT, "getenv");
	if (name[0] == 'D' && strcmp(name, "DBUS_SYSTEM_BUS_ADDRESS") == 0) {
		const char *bus = seatBus();
		if (bus) return (char *)bus;
	}
	return real ? real(name) : NULL;
}
