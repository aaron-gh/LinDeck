/* Shared by lindeck-hid.c and lindeck-evdev.c (liblindeck-hid.so). */
#ifndef LINDECK_EVDEV_H
#define LINDECK_EVDEV_H
#include <sys/stat.h>
#include <sys/types.h>

/* fstat without this library's changes (lindeck-hid.c). */
int lindeckRealFstat(int fd, struct stat *st);
/* fstat's changes for LinDeck's devices (lindeck-hid.c). */
void lindeckAsDevice(int fd, struct stat *st);

/* -2 when the path isn't one of LinDeck's game controllers; otherwise as open(). */
int evdevOpen(const char *path, int flags);
/* Whether fd is a connection to one of LinDeck's game controllers. */
int evdevHas(int fd);
void evdevClose(int fd);
ssize_t evdevRead(int fd, void *buffer, size_t size);
ssize_t evdevWrite(int fd, const void *buffer, size_t size);
/* -2 when fd isn't a game controller; otherwise as ioctl(). */
int evdevIoctl(int fd, unsigned long request, void *argument);
void evdevAsDevice(int fd, struct stat *st);
/* newFd is a duplicate of oldFd (dup, dup2, dup3, fcntl F_DUPFD). */
void evdevDup(int oldFd, int newFd);

#endif
