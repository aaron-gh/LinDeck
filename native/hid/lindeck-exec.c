/*
 * Executable copies of written file pages, part of liblindeck-hid.so.
 *
 * Android's SELinux policy denies apps "execmod": PROT_EXEC on a private file mapping whose pages
 * have been written. Wine maps each Windows DLL and program from its file, applies relocations, then
 * makes the code executable, which fails ("noexec filesystem?"). When mprotect fails with EACCES
 * for PROT_EXEC on private mappings, the pages are copied to a memfd that replaces them at the same
 * address with the protection asked for. Memory of a memfd may be executable.
 *
 * DroidDeck's noexec.c (GPL-3.0-or-later) takes the same approach for Wine on Android.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

#define EXPORT __attribute__((visibility("default")))
#define MAX_SPANS 64

typedef int (*MprotectFn)(void *, size_t, int);
static MprotectFn realMprotect;
static pthread_mutex_t copyLock = PTHREAD_MUTEX_INITIALIZER;

typedef struct {
	uintptr_t start, end;
	int prot;
} Span;

/* The mappings covering [start, end), from /proc/self/maps; 0 if a part isn't mapped, a mapping is
 * shared, or there are too many. */
static int privateSpans(uintptr_t start, uintptr_t end, Span *spans) {
	int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
	if (fd == -1) return 0;
	char buffer[8192];
	size_t used = 0;
	int count = 0;
	uintptr_t covered = start;
	for (;;) {
		ssize_t n = read(fd, buffer + used, sizeof(buffer) - 1 - used);
		if (n < 0 && errno == EINTR) continue;
		if (n <= 0) break;
		used += (size_t)n;
		buffer[used] = 0;
		char *line = buffer, *newline;
		while ((newline = strchr(line, '\n'))) {
			*newline = 0;
			char *p = line;
			uintptr_t lo = strtoull(p, &p, 16);
			uintptr_t hi = *p == '-' ? strtoull(p + 1, &p, 16) : 0;
			line = newline + 1;
			if (*p != ' ' || strlen(p) < 5 || hi <= covered) continue;
			if (lo >= end) {
				close(fd);
				return 0;
			}
			if (lo > covered || p[4] != 'p' || count == MAX_SPANS) {
				close(fd);
				return 0;
			}
			spans[count].start = covered;
			spans[count].end = hi < end ? hi : end;
			spans[count].prot = (p[1] == 'r' ? PROT_READ : 0) | (p[2] == 'w' ? PROT_WRITE : 0) | (p[3] == 'x' ? PROT_EXEC : 0);
			covered = spans[count++].end;
			if (covered >= end) {
				close(fd);
				return count;
			}
		}
		used = strlen(line);
		memmove(buffer, line, used);
	}
	close(fd);
	return 0;
}

static int copyToMemfd(uintptr_t start, uintptr_t end, int prot) {
	Span spans[MAX_SPANS];
	int count = privateSpans(start, end, spans);
	if (!count) return -1;
	size_t size = end - start;
	int fd = (int)syscall(SYS_memfd_create, "lindeck-exec", MFD_CLOEXEC);
	if (fd == -1) return -1;
	if (ftruncate(fd, (off_t)size) == -1) {
		close(fd);
		return -1;
	}
	char *copy = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
	if (copy == MAP_FAILED) {
		close(fd);
		return -1;
	}
	/* Pages that can't be read are made readable for the copy. */
	int i;
	for (i = 0; i < count; i++) {
		if (!(spans[i].prot & PROT_READ) &&
			realMprotect((void *)spans[i].start, spans[i].end - spans[i].start, spans[i].prot | PROT_READ) == -1) break;
	}
	int result = -1;
	if (i == count) {
		memcpy(copy, (void *)start, size);
		if (mmap((void *)start, size, prot, MAP_PRIVATE | MAP_FIXED, fd, 0) == (void *)start) result = 0;
	}
	if (result == -1) {
		for (int j = 0; j < i; j++) {
			if (!(spans[j].prot & PROT_READ)) realMprotect((void *)spans[j].start, spans[j].end - spans[j].start, spans[j].prot);
		}
	}
	munmap(copy, size);
	close(fd);
	return result;
}

EXPORT int mprotect(void *address, size_t length, int prot) {
	if (!realMprotect) realMprotect = (MprotectFn)dlsym(RTLD_NEXT, "mprotect");
	int r = realMprotect(address, length, prot);
	if (r == 0 || errno != EACCES || !(prot & PROT_EXEC) || length == 0) return r;
	uintptr_t page = (uintptr_t)sysconf(_SC_PAGESIZE);
	uintptr_t start = (uintptr_t)address, end = (start + length + page - 1) & ~(page - 1);
	if (start & (page - 1)) {
		errno = EINVAL;
		return -1;
	}
	pthread_mutex_lock(&copyLock);
	r = copyToMemfd(start, end, prot);
	pthread_mutex_unlock(&copyLock);
	if (r == -1) errno = EACCES;
	return r;
}
