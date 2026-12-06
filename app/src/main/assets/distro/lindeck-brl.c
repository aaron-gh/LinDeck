/*
 * Preloaded into BRLTTY in the LinDeck distribution. Gives BRLTTY the braille display that SandFly
 * lends to LinDeck, as Linux devices:
 *
 * - HID: a hidraw device, LINDECK_BRL_DIR/hidraw0. BRLTTY finds hidraw devices through libudev,
 *   which this library replaces with one that lists this device while the file exists. The file
 *   holds the USB attributes as "name=value" lines. Opening the device connects to
 *   LINDECK_BRL_DIR/hid.sock (SOCK_SEQPACKET): the first message is the device's information, and
 *   every later message is one report, read or written as hidraw reads and writes them.
 * - USB: any file under /dev/bus/usb. Opening one connects to LINDECK_BRL_DIR/usb.sock, which sends
 *   back an open usbfs file descriptor for the device.
 *
 * - Bluetooth serial: brailled.py gives BRLTTY a pty. Android's SELinux policy refuses apps the
 *   ioctl behind tcdrain on ptys; a pty has nothing to drain, so that refusal counts as success.
 *
 * Build: gcc -shared -fPIC -O2 -o liblindeck-brl.so lindeck-brl.c -ldl
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/hidraw.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <termios.h>
#include <unistd.h>

#define MAX_FDS 1024
#define MAX_DESCRIPTOR HID_MAX_DESCRIPTOR_SIZE

typedef struct {
	uint32_t bustype;
	uint16_t vendor;
	uint16_t product;
	uint16_t descriptorSize;
	unsigned char descriptor[MAX_DESCRIPTOR];
	char name[256];
	char phys[256];
	char uniq[64];
} HidInfo;

static HidInfo *hidFds[MAX_FDS];
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

static const char *dir(void) {
	const char *d = getenv("LINDECK_BRL_DIR");
	return d && *d ? d : "/run/lindeck/brl";
}

static void path(char *buffer, size_t size, const char *name) {
	snprintf(buffer, size, "%s/%s", dir(), name);
}

static int isHidNode(const char *p) {
	char node[PATH_MAX];
	path(node, sizeof(node), "hidraw0");
	return p && strcmp(p, node) == 0;
}

static int isUsbNode(const char *p) {
	return p && strncmp(p, "/dev/bus/usb/", 13) == 0;
}

static int connectTo(const char *name, int type) {
	struct sockaddr_un address = {.sun_family = AF_UNIX};
	char p[PATH_MAX];
	path(p, sizeof(p), name);
	if (strlen(p) >= sizeof(address.sun_path)) {
		errno = ENAMETOOLONG;
		return -1;
	}
	memcpy(address.sun_path, p, strlen(p) + 1);
	int s = socket(AF_UNIX, type | SOCK_CLOEXEC, 0);
	if (s == -1) return -1;
	if (connect(s, (struct sockaddr *)&address, sizeof(address)) == -1) {
		int e = errno;
		close(s);
		errno = e == ECONNREFUSED ? ENODEV : e;
		return -1;
	}
	return s;
}

static int openUsb(int flags) {
	int s = connectTo("usb.sock", SOCK_STREAM);
	if (s == -1) return -1;
	char byte;
	char control[CMSG_SPACE(sizeof(int))];
	struct iovec iov = {.iov_base = &byte, .iov_len = 1};
	struct msghdr message = {
		.msg_iov = &iov, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof(control)};
	int fd = -1;
	if (recvmsg(s, &message, MSG_CMSG_CLOEXEC) == 1) {
		struct cmsghdr *c = CMSG_FIRSTHDR(&message);
		if (c && c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) {
			memcpy(&fd, CMSG_DATA(c), sizeof(fd));
		}
	}
	close(s);
	if (fd == -1) {
		errno = ENODEV;
		return -1;
	}
	if (!(flags & O_CLOEXEC)) fcntl(fd, F_SETFD, 0);
	if (flags & O_NONBLOCK) fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_NONBLOCK);
	/* Every copy shares one file offset; reading the descriptors starts at the beginning, as after
	 * opening the device. */
	lseek(fd, 0, SEEK_SET);
	return fd;
}

static uint16_t le16(const unsigned char *p) {
	return p[0] | (p[1] << 8);
}

static uint32_t le32(const unsigned char *p) {
	return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24);
}

/* First message: u32 bustype, u16 vendor, u16 product, u16 size, descriptor, then name, phys and
 * uniq, each ending with 0. All little-endian. */
static int openHid(int flags) {
	int s = connectTo("hid.sock", SOCK_SEQPACKET);
	if (s == -1) return -1;
	unsigned char buffer[16 + MAX_DESCRIPTOR + 1024];
	ssize_t n = recv(s, buffer, sizeof(buffer), 0);
	HidInfo *info = calloc(1, sizeof(*info));
	if (n < 10 || !info || s >= MAX_FDS) goto fail;
	info->bustype = le32(buffer);
	info->vendor = le16(buffer + 4);
	info->product = le16(buffer + 6);
	info->descriptorSize = le16(buffer + 8);
	if (info->descriptorSize > MAX_DESCRIPTOR || 10 + info->descriptorSize > n) goto fail;
	memcpy(info->descriptor, buffer + 10, info->descriptorSize);
	{
		const char *p = (const char *)buffer + 10 + info->descriptorSize;
		const char *end = (const char *)buffer + n;
		char *fields[] = {info->name, info->phys, info->uniq};
		size_t sizes[] = {sizeof(info->name), sizeof(info->phys), sizeof(info->uniq)};
		for (int i = 0; i < 3 && p < end; i++) {
			size_t len = strnlen(p, end - p);
			snprintf(fields[i], sizes[i], "%.*s", (int)len, p);
			p += len + 1;
		}
	}
	if (!(flags & O_CLOEXEC)) fcntl(s, F_SETFD, 0);
	if (flags & O_NONBLOCK) fcntl(s, F_SETFL, fcntl(s, F_GETFL) | O_NONBLOCK);
	pthread_mutex_lock(&lock);
	free(hidFds[s]);
	hidFds[s] = info;
	pthread_mutex_unlock(&lock);
	return s;
fail:
	free(info);
	close(s);
	errno = ENODEV;
	return -1;
}

static HidInfo *hidInfo(int fd) {
	if (fd < 0 || fd >= MAX_FDS) return NULL;
	pthread_mutex_lock(&lock);
	HidInfo *info = hidFds[fd];
	pthread_mutex_unlock(&lock);
	return info;
}

/* Returns -2 when the path isn't one of ours. */
static int openOurs(const char *p, int flags) {
	if (isHidNode(p)) return openHid(flags);
	if (isUsbNode(p)) {
		struct stat st;
		if (stat(p, &st) == -1) return -1;
		if (S_ISDIR(st.st_mode)) return -2;
		return openUsb(flags);
	}
	return -2;
}

#define REAL(name, type) \
	static type real_##name; \
	if (!real_##name) real_##name = (type)dlsym(RTLD_NEXT, #name)

typedef int (*OpenFn)(const char *, int, ...);
typedef int (*OpenAtFn)(int, const char *, int, ...);
typedef int (*OpenCheckFn)(const char *, int);
typedef int (*OpenAtCheckFn)(int, const char *, int);
typedef int (*CloseFn)(int);
typedef int (*IoctlFn)(int, unsigned long, ...);

#define MODE_ARG(flags) \
	mode_t mode = 0; \
	if ((flags) & (O_CREAT | O_TMPFILE)) { \
		va_list ap; \
		va_start(ap, flags); \
		mode = va_arg(ap, mode_t); \
		va_end(ap); \
	}

int open(const char *p, int flags, ...) {
	MODE_ARG(flags);
	int r = openOurs(p, flags);
	if (r != -2) return r;
	REAL(open, OpenFn);
	return real_open(p, flags, mode);
}

int open64(const char *p, int flags, ...) {
	MODE_ARG(flags);
	int r = openOurs(p, flags);
	if (r != -2) return r;
	REAL(open64, OpenFn);
	return real_open64(p, flags, mode);
}

int openat(int dirfd, const char *p, int flags, ...) {
	MODE_ARG(flags);
	if (p[0] == '/') {
		int r = openOurs(p, flags);
		if (r != -2) return r;
	}
	REAL(openat, OpenAtFn);
	return real_openat(dirfd, p, flags, mode);
}

int openat64(int dirfd, const char *p, int flags, ...) {
	MODE_ARG(flags);
	if (p[0] == '/') {
		int r = openOurs(p, flags);
		if (r != -2) return r;
	}
	REAL(openat64, OpenAtFn);
	return real_openat64(dirfd, p, flags, mode);
}

int __open_2(const char *p, int flags) {
	int r = openOurs(p, flags);
	if (r != -2) return r;
	REAL(__open_2, OpenCheckFn);
	return real___open_2(p, flags);
}

int __open64_2(const char *p, int flags) {
	int r = openOurs(p, flags);
	if (r != -2) return r;
	REAL(__open64_2, OpenCheckFn);
	return real___open64_2(p, flags);
}

int close(int fd) {
	if (fd >= 0 && fd < MAX_FDS) {
		pthread_mutex_lock(&lock);
		free(hidFds[fd]);
		hidFds[fd] = NULL;
		pthread_mutex_unlock(&lock);
	}
	REAL(close, CloseFn);
	return real_close(fd);
}

static int copyString(void *argument, unsigned int size, const char *value) {
	size_t length = strlen(value) + 1;
	if (length > size) length = size;
	memcpy(argument, value, length);
	if (size) ((char *)argument)[length - 1] = 0;
	return (int)length;
}

static int hidIoctl(int fd, HidInfo *info, unsigned long request, void *argument) {
	unsigned int size = _IOC_SIZE(request);
	switch (_IOC_NR(request)) {
		case _IOC_NR(HIDIOCGRDESCSIZE):
			*(int *)argument = info->descriptorSize;
			return 0;
		case _IOC_NR(HIDIOCGRDESC): {
			struct hidraw_report_descriptor *d = argument;
			if (d->size > info->descriptorSize) d->size = info->descriptorSize;
			memcpy(d->value, info->descriptor, d->size);
			return 0;
		}
		case _IOC_NR(HIDIOCGRAWINFO): {
			struct hidraw_devinfo *i = argument;
			i->bustype = info->bustype;
			i->vendor = (int16_t)info->vendor;
			i->product = (int16_t)info->product;
			return 0;
		}
		case 0x04: /* HIDIOCGRAWNAME(len) */
			return copyString(argument, size, info->name);
		case 0x05: /* HIDIOCGRAWPHYS(len) */
			return copyString(argument, size, info->phys);
		case 0x08: /* HIDIOCGRAWUNIQ(len) */
			return copyString(argument, size, info->uniq);
		case 0x0B: /* HIDIOCSOUTPUT(len): an output report, as written. */
			return (int)send(fd, argument, size, MSG_NOSIGNAL);
		default:
			/* Feature and input reports: SandFly passes only input and output reports. */
			errno = EIO;
			return -1;
	}
}

int ioctl(int fd, unsigned long request, ...) {
	va_list ap;
	va_start(ap, request);
	void *argument = va_arg(ap, void *);
	va_end(ap);
	HidInfo *info = hidInfo(fd);
	if (info && _IOC_TYPE(request) == 'H') return hidIoctl(fd, info, request, argument);
	REAL(ioctl, IoctlFn);
	return real_ioctl(fd, request, argument);
}

int tcdrain(int fd) {
	REAL(tcdrain, CloseFn);
	int r = real_tcdrain(fd);
	if (r == -1 && errno == EACCES) return 0;
	return r;
}

/* libudev, as much as BRLTTY's hid_linux.c uses: one hidraw device while its file exists. */

struct udev {
	int refs;
};

struct udev_list_entry {
	const char *name;
	struct udev_list_entry *next;
};

struct udev_enumerate {
	int refs;
	int hidraw;
	struct udev_list_entry entry;
	int listed;
};

struct udev_device {
	int refs;
	int usb;
	char syspath[PATH_MAX];
	char devnode[PATH_MAX];
	char attributes[1024];
	char value[256];
	struct udev_device *parent;
};

#define HID_SYSPATH "/sys/devices/lindeck/usb1/1-1/1-1:1.0/0000:0000:0000.0001/hidraw/hidraw0"
#define USB_SYSPATH "/sys/devices/lindeck/usb1/1-1"

struct udev *udev_new(void) {
	struct udev *u = calloc(1, sizeof(*u));
	if (u) u->refs = 1;
	return u;
}

struct udev *udev_ref(struct udev *u) {
	if (u) u->refs++;
	return u;
}

struct udev *udev_unref(struct udev *u) {
	if (u && --u->refs <= 0) free(u);
	return NULL;
}

struct udev_enumerate *udev_enumerate_new(struct udev *u) {
	(void)u;
	struct udev_enumerate *e = calloc(1, sizeof(*e));
	if (e) e->refs = 1;
	return e;
}

struct udev_enumerate *udev_enumerate_unref(struct udev_enumerate *e) {
	if (e && --e->refs <= 0) free(e);
	return NULL;
}

int udev_enumerate_add_match_subsystem(struct udev_enumerate *e, const char *subsystem) {
	if (e && subsystem && strcmp(subsystem, "hidraw") == 0) e->hidraw = 1;
	return 0;
}

int udev_enumerate_scan_devices(struct udev_enumerate *e) {
	char node[PATH_MAX];
	path(node, sizeof(node), "hidraw0");
	if (e) e->listed = e->hidraw && access(node, F_OK) == 0;
	if (e && e->listed) e->entry.name = HID_SYSPATH;
	return 0;
}

struct udev_list_entry *udev_enumerate_get_list_entry(struct udev_enumerate *e) {
	return e && e->listed ? &e->entry : NULL;
}

struct udev_list_entry *udev_list_entry_get_next(struct udev_list_entry *entry) {
	return entry ? entry->next : NULL;
}

const char *udev_list_entry_get_name(struct udev_list_entry *entry) {
	return entry ? entry->name : NULL;
}

static void readAttributes(struct udev_device *d) {
	char node[PATH_MAX];
	path(node, sizeof(node), "hidraw0");
	REAL(open, OpenFn);
	int fd = real_open(node, O_RDONLY | O_CLOEXEC);
	if (fd == -1) return;
	ssize_t n = read(fd, d->attributes, sizeof(d->attributes) - 1);
	REAL(close, CloseFn);
	real_close(fd);
	d->attributes[n > 0 ? n : 0] = 0;
}

struct udev_device *udev_device_new_from_syspath(struct udev *u, const char *syspath) {
	(void)u;
	if (!syspath || strcmp(syspath, HID_SYSPATH) != 0) {
		errno = ENODEV;
		return NULL;
	}
	struct udev_device *d = calloc(1, sizeof(*d));
	if (!d) return NULL;
	d->refs = 1;
	snprintf(d->syspath, sizeof(d->syspath), "%s", HID_SYSPATH);
	path(d->devnode, sizeof(d->devnode), "hidraw0");
	return d;
}

struct udev_device *udev_device_ref(struct udev_device *d) {
	if (d) d->refs++;
	return d;
}

struct udev_device *udev_device_unref(struct udev_device *d) {
	if (d && --d->refs <= 0) {
		if (d->parent) udev_device_unref(d->parent);
		free(d);
	}
	return NULL;
}

const char *udev_device_get_syspath(struct udev_device *d) {
	return d ? d->syspath : NULL;
}

const char *udev_device_get_devnode(struct udev_device *d) {
	return d && !d->usb ? d->devnode : NULL;
}

struct udev_device *udev_device_get_parent_with_subsystem_devtype(
	struct udev_device *d, const char *subsystem, const char *devtype) {
	if (!d || d->usb || !subsystem || strcmp(subsystem, "usb") != 0) return NULL;
	if (devtype && strcmp(devtype, "usb_device") != 0) return NULL;
	if (!d->parent) {
		struct udev_device *p = calloc(1, sizeof(*p));
		if (!p) return NULL;
		p->refs = 1;
		p->usb = 1;
		snprintf(p->syspath, sizeof(p->syspath), "%s", USB_SYSPATH);
		readAttributes(p);
		d->parent = p;
	}
	return d->parent;
}

/* Attributes of the USB device, from "name=value" lines in the device's file. */
const char *udev_device_get_sysattr_value(struct udev_device *d, const char *name) {
	if (!d || !d->usb || !name) return NULL;
	size_t length = strlen(name);
	const char *line = d->attributes;
	while (*line) {
		const char *end = strchrnul(line, '\n');
		if (strncmp(line, name, length) == 0 && line[length] == '=') {
			const char *start = line + length + 1;
			snprintf(d->value, sizeof(d->value), "%.*s", (int)(end - start), start);
			return d->value;
		}
		if (!*end) break;
		line = end + 1;
	}
	return NULL;
}
