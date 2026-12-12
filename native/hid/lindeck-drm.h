/* Shared by lindeck-hid.c, lindeck-evdev.c and lindeck-drm.c (liblindeck-hid.so). */
#ifndef LINDECK_DRM_H
#define LINDECK_DRM_H
#include <sys/stat.h>
#include <sys/types.h>

/* -2 when the path isn't LinDeck's display; otherwise as open(). */
int drmOpen(const char *path, int flags);
/* -2 when fd isn't LinDeck's display; otherwise as ioctl(). */
int drmIoctl(int fd, unsigned long request, void *argument);
void drmClose(int fd);
/* fstat of a descriptor of the display: a DRM character device. */
void drmAsDevice(int fd, struct stat *st);
/* After read() of fd returned r bytes into buffer: page flip events get this process's time. */
void drmReadEvents(int fd, void *buffer, ssize_t r);
/* stat of /dev/dri/card0: a DRM character device. */
int drmAsNode(const char *path, struct stat *st);

#endif
