/*
 * LinDeck's display as a Linux DRM/KMS device, part of liblindeck-hid.so: Wayland compositors (Mutter,
 * KWin, wlroots) run on it as display servers, as on a PC's graphics card.
 *
 * LinDeck (VirtualSeat.java) writes the description of the display in /run/lindeck/dri/card0, which
 * proot shows as /dev/dri/card0, with KEY=value lines: WIDTH, HEIGHT and REFRESH (Hz), MM_WIDTH and
 * MM_HEIGHT (the size in millimetres). LinDeck shows the frames in Desktop View.
 *
 * - open("/dev/dri/card0") connects to /run/lindeck/display.sock (SOCK_SEQPACKET). The KMS ioctls
 *   are answered here: one CRTC, one encoder, one connector (Virtual-1) with one mode, one primary
 *   plane. Legacy modesetting only: the atomic client capability is refused, which compositors take
 *   as a driver without atomic modesetting.
 * - Dumb buffers are memfds; mmap of the device maps them. PRIME exports a buffer as a duplicate of
 *   its memfd and imports a memfd (from this or another descriptor of the device) as a buffer. In
 *   gVisor installations, whose descriptors don't leave the sandbox, the description names a folder
 *   of the app (BUFFERS=): dumb buffers are files there, deleted when the last reference goes, and
 *   BUFFER names its file after the message instead of passing a descriptor.
 * - Messages to LinDeck (struct Message): BUFFER when a framebuffer is made, with its memfd; REMOVE
 *   when it is removed; SHOW when a framebuffer goes on the screen (SETCRTC, PAGE_FLIP, DPMS) and
 *   DAMAGE when its contents change (DIRTYFB). For a page flip that asks for an event, LinDeck sends
 *   a struct drm_event_vblank (FLIP_COMPLETE, CLOCK_MONOTONIC time) when the frame is on the screen;
 *   the compositor reads it from the device as from a DRM device. The event's time is set again as
 *   it is read, from the reader's CLOCK_MONOTONIC: a gVisor sandbox's clock is not Android's.
 * - Descriptors of the device passed from another process (by logind's TakeDevice) are known by the
 *   socket's peer address.
 * - /dev/dri/renderD128 is the device's render node, for Mesa: its major number is above 255, so
 *   that Zink (OpenGL on Vulkan) takes the first Vulkan device, Turnip on the Adreno GPU, instead of
 *   looking for a Vulkan device of this node. Compositors and their clients then draw on the GPU,
 *   into DMA-BUFs. A framebuffer of such a buffer (imported with PRIME) goes to LinDeck as a copy:
 *   a buffer of this library's, into which the DMA-BUF is copied as it goes on the screen, once its
 *   rendering is done (poll) and with the CPU caches made coherent (DMA_BUF_IOCTL_SYNC).
 * - Renderers may still be writing a framebuffer as it goes on the screen (llvmpipe's threads, the
 *   GPU, with no fence to wait for): a thread of this library's copies an imported buffer again
 *   shortly after it is shown, and sends DAMAGE for every framebuffer shown then, so that LinDeck
 *   reads it again.
 * - stat and fstat report a character device with DRM's major number, 226, minor 0; libdrm and
 *   libudev find the device's sysfs folders in /sys (the sysfs tree that LinDeck writes and proot
 *   shows there).
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#include <drm.h>
#include <drm_fourcc.h>
#include <drm_mode.h>

#include "lindeck-drm.h"
#include "lindeck-evdev.h"

#define EXPORT __attribute__((visibility("default")))
#define MAX_FDS 4096
#define NODE "/dev/dri/card0"
#define RENDER_NODE "/dev/dri/renderD128"
#define RENDER_MAJOR 510
#define RENDER_MINOR 128
#define SOCKET_PATH "/run/lindeck/display.sock"
#define SOCKET_NAME "/display.sock"
#define DRM_MAJOR 226

#define MAX_HANDLES 512
#define MAX_FBS 128
#define FIRST_FB 1000

/* Mode object IDs. */
#define CRTC_ID 41
#define ENCODER_ID 42
#define CONNECTOR_ID 43
#define PLANE_ID 44

/* Property IDs. */
#define PROP_TYPE 1
#define PROP_DPMS 2
#define PROP_NON_DESKTOP 3
#define PROP_LINK_STATUS 4

/* Values of libdrm's xf86drmMode.h. */
#define PLANE_TYPE_OVERLAY 0
#define PLANE_TYPE_PRIMARY 1
#define PLANE_TYPE_CURSOR 2
#define SUBPIXEL_UNKNOWN 1
#define DPMS_ON 0
#define DPMS_STANDBY 1
#define DPMS_SUSPEND 2
#define DPMS_OFF 3
#define LINK_GOOD 0
#define LINK_BAD 1

/* Messages to LinDeck. */
enum { MSG_BUFFER = 1, MSG_REMOVE = 2, MSG_SHOW = 3, MSG_DAMAGE = 4 };
#define SHOW_EVENT 1

typedef struct {
	uint32_t type;
	uint32_t fb;
	uint32_t width, height, pitch, format, offset;
	uint32_t flags;
	uint64_t userData;
} Message;

typedef struct Buffer {
	int fd; /* the memfd, or the file in the BUFFERS folder */
	dev_t dev;
	ino_t ino;
	uint64_t size;
	int refs;
	char path[160]; /* the file, in the BUFFERS folder */
	/* Imported from another driver (a DMA-BUF): mapped, and shown through its copy. */
	int foreign;
	void *map;
	struct Buffer *copy;
} Buffer;

typedef struct {
	uint32_t width, height, pitch, format, offset, handle;
	Buffer *buffer; /* NULL: a free slot */
} Fb;

typedef struct Card {
	dev_t dev;
	ino_t ino;
	int fds; /* descriptors in cardsByFd */
	uint32_t width, height, refresh, mmWidth, mmHeight;
	char buffers[128]; /* BUFFERS: the folder of dumb buffers as files; empty for memfds */
	Buffer *handles[MAX_HANDLES];
	Fb fbs[MAX_FBS];
	uint32_t crtcFb; /* 0: the CRTC is off */
	uint64_t dpms;
	int universal;
	int render; /* opened as the render node */
	int lastFd; /* the descriptor of the last ioctl, for the thread that copies again */
	uint64_t shownAt; /* CLOCK_MONOTONIC ns of the last framebuffer shown; 0 once copied again */
	struct Card *next;
} Card;

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static Card *cards;
static Card *cardsByFd[MAX_FDS];
static int cardCount;

typedef int (*IoctlFn)(int, unsigned long, ...);
typedef void *(*MmapFn)(void *, size_t, int, int, int, off_t);

/* Without this library's close and open: they take the lock. */
static void closeFd(int fd) {
	int e = errno;
	syscall(SYS_close, fd);
	errno = e;
}

/* ---- The description ---- */

static uint32_t number(const char *text, const char *key, uint32_t fallback) {
	size_t length = strlen(key);
	for (const char *line = text; *line;) {
		if (strncmp(line, key, length) == 0 && line[length] == '=') {
			unsigned long v = strtoul(line + length + 1, NULL, 10);
			return v ? (uint32_t)v : fallback;
		}
		const char *end = strchr(line, '\n');
		if (!end) break;
		line = end + 1;
	}
	return fallback;
}

/* 0 when /dev/dri/card0 is LinDeck's description. */
static int loadDescription(Card *c) {
	char text[1024];
	int fd = (int)syscall(SYS_openat, AT_FDCWD, NODE, O_RDONLY | O_CLOEXEC);
	if (fd == -1) return -1;
	struct stat st;
	ssize_t n = -1;
	if (lindeckRealFstat(fd, &st) == 0 && S_ISREG(st.st_mode)) n = (ssize_t)syscall(SYS_read, fd, text, sizeof(text) - 1);
	closeFd(fd);
	if (n <= 0) return -1;
	text[n] = 0;
	c->width = number(text, "WIDTH", 1920);
	c->height = number(text, "HEIGHT", 1080);
	c->refresh = number(text, "REFRESH", 60);
	/* 96 dots per inch by default: compositors then choose a scale of 1. */
	c->mmWidth = number(text, "MM_WIDTH", c->width * 254 / 960);
	c->mmHeight = number(text, "MM_HEIGHT", c->height * 254 / 960);
	const char *b = strstr(text, "BUFFERS=");
	if (b && (b == text || b[-1] == '\n')) {
		b += 8;
		snprintf(c->buffers, sizeof(c->buffers), "%.*s", (int)strcspn(b, "\n"), b);
	}
	if (c->width > 8192 || c->height > 8192 || c->refresh > 1000) return -1;
	return 0;
}

static void modeOf(const Card *c, struct drm_mode_modeinfo *m) {
	memset(m, 0, sizeof(*m));
	m->hdisplay = (uint16_t)c->width;
	m->hsync_start = (uint16_t)(c->width + 48);
	m->hsync_end = (uint16_t)(c->width + 80);
	m->htotal = (uint16_t)(c->width + 160);
	m->vdisplay = (uint16_t)c->height;
	m->vsync_start = (uint16_t)(c->height + 3);
	m->vsync_end = (uint16_t)(c->height + 8);
	m->vtotal = (uint16_t)(c->height + 31);
	m->clock = (uint32_t)((uint64_t)m->htotal * m->vtotal * c->refresh / 1000);
	m->vrefresh = c->refresh;
	m->flags = DRM_MODE_FLAG_PHSYNC | DRM_MODE_FLAG_NVSYNC;
	m->type = DRM_MODE_TYPE_PREFERRED | DRM_MODE_TYPE_DRIVER;
	snprintf(m->name, sizeof(m->name), "%ux%u", c->width, c->height);
}

/* ---- Descriptors ---- */

/* Whether fd is a connection to LinDeck's display socket. */
static int isDisplaySocket(int fd) {
	struct sockaddr_un address;
	socklen_t length = sizeof(address);
	memset(&address, 0, sizeof(address));
	if (getpeername(fd, (struct sockaddr *)&address, &length) == -1 || address.sun_family != AF_UNIX) return 0;
	size_t n = strnlen(address.sun_path, sizeof(address.sun_path));
	size_t name = sizeof(SOCKET_NAME) - 1;
	return n >= name && memcmp(address.sun_path + n - name, SOCKET_NAME, name) == 0;
}

/* Copies of imported buffers no longer used, kept for the next import of a buffer of their size:
 * compositors that import their buffers at each frame would otherwise make a file each time. */
#define SPARE_COPIES 6
static Buffer *spareCopies[SPARE_COPIES];

static void releaseBuffer(Buffer *b);

static void releaseCopy(Buffer *copy) {
	if (!copy || copy->refs > 1) {
		releaseBuffer(copy);
		return;
	}
	for (int i = 0; i < SPARE_COPIES; i++) {
		if (!spareCopies[i]) {
			spareCopies[i] = copy;
			return;
		}
	}
	releaseBuffer(copy);
}

static Buffer *spareCopy(uint64_t size) {
	for (int i = 0; i < SPARE_COPIES; i++) {
		Buffer *b = spareCopies[i];
		if (b && b->size == size) {
			spareCopies[i] = NULL;
			return b;
		}
	}
	return NULL;
}

static void releaseBuffer(Buffer *b) {
	if (!b || --b->refs > 0) return;
	if (b->path[0]) syscall(SYS_unlinkat, AT_FDCWD, b->path, 0);
	if (b->map) syscall(SYS_munmap, b->map, (size_t)b->size);
	releaseCopy(b->copy);
	closeFd(b->fd);
	free(b);
}

static void freeCard(Card *c) {
	for (Card **p = &cards; *p; p = &(*p)->next) {
		if (*p == c) {
			*p = c->next;
			break;
		}
	}
	for (int i = 0; i < MAX_HANDLES; i++) releaseBuffer(c->handles[i]);
	for (int i = 0; i < MAX_FBS; i++) releaseBuffer(c->fbs[i].buffer);
	free(c);
	cardCount--;
}

/* Another descriptor of the same socket, from /proc/self/fd; -1 if none. */
static int otherDescriptor(const Card *c, int except) {
	DIR *dir = opendir("/proc/self/fd");
	if (!dir) return -1;
	int found = -1, self = dirfd(dir);
	struct dirent *e;
	while ((e = readdir(dir))) {
		int fd = atoi(e->d_name);
		if (e->d_name[0] < '0' || e->d_name[0] > '9' || fd == except || fd == self || fd >= MAX_FDS) continue;
		struct stat st;
		if (lindeckRealFstat(fd, &st) == 0 && st.st_ino == c->ino && st.st_dev == c->dev) {
			found = fd;
			break;
		}
	}
	closedir(dir);
	return found;
}

/* Drops fd from cardsByFd; the card goes when no descriptor of its socket is left. Lock held. */
static void forget(int fd) {
	Card *c = cardsByFd[fd];
	if (!c) return;
	cardsByFd[fd] = NULL;
	if (--c->fds > 0) return;
	int other = otherDescriptor(c, fd);
	if (other >= 0) {
		cardsByFd[other] = c;
		c->fds++;
		return;
	}
	freeCard(c);
}

/* The card that fd is a descriptor of, or NULL. Lock held. */
static Card *cardOf(int fd) {
	if (fd < 0 || fd >= MAX_FDS) return NULL;
	struct stat st;
	if (lindeckRealFstat(fd, &st) == -1 || !S_ISSOCK(st.st_mode)) return NULL;
	Card *c = cardsByFd[fd];
	if (c && c->ino == st.st_ino && c->dev == st.st_dev) return c;
	if (c) forget(fd);
	for (c = cards; c; c = c->next) {
		if (c->ino == st.st_ino && c->dev == st.st_dev) break;
	}
	if (!c) {
		if (!isDisplaySocket(fd)) return NULL;
		c = calloc(1, sizeof(*c));
		if (!c) return NULL;
		if (loadDescription(c) != 0) {
			free(c);
			return NULL;
		}
		c->dev = st.st_dev;
		c->ino = st.st_ino;
		c->next = cards;
		cards = c;
		cardCount++;
	}
	cardsByFd[fd] = c;
	c->fds++;
	return c;
}

int drmOpen(const char *path, int flags) {
	if (!path || (strcmp(path, NODE) != 0 && strcmp(path, RENDER_NODE) != 0)) return -2;
	int render = strcmp(path, RENDER_NODE) == 0;
	Card probe;
	memset(&probe, 0, sizeof(probe));
	if (loadDescription(&probe) != 0) return -2;
	struct sockaddr_un address = {.sun_family = AF_UNIX};
	snprintf(address.sun_path, sizeof(address.sun_path), "%s", SOCKET_PATH);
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
	pthread_mutex_lock(&lock);
	Card *c = s < MAX_FDS ? cardOf(s) : NULL;
	if (c) c->render = render;
	pthread_mutex_unlock(&lock);
	if (!c) {
		close(s);
		errno = ENODEV;
		return -1;
	}
	if (!(flags & O_CLOEXEC)) fcntl(s, F_SETFD, 0);
	if (flags & O_NONBLOCK) fcntl(s, F_SETFL, fcntl(s, F_GETFL) | O_NONBLOCK);
	return s;
}

void drmClose(int fd) {
	if (fd < 0 || fd >= MAX_FDS || !__atomic_load_n(&cardsByFd[fd], __ATOMIC_RELAXED)) return;
	pthread_mutex_lock(&lock);
	/* The descriptor is still open: other descriptors of the socket are found apart from it. */
	forget(fd);
	pthread_mutex_unlock(&lock);
}

void drmAsDevice(int fd, struct stat *st) {
	if (!S_ISSOCK(st->st_mode)) return;
	pthread_mutex_lock(&lock);
	Card *c = cardOf(fd);
	int render = c && c->render;
	pthread_mutex_unlock(&lock);
	if (!c) return;
	st->st_mode = S_IFCHR | 0666;
	st->st_rdev = render ? makedev(RENDER_MAJOR, RENDER_MINOR) : makedev(DRM_MAJOR, 0);
}

int drmAsNode(const char *path, struct stat *st) {
	if (!path || !S_ISREG(st->st_mode)) return 0;
	int render = strcmp(path, RENDER_NODE) == 0;
	if (!render && strcmp(path, NODE) != 0) return 0;
	st->st_mode = S_IFCHR | 0666;
	st->st_rdev = render ? makedev(RENDER_MAJOR, RENDER_MINOR) : makedev(DRM_MAJOR, 0);
	st->st_size = 0;
	return 1;
}

/* ---- Messages ---- */

/* A message, with a descriptor (memfd >= 0) or the name of a buffer's file after it. */
static int sendMessageNamed(int fd, const Message *m, int memfd, const char *name) {
	struct iovec iov[2] = {{.iov_base = (void *)m, .iov_len = sizeof(*m)},
		{.iov_base = (void *)(name ? name : ""), .iov_len = name ? strlen(name) : 0}};
	union {
		struct cmsghdr header;
		char space[CMSG_SPACE(sizeof(int))];
	} control;
	struct msghdr msg = {.msg_iov = iov, .msg_iovlen = name ? 2 : 1};
	if (memfd >= 0) {
		memset(&control, 0, sizeof(control));
		msg.msg_control = control.space;
		msg.msg_controllen = sizeof(control.space);
		struct cmsghdr *h = CMSG_FIRSTHDR(&msg);
		h->cmsg_level = SOL_SOCKET;
		h->cmsg_type = SCM_RIGHTS;
		h->cmsg_len = CMSG_LEN(sizeof(int));
		memcpy(CMSG_DATA(h), &memfd, sizeof(int));
	}
	for (;;) {
		if (sendmsg(fd, &msg, MSG_NOSIGNAL) >= 0) return 0;
		if (errno == EINTR) continue;
		if (errno != EAGAIN) break;
		/* A descriptor in non-blocking mode. */
		struct pollfd p = {.fd = fd, .events = POLLOUT};
		if (poll(&p, 1, 2000) <= 0) break;
	}
	errno = EIO;
	return -1;
}

static int sendMessage(int fd, const Message *m, int memfd) {
	return sendMessageNamed(fd, m, memfd, NULL);
}

static int show(int fd, Card *c, uint32_t fb, uint32_t flags, uint64_t userData) {
	Message m = {.type = MSG_SHOW, .fb = c->dpms == DPMS_ON ? fb : 0, .flags = flags, .userData = userData};
	return sendMessage(fd, &m, -1);
}

/* ---- Buffers ---- */

static uint32_t addHandle(Card *c, Buffer *b) {
	for (uint32_t h = 1; h < MAX_HANDLES; h++) {
		if (!c->handles[h]) {
			c->handles[h] = b;
			b->refs++;
			return h;
		}
	}
	return 0;
}

static Buffer *bufferOf(Card *c, uint32_t handle) {
	return handle < MAX_HANDLES ? c->handles[handle] : NULL;
}

static Fb *fbOf(Card *c, uint32_t id) {
	if (id < FIRST_FB || id >= FIRST_FB + MAX_FBS) return NULL;
	Fb *f = &c->fbs[id - FIRST_FB];
	return f->buffer ? f : NULL;
}

static Buffer *newBuffer(Card *c, uint64_t size, int *error);

static int createDumb(Card *c, struct drm_mode_create_dumb *d) {
	if (d->bpp != 32 && d->bpp != 16 && d->bpp != 8) return -EINVAL;
	if (!d->width || !d->height || d->width > 16384 || d->height > 16384) return -EINVAL;
	uint32_t pitch = (d->width * (d->bpp / 8) + 63) & ~63u;
	uint64_t size = ((uint64_t)pitch * d->height + 4095) & ~4095ull;
	int e = 0;
	Buffer *b = newBuffer(c, size, &e);
	if (!b) return -e;
	uint32_t h = addHandle(c, b);
	if (!h) {
		b->refs = 1;
		releaseBuffer(b);
		return -ENOSPC;
	}
	d->handle = h;
	d->pitch = pitch;
	d->size = size;
	return 0;
}

/* A buffer of this library's: a memfd, or a file in the BUFFERS folder. NULL with *error set. */
static Buffer *newBuffer(Card *c, uint64_t size, int *error) {
	Buffer *b = calloc(1, sizeof(*b));
	if (!b) {
		*error = ENOMEM;
		return NULL;
	}
	if (c->buffers[0]) {
		static unsigned counter;
		snprintf(b->path, sizeof(b->path), "%s/%d-%u", c->buffers, (int)getpid(),
			__atomic_add_fetch(&counter, 1, __ATOMIC_RELAXED));
		b->fd = (int)syscall(SYS_openat, AT_FDCWD, b->path, O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
	} else {
		b->fd = (int)syscall(SYS_memfd_create, "lindeck-dumb", MFD_CLOEXEC);
	}
	struct stat st;
	if (b->fd == -1 || ftruncate(b->fd, (off_t)size) == -1 || lindeckRealFstat(b->fd, &st) == -1) {
		*error = errno;
		if (b->fd != -1) closeFd(b->fd);
		if (b->path[0]) syscall(SYS_unlinkat, AT_FDCWD, b->path, 0);
		free(b);
		return NULL;
	}
	b->dev = st.st_dev;
	b->ino = st.st_ino;
	b->size = size;
	return b;
}

static int closeHandle(Card *c, uint32_t handle) {
	Buffer *b = bufferOf(c, handle);
	if (!b) return -EINVAL;
	c->handles[handle] = NULL;
	releaseBuffer(b);
	return 0;
}

static int primeToFd(Card *c, struct drm_prime_handle *p) {
	Buffer *b = bufferOf(c, p->handle);
	if (!b) return -ENOENT;
	int fd = fcntl(b->fd, (p->flags & DRM_CLOEXEC) ? F_DUPFD_CLOEXEC : F_DUPFD, 0);
	if (fd == -1) return -errno;
	p->fd = fd;
	return 0;
}

/* Whether fd's file has no inode of its own: the gVisor sandbox gives every anonymous file (every
 * DMA-BUF) the same device and inode numbers, by which buffers can't be told apart. */
static int anonymous(int fd) {
	char link[32], path[32];
	snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
	ssize_t n = readlink(link, path, sizeof(path) - 1);
	if (n <= 0) return 0;
	path[n] = 0;
	return strncmp(path, "anon_inode:", 11) == 0;
}

/* Whether a and b are descriptors of one open file: a file status flag (O_NONBLOCK) set on one
 * shows on the other. The flag is put back at once; DMA-BUFs aren't read or written as files. */
static int sameFile(int a, int b) {
	int fa = (int)syscall(SYS_fcntl, a, F_GETFL), fb = (int)syscall(SYS_fcntl, b, F_GETFL);
	if (fa == -1 || fb == -1 || (fa & O_NONBLOCK) != (fb & O_NONBLOCK)) return 0;
	syscall(SYS_fcntl, a, F_SETFL, fa ^ O_NONBLOCK);
	int now = (int)syscall(SYS_fcntl, b, F_GETFL);
	syscall(SYS_fcntl, a, F_SETFL, fa);
	return now != -1 && (now & O_NONBLOCK) != (fb & O_NONBLOCK);
}

/* The buffer, of any descriptor of the device, that fd is a DMA-BUF of when the sandbox's inode
 * numbers can't tell (anonymous): the one whose descriptor is of the same open file. */
static Buffer *anonymousBuffer(Card *c, int fd, uint32_t *handle) {
	for (Card *o = cards; o; o = o->next) {
		for (uint32_t h = 1; h < MAX_HANDLES; h++) {
			Buffer *b = o->handles[h];
			if (b && b->foreign && sameFile(b->fd, fd)) {
				*handle = o == c ? h : 0;
				return b;
			}
		}
	}
	return NULL;
}

static int primeToHandle(Card *c, struct drm_prime_handle *p) {
	struct stat st;
	if (lindeckRealFstat(p->fd, &st) == -1) return -EBADF;
	if (c->buffers[0] && anonymous(p->fd)) {
		uint32_t h = 0;
		Buffer *b = anonymousBuffer(c, p->fd, &h);
		if (b && !h) h = addHandle(c, b);
		if (b && !h) return -ENOSPC;
		if (b) {
			p->handle = h;
			return 0;
		}
		goto import;
	}
	for (uint32_t h = 1; h < MAX_HANDLES; h++) {
		Buffer *b = c->handles[h];
		if (b && b->ino == st.st_ino && b->dev == st.st_dev) {
			p->handle = h;
			return 0;
		}
	}
	/* A buffer of another descriptor of the device, or another memfd. */
	Buffer *b = NULL;
	for (Card *o = cards; o && !b; o = o->next) {
		for (uint32_t h = 1; h < MAX_HANDLES; h++) {
			Buffer *x = o->handles[h];
			if (x && x->ino == st.st_ino && x->dev == st.st_dev) {
				b = x;
				break;
			}
		}
	}
	if (b) {
		uint32_t h = addHandle(c, b);
		if (!h) return -ENOSPC;
		p->handle = h;
		return 0;
	}
import:;
	off_t size = lseek(p->fd, 0, SEEK_END);
	if (size <= 0) return -EINVAL;
	b = calloc(1, sizeof(*b));
	if (!b) return -ENOMEM;
	b->fd = fcntl(p->fd, F_DUPFD_CLOEXEC, 0);
	if (b->fd == -1) {
		free(b);
		return -errno;
	}
	b->dev = st.st_dev;
	b->ino = st.st_ino;
	b->size = (uint64_t)size;
	b->foreign = 1;
	uint32_t h = addHandle(c, b);
	if (!h) {
		closeFd(b->fd);
		free(b);
		return -ENOSPC;
	}
	p->handle = h;
	return 0;
}

static int supportedFormat(uint32_t format) {
	return format == DRM_FORMAT_XRGB8888 || format == DRM_FORMAT_ARGB8888 || format == DRM_FORMAT_XBGR8888
		|| format == DRM_FORMAT_ABGR8888;
}

static const uint32_t formats[] = {DRM_FORMAT_XRGB8888, DRM_FORMAT_ARGB8888, DRM_FORMAT_XBGR8888, DRM_FORMAT_ABGR8888};

static int addFb(int fd, Card *c, uint32_t width, uint32_t height, uint32_t format, uint32_t handle, uint32_t pitch,
	uint32_t offset, uint32_t *id) {
	if (!supportedFormat(format)) return -EINVAL;
	Buffer *b = bufferOf(c, handle);
	if (!b) return -ENOENT;
	if (!width || !height || pitch < width * 4 || (uint64_t)offset + (uint64_t)pitch * height > b->size) return -EINVAL;
	int slot = -1;
	for (int i = 0; i < MAX_FBS; i++) {
		if (!c->fbs[i].buffer) {
			slot = i;
			break;
		}
	}
	if (slot < 0) return -ENOSPC;
	Message m = {.type = MSG_BUFFER, .fb = FIRST_FB + (uint32_t)slot, .width = width, .height = height,
		.pitch = pitch, .format = format, .offset = offset};
	if (b->foreign && !b->copy) {
		/* Mapped once; its copy is what LinDeck shows. */
		void *map = (void *)syscall(SYS_mmap, NULL, (size_t)b->size, PROT_READ, MAP_SHARED, b->fd, 0);
		if (map == MAP_FAILED) return -EINVAL;
		Buffer *copy = spareCopy(b->size);
		if (!copy) {
			int e = 0;
			copy = newBuffer(c, b->size, &e);
			if (!copy) {
				syscall(SYS_munmap, map, (size_t)b->size);
				return -e;
			}
			copy->map = (void *)syscall(SYS_mmap, NULL, (size_t)copy->size, PROT_READ | PROT_WRITE, MAP_SHARED, copy->fd, 0);
			if (copy->map == MAP_FAILED) {
				copy->map = NULL;
				copy->refs = 1;
				releaseBuffer(copy);
				syscall(SYS_munmap, map, (size_t)b->size);
				return -ENOMEM;
			}
			copy->refs = 1;
		}
		b->map = map;
		b->copy = copy;
	}
	Buffer *shown = b->copy ? b->copy : b;
	if (c->buffers[0]) {
		const char *name = strrchr(shown->path, '/');
		if (!name) return -EINVAL;
		if (sendMessageNamed(fd, &m, -1, name + 1) != 0) return -EIO;
	} else if (sendMessage(fd, &m, shown->fd) != 0) {
		return -EIO;
	}
	Fb *f = &c->fbs[slot];
	f->width = width;
	f->height = height;
	f->pitch = pitch;
	f->format = format;
	f->offset = offset;
	f->handle = handle;
	f->buffer = b;
	b->refs++;
	*id = m.fb;
	return 0;
}

struct LindeckDmaBufSync {
	uint64_t flags;
};
#define LINDECK_DMA_BUF_IOCTL_SYNC _IOW('b', 0, struct LindeckDmaBufSync)
#define LINDECK_DMA_BUF_SYNC_READ 1
#define LINDECK_DMA_BUF_SYNC_END 4

static uint64_t nowNs(void);
static void startAgain(void);

/* Copies an imported buffer's framebuffer into its copy, once the GPU has finished writing it (a
 * DMA-BUF is readable then), with the CPU's caches coherent. */
static void copyImported(Card *c, uint32_t id) {
	Fb *f = fbOf(c, id);
	if (!f || !f->buffer->copy) return;
	Buffer *b = f->buffer;
	struct pollfd p = {.fd = b->fd, .events = POLLIN};
	poll(&p, 1, 100);
	struct LindeckDmaBufSync sync = {LINDECK_DMA_BUF_SYNC_READ};
	syscall(SYS_ioctl, b->fd, LINDECK_DMA_BUF_IOCTL_SYNC, &sync);
	size_t length = (size_t)f->pitch * f->height;
	if ((uint64_t)f->offset + length <= b->size) {
		memcpy((char *)b->copy->map + f->offset, (const char *)b->map + f->offset, length);
	}
	sync.flags = LINDECK_DMA_BUF_SYNC_READ | LINDECK_DMA_BUF_SYNC_END;
	syscall(SYS_ioctl, b->fd, LINDECK_DMA_BUF_IOCTL_SYNC, &sync);
}

/* A framebuffer goes on the screen. Lock held. */
static void scanout(Card *c, uint32_t id) {
	copyImported(c, id);
	c->shownAt = nowNs();
	startAgain();
}

#define AGAIN_NS 100000000ull

/* The thread that copies again: AGAIN_NS after a framebuffer was shown, while it is on the screen. */
static void *again(void *unused) {
	(void)unused;
	for (;;) {
		struct timespec t = {0, 50000000};
		nanosleep(&t, NULL);
		pthread_mutex_lock(&lock);
		uint64_t now = nowNs();
		for (Card *c = cards; c; c = c->next) {
			if (!c->shownAt || now - c->shownAt < AGAIN_NS) continue;
			c->shownAt = 0;
			if (!c->crtcFb || !fbOf(c, c->crtcFb)) continue;
			/* The descriptor may have been closed, and its number taken by another file since. */
			if (cardsByFd[c->lastFd] != c || cardOf(c->lastFd) != c) continue;
			copyImported(c, c->crtcFb);
			Message m = {.type = MSG_DAMAGE, .fb = c->crtcFb};
			sendMessage(c->lastFd, &m, -1);
		}
		pthread_mutex_unlock(&lock);
	}
	return NULL;
}

static void startAgain(void) {
	static int started;
	if (started) return;
	started = 1;
	pthread_attr_t attr;
	pthread_attr_init(&attr);
	pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
	pthread_t thread;
	if (pthread_create(&thread, &attr, again, NULL) != 0) started = 0;
	pthread_attr_destroy(&attr);
}

static int removeFb(int fd, Card *c, uint32_t id) {
	Fb *f = fbOf(c, id);
	if (!f) return -ENOENT;
	if (c->crtcFb == id) {
		/* As the kernel: removing the framebuffer on the screen turns the CRTC off. */
		c->crtcFb = 0;
		show(fd, c, 0, 0, 0);
	}
	Message m = {.type = MSG_REMOVE, .fb = id};
	sendMessage(fd, &m, -1);
	releaseBuffer(f->buffer);
	f->buffer = NULL;
	return 0;
}

/* ---- Properties ---- */

typedef struct {
	uint32_t id;
	const char *name;
	uint32_t flags;
	int count; /* enum values, or 2 for a range */
	struct {
		uint64_t value;
		const char *name;
	} values[4];
} Property;

static const Property properties[] = {
	{PROP_TYPE, "type", DRM_MODE_PROP_ENUM | DRM_MODE_PROP_IMMUTABLE, 3,
		{{PLANE_TYPE_OVERLAY, "Overlay"}, {PLANE_TYPE_PRIMARY, "Primary"}, {PLANE_TYPE_CURSOR, "Cursor"}, {0, NULL}}},
	{PROP_DPMS, "DPMS", DRM_MODE_PROP_ENUM, 4,
		{{DPMS_ON, "On"}, {DPMS_STANDBY, "Standby"}, {DPMS_SUSPEND, "Suspend"},
			{DPMS_OFF, "Off"}}},
	{PROP_NON_DESKTOP, "non-desktop", DRM_MODE_PROP_RANGE | DRM_MODE_PROP_IMMUTABLE, 2, {{0, NULL}, {1, NULL}, {0, NULL}, {0, NULL}}},
	{PROP_LINK_STATUS, "link-status", DRM_MODE_PROP_ENUM, 2,
		{{LINK_GOOD, "Good"}, {LINK_BAD, "Bad"}, {0, NULL}, {0, NULL}}},
};

static const Property *propertyOf(uint32_t id) {
	for (size_t i = 0; i < sizeof(properties) / sizeof(properties[0]); i++) {
		if (properties[i].id == id) return &properties[i];
	}
	return NULL;
}

static int getProperty(struct drm_mode_get_property *g) {
	const Property *p = propertyOf(g->prop_id);
	if (!p) return -ENOENT;
	snprintf(g->name, sizeof(g->name), "%s", p->name);
	g->flags = p->flags;
	int isEnum = p->flags & DRM_MODE_PROP_ENUM;
	if (g->count_values >= (uint32_t)p->count && g->values_ptr) {
		uint64_t *values = (uint64_t *)(uintptr_t)g->values_ptr;
		for (int i = 0; i < p->count; i++) values[i] = p->values[i].value;
	}
	g->count_values = (uint32_t)p->count;
	if (isEnum) {
		if (g->count_enum_blobs >= (uint32_t)p->count && g->enum_blob_ptr) {
			struct drm_mode_property_enum *e = (struct drm_mode_property_enum *)(uintptr_t)g->enum_blob_ptr;
			for (int i = 0; i < p->count; i++) {
				e[i].value = p->values[i].value;
				snprintf(e[i].name, sizeof(e[i].name), "%s", p->values[i].name);
			}
		}
		g->count_enum_blobs = (uint32_t)p->count;
	} else {
		g->count_enum_blobs = 0;
	}
	return 0;
}

/* The properties of an object and their values; -1 if there's no such object. */
static int objectProperties(Card *c, uint32_t id, uint32_t type, uint32_t *ids, uint64_t *values) {
	if (id == PLANE_ID && (type == DRM_MODE_OBJECT_PLANE || type == DRM_MODE_OBJECT_ANY)) {
		ids[0] = PROP_TYPE;
		values[0] = PLANE_TYPE_PRIMARY;
		return 1;
	}
	if (id == CONNECTOR_ID && (type == DRM_MODE_OBJECT_CONNECTOR || type == DRM_MODE_OBJECT_ANY)) {
		ids[0] = PROP_DPMS;
		values[0] = c->dpms;
		ids[1] = PROP_NON_DESKTOP;
		values[1] = 0;
		ids[2] = PROP_LINK_STATUS;
		values[2] = LINK_GOOD;
		return 3;
	}
	if ((id == CRTC_ID && (type == DRM_MODE_OBJECT_CRTC || type == DRM_MODE_OBJECT_ANY))
		|| (id == ENCODER_ID && (type == DRM_MODE_OBJECT_ENCODER || type == DRM_MODE_OBJECT_ANY))) {
		return 0;
	}
	if (fbOf(c, id) && (type == DRM_MODE_OBJECT_FB || type == DRM_MODE_OBJECT_ANY)) return 0;
	return -1;
}

static int setDpms(int fd, Card *c, uint64_t value) {
	if (value > DPMS_OFF) return -EINVAL;
	uint64_t was = c->dpms;
	c->dpms = value;
	if ((was == DPMS_ON) != (value == DPMS_ON) && c->crtcFb) show(fd, c, c->crtcFb, 0, 0);
	return 0;
}

/* ---- ioctl ---- */

static int copyText(char *to, __kernel_size_t *length, const char *text) {
	size_t n = strlen(text);
	if (to && *length) memcpy(to, text, n < *length ? n : *length);
	*length = n;
	return 0;
}

static uint64_t nowNs(void) {
	struct timespec t;
	clock_gettime(CLOCK_MONOTONIC, &t);
	return (uint64_t)t.tv_sec * 1000000000ull + (uint64_t)t.tv_nsec;
}

static int handle(int fd, Card *c, unsigned int nr, void *a) {
	switch (nr) {
		case _IOC_NR(DRM_IOCTL_VERSION): {
			struct drm_version *v = a;
			v->version_major = 1;
			v->version_minor = 0;
			v->version_patchlevel = 0;
			copyText(v->name, &v->name_len, "lindeck");
			copyText(v->date, &v->date_len, "20261211");
			copyText(v->desc, &v->desc_len, "LinDeck display");
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_GET_UNIQUE): {
			struct drm_unique *u = a;
			u->unique_len = 0;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_GET_MAGIC):
			((struct drm_auth *)a)->magic = 0x4c44;
			return 0;
		case _IOC_NR(DRM_IOCTL_AUTH_MAGIC):
			/* Every descriptor is master: magic 0 is invalid, as for a master (drmIsMaster). */
			return ((struct drm_auth *)a)->magic ? 0 : -EINVAL;
		case _IOC_NR(DRM_IOCTL_SET_MASTER):
		case _IOC_NR(DRM_IOCTL_DROP_MASTER):
		case _IOC_NR(DRM_IOCTL_MODESET_CTL):
			return 0;
		case _IOC_NR(DRM_IOCTL_GET_CAP): {
			struct drm_get_cap *g = a;
			switch (g->capability) {
				case DRM_CAP_DUMB_BUFFER: g->value = 1; return 0;
				case DRM_CAP_VBLANK_HIGH_CRTC: g->value = 1; return 0;
				case DRM_CAP_DUMB_PREFERRED_DEPTH: g->value = 24; return 0;
				case DRM_CAP_DUMB_PREFER_SHADOW: g->value = 0; return 0;
				case DRM_CAP_PRIME: g->value = DRM_PRIME_CAP_IMPORT | DRM_PRIME_CAP_EXPORT; return 0;
				case DRM_CAP_TIMESTAMP_MONOTONIC: g->value = 1; return 0;
				case DRM_CAP_ASYNC_PAGE_FLIP: g->value = 0; return 0;
				case DRM_CAP_CURSOR_WIDTH: g->value = 64; return 0;
				case DRM_CAP_CURSOR_HEIGHT: g->value = 64; return 0;
				case DRM_CAP_ADDFB2_MODIFIERS: g->value = 0; return 0;
				case DRM_CAP_PAGE_FLIP_TARGET: g->value = 0; return 0;
				case DRM_CAP_CRTC_IN_VBLANK_EVENT: g->value = 1; return 0;
				case DRM_CAP_SYNCOBJ: g->value = 0; return 0;
				case DRM_CAP_SYNCOBJ_TIMELINE: g->value = 0; return 0;
				default: return -EINVAL;
			}
		}
		case _IOC_NR(DRM_IOCTL_SET_CLIENT_CAP): {
			struct drm_set_client_cap *s = a;
			switch (s->capability) {
				case DRM_CLIENT_CAP_STEREO_3D:
				case DRM_CLIENT_CAP_ASPECT_RATIO:
					return 0;
				case DRM_CLIENT_CAP_UNIVERSAL_PLANES:
					c->universal = s->value != 0;
					return 0;
				case DRM_CLIENT_CAP_ATOMIC:
					/* A driver without atomic modesetting. */
					return -EOPNOTSUPP;
				default:
					return -EINVAL;
			}
		}
		case _IOC_NR(DRM_IOCTL_GEM_CLOSE):
			return closeHandle(c, ((struct drm_gem_close *)a)->handle);
		case _IOC_NR(DRM_IOCTL_PRIME_HANDLE_TO_FD):
			return primeToFd(c, a);
		case _IOC_NR(DRM_IOCTL_PRIME_FD_TO_HANDLE):
			return primeToHandle(c, a);
		case _IOC_NR(DRM_IOCTL_WAIT_VBLANK): {
			union drm_wait_vblank *w = a;
			if (w->request.type & (_DRM_VBLANK_EVENT | _DRM_VBLANK_SIGNAL)) return -EINVAL;
			uint64_t period = 1000000000ull / c->refresh, now = nowNs();
			uint64_t sequence = now / period;
			uint64_t target = (w->request.type & _DRM_VBLANK_RELATIVE) ? sequence + w->request.sequence
				: w->request.sequence;
			if (target > sequence && target - sequence < 1000) {
				uint64_t until = target * period;
				struct timespec t = {(time_t)(until / 1000000000ull), (long)(until % 1000000000ull)};
				while (clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &t, NULL) == EINTR) {
				}
				sequence = target;
			}
			uint64_t at = sequence * period;
			w->reply.sequence = (unsigned int)sequence;
			w->reply.tval_sec = (long)(at / 1000000000ull);
			w->reply.tval_usec = (long)(at % 1000000000ull / 1000);
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_CRTC_GET_SEQUENCE): {
			struct drm_crtc_get_sequence *s = a;
			if (s->crtc_id != CRTC_ID) return -ENOENT;
			uint64_t period = 1000000000ull / c->refresh, now = nowNs();
			s->active = c->crtcFb != 0;
			s->sequence = now / period;
			s->sequence_ns = (int64_t)(s->sequence * period);
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETRESOURCES): {
			struct drm_mode_card_res *r = a;
			if (r->count_crtcs >= 1 && r->crtc_id_ptr) *(uint32_t *)(uintptr_t)r->crtc_id_ptr = CRTC_ID;
			if (r->count_encoders >= 1 && r->encoder_id_ptr) *(uint32_t *)(uintptr_t)r->encoder_id_ptr = ENCODER_ID;
			if (r->count_connectors >= 1 && r->connector_id_ptr)
				*(uint32_t *)(uintptr_t)r->connector_id_ptr = CONNECTOR_ID;
			r->count_fbs = 0;
			r->count_crtcs = r->count_encoders = r->count_connectors = 1;
			r->min_width = r->min_height = 1;
			r->max_width = r->max_height = 8192;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETCRTC): {
			struct drm_mode_crtc *k = a;
			if (k->crtc_id != CRTC_ID) return -ENOENT;
			k->fb_id = c->crtcFb;
			k->x = k->y = 0;
			k->gamma_size = 0;
			k->mode_valid = c->crtcFb != 0;
			if (k->mode_valid) modeOf(c, &k->mode);
			else memset(&k->mode, 0, sizeof(k->mode));
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_SETCRTC): {
			struct drm_mode_crtc *k = a;
			if (k->crtc_id != CRTC_ID) return -ENOENT;
			uint32_t fb = k->fb_id;
			if (!k->mode_valid || fb == 0) {
				c->crtcFb = 0;
				return show(fd, c, 0, 0, 0) ? -EIO : 0;
			}
			if (fb == (uint32_t)-1) fb = c->crtcFb;
			Fb *f = fbOf(c, fb);
			if (!f) return -ENOENT;
			if (k->mode.hdisplay != c->width || k->mode.vdisplay != c->height) return -EINVAL;
			if (k->count_connectors > 1) return -EINVAL;
			if (k->count_connectors == 1 && k->set_connectors_ptr
				&& *(uint32_t *)(uintptr_t)k->set_connectors_ptr != CONNECTOR_ID) {
				return -ENOENT;
			}
			if (f->width < c->width || f->height < c->height) return -ENOSPC;
			c->crtcFb = fb;
			scanout(c, fb);
			return show(fd, c, fb, 0, 0) ? -EIO : 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_PAGE_FLIP): {
			struct drm_mode_crtc_page_flip *p = a;
			if (p->crtc_id != CRTC_ID) return -ENOENT;
			if (p->flags & ~DRM_MODE_PAGE_FLIP_EVENT) return -EINVAL;
			if (!c->crtcFb) return -EINVAL;
			Fb *f = fbOf(c, p->fb_id);
			if (!f) return -ENOENT;
			if (f->width < c->width || f->height < c->height) return -ENOSPC;
			c->crtcFb = p->fb_id;
			scanout(c, p->fb_id);
			uint32_t flags = (p->flags & DRM_MODE_PAGE_FLIP_EVENT) ? SHOW_EVENT : 0;
			/* The event comes from LinDeck even while the display is off. */
			Message m = {.type = MSG_SHOW, .fb = c->dpms == DPMS_ON ? p->fb_id : 0, .flags = flags,
				.userData = p->user_data};
			return sendMessage(fd, &m, -1) ? -EIO : 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETENCODER): {
			struct drm_mode_get_encoder *e = a;
			if (e->encoder_id != ENCODER_ID) return -ENOENT;
			e->encoder_type = DRM_MODE_ENCODER_VIRTUAL;
			e->crtc_id = c->crtcFb ? CRTC_ID : 0;
			e->possible_crtcs = 1;
			e->possible_clones = 0;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETCONNECTOR): {
			struct drm_mode_get_connector *g = a;
			if (g->connector_id != CONNECTOR_ID) return -ENOENT;
			uint32_t ids[4];
			uint64_t values[4];
			int count = objectProperties(c, CONNECTOR_ID, DRM_MODE_OBJECT_CONNECTOR, ids, values);
			if (g->count_modes >= 1 && g->modes_ptr) modeOf(c, (struct drm_mode_modeinfo *)(uintptr_t)g->modes_ptr);
			if (g->count_encoders >= 1 && g->encoders_ptr) *(uint32_t *)(uintptr_t)g->encoders_ptr = ENCODER_ID;
			if (g->count_props >= (uint32_t)count && g->props_ptr && g->prop_values_ptr) {
				memcpy((void *)(uintptr_t)g->props_ptr, ids, sizeof(uint32_t) * (size_t)count);
				memcpy((void *)(uintptr_t)g->prop_values_ptr, values, sizeof(uint64_t) * (size_t)count);
			}
			g->count_modes = 1;
			g->count_encoders = 1;
			g->count_props = (uint32_t)count;
			g->encoder_id = c->crtcFb ? ENCODER_ID : 0;
			g->connector_type = DRM_MODE_CONNECTOR_VIRTUAL;
			g->connector_type_id = 1;
			g->connection = 1; /* connected */
			g->mm_width = c->mmWidth;
			g->mm_height = c->mmHeight;
			g->subpixel = SUBPIXEL_UNKNOWN;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETPROPERTY):
			return getProperty(a);
		case _IOC_NR(DRM_IOCTL_MODE_SETPROPERTY): {
			struct drm_mode_connector_set_property *s = a;
			if (s->connector_id != CONNECTOR_ID) return -ENOENT;
			if (s->prop_id == PROP_DPMS) return setDpms(fd, c, s->value);
			if (s->prop_id == PROP_LINK_STATUS) return 0;
			return -EINVAL;
		}
		case _IOC_NR(DRM_IOCTL_MODE_OBJ_GETPROPERTIES): {
			struct drm_mode_obj_get_properties *g = a;
			uint32_t ids[4];
			uint64_t values[4];
			int count = objectProperties(c, g->obj_id, g->obj_type, ids, values);
			if (count < 0) return -ENOENT;
			if (g->count_props >= (uint32_t)count && g->props_ptr && g->prop_values_ptr) {
				memcpy((void *)(uintptr_t)g->props_ptr, ids, sizeof(uint32_t) * (size_t)count);
				memcpy((void *)(uintptr_t)g->prop_values_ptr, values, sizeof(uint64_t) * (size_t)count);
			}
			g->count_props = (uint32_t)count;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_OBJ_SETPROPERTY): {
			struct drm_mode_obj_set_property *s = a;
			if (s->obj_id == CONNECTOR_ID && s->prop_id == PROP_DPMS) return setDpms(fd, c, s->value);
			if (s->obj_id == CONNECTOR_ID && s->prop_id == PROP_LINK_STATUS) return 0;
			return -EINVAL;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETPLANERESOURCES): {
			struct drm_mode_get_plane_res *r = a;
			/* Without universal planes, the primary plane isn't listed: only overlays are. */
			uint32_t count = c->universal ? 1 : 0;
			if (count && r->count_planes >= count && r->plane_id_ptr) *(uint32_t *)(uintptr_t)r->plane_id_ptr = PLANE_ID;
			r->count_planes = count;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETPLANE): {
			struct drm_mode_get_plane *p = a;
			if (p->plane_id != PLANE_ID) return -ENOENT;
			uint32_t count = sizeof(formats) / sizeof(formats[0]);
			if (p->count_format_types >= count && p->format_type_ptr)
				memcpy((void *)(uintptr_t)p->format_type_ptr, formats, sizeof(formats));
			p->count_format_types = count;
			p->crtc_id = c->crtcFb ? CRTC_ID : 0;
			p->fb_id = c->crtcFb;
			p->possible_crtcs = 1;
			p->gamma_size = 0;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_CREATE_DUMB):
			return createDumb(c, a);
		case _IOC_NR(DRM_IOCTL_MODE_MAP_DUMB): {
			struct drm_mode_map_dumb *m = a;
			if (!bufferOf(c, m->handle)) return -ENOENT;
			m->offset = (uint64_t)m->handle << 32;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_DESTROY_DUMB):
			return closeHandle(c, ((struct drm_mode_destroy_dumb *)a)->handle);
		case _IOC_NR(DRM_IOCTL_MODE_ADDFB): {
			struct drm_mode_fb_cmd *f = a;
			uint32_t format;
			if (f->bpp == 32 && f->depth == 24) format = DRM_FORMAT_XRGB8888;
			else if (f->bpp == 32 && f->depth == 32) format = DRM_FORMAT_ARGB8888;
			else return -EINVAL;
			return addFb(fd, c, f->width, f->height, format, f->handle, f->pitch, 0, &f->fb_id);
		}
		case _IOC_NR(DRM_IOCTL_MODE_ADDFB2): {
			struct drm_mode_fb_cmd2 *f = a;
			if ((f->flags & DRM_MODE_FB_MODIFIERS) && f->modifier[0] != DRM_FORMAT_MOD_LINEAR) return -EINVAL;
			if (f->flags & ~DRM_MODE_FB_MODIFIERS) return -EINVAL;
			return addFb(fd, c, f->width, f->height, f->pixel_format, f->handles[0], f->pitches[0], f->offsets[0],
				&f->fb_id);
		}
		case _IOC_NR(DRM_IOCTL_MODE_RMFB):
			return removeFb(fd, c, *(unsigned int *)a);
		case _IOC_NR(DRM_IOCTL_MODE_GETFB): {
			struct drm_mode_fb_cmd *f = a;
			Fb *b = fbOf(c, f->fb_id);
			if (!b) return -ENOENT;
			f->width = b->width;
			f->height = b->height;
			f->pitch = b->pitch;
			f->bpp = 32;
			f->depth = b->format == DRM_FORMAT_ARGB8888 || b->format == DRM_FORMAT_ABGR8888 ? 32 : 24;
			f->handle = 0;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETFB2): {
			struct drm_mode_fb_cmd2 *f = a;
			Fb *b = fbOf(c, f->fb_id);
			if (!b) return -ENOENT;
			f->width = b->width;
			f->height = b->height;
			f->pixel_format = b->format;
			f->flags = 0;
			memset(f->handles, 0, sizeof(f->handles));
			memset(f->pitches, 0, sizeof(f->pitches));
			memset(f->offsets, 0, sizeof(f->offsets));
			memset(f->modifier, 0, sizeof(f->modifier));
			f->pitches[0] = b->pitch;
			f->offsets[0] = b->offset;
			return 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_DIRTYFB): {
			struct drm_mode_fb_dirty_cmd *d = a;
			if (!fbOf(c, d->fb_id)) return -ENOENT;
			scanout(c, d->fb_id);
			Message m = {.type = MSG_DAMAGE, .fb = d->fb_id};
			return sendMessage(fd, &m, -1) ? -EIO : 0;
		}
		case _IOC_NR(DRM_IOCTL_MODE_GETGAMMA):
		case _IOC_NR(DRM_IOCTL_MODE_SETGAMMA):
			return -EINVAL;
		case _IOC_NR(DRM_IOCTL_MODE_CURSOR):
		case _IOC_NR(DRM_IOCTL_MODE_CURSOR2): {
			/* No cursor plane: compositors draw the pointer. Hiding the cursor and moving it succeed. */
			struct drm_mode_cursor *k = a;
			if (k->crtc_id != CRTC_ID) return -ENOENT;
			return (k->flags & DRM_MODE_CURSOR_BO) && k->handle ? -ENXIO : 0;
		}
		default:
			/* SETPLANE, ATOMIC, property blobs, leases, syncobjs. */
			return -EINVAL;
	}
}

int drmIoctl(int fd, unsigned long request, void *argument) {
	if (fd < 0 || fd >= MAX_FDS) return -2;
	pthread_mutex_lock(&lock);
	Card *c = cardOf(fd);
	if (!c) {
		pthread_mutex_unlock(&lock);
		return -2;
	}
	c->lastFd = fd;
	int r = handle(fd, c, _IOC_NR(request), argument);
	pthread_mutex_unlock(&lock);
	if (r < 0) {
		errno = -r;
		return -1;
	}
	return r;
}

void drmReadEvents(int fd, void *buffer, ssize_t r) {
	if (r < (ssize_t)sizeof(struct drm_event) || fd < 0 || fd >= MAX_FDS
		|| !__atomic_load_n(&cardsByFd[fd], __ATOMIC_RELAXED)) {
		return;
	}
	struct timespec now;
	clock_gettime(CLOCK_MONOTONIC, &now);
	char *p = buffer, *end = p + r;
	while (p + sizeof(struct drm_event) <= end) {
		struct drm_event e;
		memcpy(&e, p, sizeof(e));
		if (e.length < sizeof(e) || p + e.length > end) break;
		if ((e.type == DRM_EVENT_FLIP_COMPLETE || e.type == DRM_EVENT_VBLANK) && e.length >= sizeof(struct drm_event_vblank)) {
			struct drm_event_vblank v;
			memcpy(&v, p, sizeof(v));
			v.tv_sec = (uint32_t)now.tv_sec;
			v.tv_usec = (uint32_t)(now.tv_nsec / 1000);
			memcpy(p, &v, sizeof(v));
		}
		p += e.length;
	}
}

/* ---- mmap of dumb buffers ---- */

/* A duplicate of the memfd for an mmap of the device at offset, or -1. */
static int bufferForMap(int fd, off_t offset) {
	if (fd < 0 || !__atomic_load_n(&cardCount, __ATOMIC_RELAXED)) return -1;
	pthread_mutex_lock(&lock);
	int r = -1;
	Card *c = cardOf(fd);
	if (c) {
		Buffer *b = bufferOf(c, (uint32_t)((uint64_t)offset >> 32));
		r = b ? fcntl(b->fd, F_DUPFD_CLOEXEC, 0) : -2;
	}
	pthread_mutex_unlock(&lock);
	return r;
}

#define MMAP_HOOK(name) \
	EXPORT void *name(void *address, size_t length, int prot, int flags, int fd, off_t offset) { \
		static MmapFn real; \
		if (!real) real = (MmapFn)dlsym(RTLD_NEXT, #name); \
		int memfd = bufferForMap(fd, offset); \
		if (memfd == -2) { \
			errno = EINVAL; \
			return MAP_FAILED; \
		} \
		if (memfd < 0) return real(address, length, prot, flags, fd, offset); \
		void *p = real(address, length, prot, flags, memfd, offset & 0xffffffff); \
		closeFd(memfd); \
		return p; \
	}

MMAP_HOOK(mmap)
MMAP_HOOK(mmap64)

/* ---- sysfs ----
 *
 * The sysfs folders of LinDeck's display and input devices are folders of the app that proot (or
 * gVisor) shows in /sys. libudev (systemd 256 and later) refuses a device whose folder isn't on a
 * sysfs file system: statfs and fstatfs report sysfs for those folders. The rest of /sys, cgroups
 * among it, is left as it is.
 */

#include <sys/vfs.h>

#define SYSFS_MAGIC 0x62656572

typedef int (*StatfsFn)(const char *, struct statfs *);
typedef int (*FstatfsFn)(int, struct statfs *);

static int inSys(const char *path) {
	static const char *const seat[] = {"/sys/devices/lindeck", "/sys/devices/virtual/input", "/sys/class/drm",
		"/sys/class/input", "/sys/dev/char"};
	if (!path) return 0;
	for (size_t i = 0; i < sizeof(seat) / sizeof(seat[0]); i++) {
		size_t n = strlen(seat[i]);
		if (strncmp(path, seat[i], n) == 0 && (path[n] == 0 || path[n] == '/')) return 1;
	}
	return 0;
}

static int fdInSys(int fd) {
	char link[32], path[PATH_MAX];
	snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
	ssize_t n = readlink(link, path, sizeof(path) - 1);
	if (n <= 0) return 0;
	path[n] = 0;
	return inSys(path);
}

#define STATFS_HOOK(name, type) \
	EXPORT int name(const char *path, type *st) { \
		static StatfsFn real; \
		if (!real) real = (StatfsFn)dlsym(RTLD_NEXT, #name); \
		int r = real(path, (struct statfs *)st); \
		if (r == 0 && st->f_type != SYSFS_MAGIC && inSys(path)) st->f_type = SYSFS_MAGIC; \
		return r; \
	}

#define FSTATFS_HOOK(name, type) \
	EXPORT int name(int fd, type *st) { \
		static FstatfsFn real; \
		if (!real) real = (FstatfsFn)dlsym(RTLD_NEXT, #name); \
		int r = real(fd, (struct statfs *)st); \
		if (r == 0 && st->f_type != SYSFS_MAGIC && fdInSys(fd)) st->f_type = SYSFS_MAGIC; \
		return r; \
	}

/* On arm64, struct statfs64 is struct statfs. */
STATFS_HOOK(statfs, struct statfs)
STATFS_HOOK(statfs64, struct statfs64)
FSTATFS_HOOK(fstatfs, struct statfs)
FSTATFS_HOOK(fstatfs64, struct statfs64)
