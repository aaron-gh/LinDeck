/* Stand-in for Samba's lib/replace for a talloc build against Android's bionic. */
#ifndef LINDECK_TALLOC_REPLACE_H
#define LINDECK_TALLOC_REPLACE_H

#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#define HAVE_GETAUXVAL 1
#define HAVE_SYS_AUXV_H 1
#define HAVE_INTPTR_T 1
#define HAVE_VA_COPY 1

#define TALLOC_BUILD_VERSION_MAJOR 2
#define TALLOC_BUILD_VERSION_MINOR 4
#define TALLOC_BUILD_VERSION_RELEASE 4

#include <stdarg.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <unistd.h>
#include <errno.h>
#include <limits.h>
#include <sys/types.h>

#ifndef _PUBLIC_
#define _PUBLIC_ __attribute__((visibility("default")))
#endif
#ifndef PRINTF_ATTRIBUTE
#define PRINTF_ATTRIBUTE(a1, a2) __attribute__((format(__printf__, a1, a2)))
#endif
#ifndef MIN
#define MIN(a, b) ((a) < (b) ? (a) : (b))
#endif
#ifndef MAX
#define MAX(a, b) ((a) > (b) ? (a) : (b))
#endif

/* lib/replace's memset_s fallback: a memset the compiler keeps. */
static inline int memset_s(void *dest, size_t destsz, int ch, size_t count)
{
	if (dest == NULL) return EINVAL;
	if (count > destsz) count = destsz;
	memset(dest, ch, count);
	__asm__ __volatile__("" : : "r"(dest) : "memory");
	return 0;
}

#endif
