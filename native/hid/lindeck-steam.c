/*
 * Valve's Steam client under proot on Android (lindeck-steam, steam-setup.sh). Most of this applies
 * only to programs the Steam launcher starts (LINDECK_STEAM=1, inherited by Steam's helpers and
 * games). Ported in part from DroidDeck (tools/linuxfs/preload: webhelper.c, tracer.c, net.c),
 * GPL-3.0.
 *
 * - steamwebhelper (Chromium): the browser process gets --no-zygote --in-process-gpu: Chromium's
 *   zygote and GPU process don't start under proot. LINDECK_WEBHELPER_ARGS replaces the list.
 * - TracerPid: proot traces every process, so /proc/<pid>/status shows a tracer and Steam's tier0
 *   traps into the "debugger" on a failed assertion. Status files read without it (not in the web
 *   helper: Chromium checks that its status descriptor is procfs).
 * - lsof: the client checks with `lsof -F ... -i TCP@127.0.0.1:PORT` that the peer of its IPC
 *   connections is its own child, and lsof can't read /proc/net/tcp in Android's app domain. Each
 *   loopback socket's owner is recorded at bind, connect and accept, and lsof's answer made from it.
 * - sched_setaffinity: Android refuses it to apps; Steam starts its web helper through
 *   `taskset 0x7c`, which then exits. A refused call succeeds without effect.
 */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <sched.h>
#include <spawn.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#include "lindeck-steam.h"

#define EXPORT __attribute__((visibility("default")))
#define REAL(name) \
	static __typeof__(name) *real_##name; \
	if (!real_##name) real_##name = (__typeof__(name) *)dlsym(RTLD_NEXT, #name)

extern char **environ;

static int steam(void) {
	static int on = -1;
	if (on < 0) {
		const char *v = getenv("LINDECK_STEAM");
		on = v && v[0] == '1';
	}
	return on;
}

int lindeckSteamProcess(void) {
	return steam();
}

int lindeckSteamGame(void) {
	const char *name = program_invocation_short_name;
	return steam() && strcmp(name, "steam") != 0 && strncmp(name, "steamwebhelper", 14) != 0 &&
		strcmp(name, "reaper") != 0 && strcmp(name, "steam-launch-wr") != 0;
}

static const char *base(const char *path) {
	const char *slash = path ? strrchr(path, '/') : NULL;
	return slash ? slash + 1 : path ? path : "";
}

/* ---- steamwebhelper's arguments ---- */

static char *const *webhelper_argv(const char *path, char *const argv[]) {
	if (!argv || strcmp(base(path), "steamwebhelper") != 0) return argv;
	int argc = 0;
	for (; argv[argc]; argc++)
		if (argc && strncmp(argv[argc], "--type=", 7) == 0) return argv; /* a child process */
	const char *spec = getenv("LINDECK_WEBHELPER_ARGS");
	if (!spec) spec = "--no-zygote --in-process-gpu --disable-features=AudioServiceOutOfProcess";
	char *tokens = strdup(spec);
	char **out = tokens ? calloc((size_t)argc + strlen(spec) / 2 + 2, sizeof *out) : NULL;
	if (!out) return argv;
	int n = 0;
	for (int i = 0; i < argc; i++) out[n++] = argv[i];
	char *save = NULL;
	for (char *t = strtok_r(tokens, " ", &save); t; t = strtok_r(NULL, " ", &save)) out[n++] = t;
	out[n] = NULL;
	return out;
}

/* ---- TracerPid ---- */

static int status_path(const char *p) {
	if (!p || strncmp(p, "/proc/", 6) != 0) return 0;
	p += 6;
	if (strncmp(p, "self/", 5) == 0) {
		p += 4;
	} else if (strncmp(p, "thread-self/", 12) == 0) {
		p += 11;
	} else {
		const char *s = p;
		while (*p >= '0' && *p <= '9') p++;
		if (p == s) return 0;
	}
	if (strncmp(p, "/task/", 6) == 0) {
		const char *s = p += 6;
		while (*p >= '0' && *p <= '9') p++;
		if (p == s) return 0;
	}
	return strcmp(p, "/status") == 0;
}

int lindeckSteamStatus(const char *path, int flags) {
	if (!steam() || (flags & O_ACCMODE) != O_RDONLY || !status_path(path) ||
		strcmp(program_invocation_short_name, "steamwebhelper") == 0)
		return -2;
	int saved = errno;
	int in = (int)syscall(SYS_openat, AT_FDCWD, path, O_RDONLY | O_CLOEXEC);
	if (in < 0) {
		errno = saved;
		return -2;
	}
	char text[16384];
	size_t len = 0;
	ssize_t n;
	while (len < sizeof text - 1 && (n = read(in, text + len, sizeof text - 1 - len)) > 0) len += (size_t)n;
	close(in);
	text[len] = 0;
	char *field = strstr(text, "\nTracerPid:\t");
	if (field) {
		char *value = field + 12, *end = strchr(value, '\n');
		if (end && end > value) {
			memmove(value + 1, end, strlen(end) + 1);
			*value = '0';
			len = strlen(text);
		}
	}
	int out = (int)syscall(SYS_memfd_create, "status", (flags & O_CLOEXEC) ? MFD_CLOEXEC : 0);
	if (out < 0 || write(out, text, len) != (ssize_t)len || lseek(out, 0, SEEK_SET) != 0) {
		if (out >= 0) close(out);
		errno = saved;
		return -2;
	}
	errno = saved;
	return out;
}

static FILE *status_file(const char *path, const char *mode) {
	if (!mode || mode[0] != 'r' || strchr(mode, '+')) return NULL;
	int fd = lindeckSteamStatus(path, O_RDONLY | (strchr(mode, 'e') ? O_CLOEXEC : 0));
	return fd >= 0 ? fdopen(fd, "r") : NULL;
}

EXPORT FILE *fopen(const char *path, const char *mode) {
	FILE *f = status_file(path, mode);
	if (f) return f;
	REAL(fopen);
	return real_fopen(path, mode);
}

EXPORT FILE *fopen64(const char *path, const char *mode) {
	FILE *f = status_file(path, mode);
	if (f) return f;
	REAL(fopen64);
	return real_fopen64(path, mode);
}

/* ---- lsof ---- */

static const char *net_dir(void) {
	static char dir[64];
	if (!dir[0]) {
		snprintf(dir, sizeof dir, "/tmp/.lindeck-steam-net-%d", (int)getuid());
		mkdir(dir, 0700);
	}
	return dir;
}

static unsigned port_of(const struct sockaddr_storage *ss, socklen_t len, int *loopback) {
	*loopback = 0;
	if (ss->ss_family == AF_INET && len >= sizeof(struct sockaddr_in)) {
		const struct sockaddr_in *in = (const void *)ss;
		*loopback = (ntohl(in->sin_addr.s_addr) >> 24) == 127;
		return ntohs(in->sin_port);
	}
	if (ss->ss_family == AF_INET6 && len >= sizeof(struct sockaddr_in6)) {
		const struct sockaddr_in6 *in6 = (const void *)ss;
		*loopback = IN6_IS_ADDR_LOOPBACK(&in6->sin6_addr) ||
			(IN6_IS_ADDR_V4MAPPED(&in6->sin6_addr) && in6->sin6_addr.s6_addr[12] == 127);
		return ntohs(in6->sin6_port);
	}
	return 0;
}

static void record(int fd) {
	if (!steam()) return;
	int saved = errno, loopback, peer_loopback;
	struct sockaddr_storage ss, ps;
	socklen_t len = sizeof ss, plen = sizeof ps;
	if (getsockname(fd, (struct sockaddr *)&ss, &len) == 0) {
		unsigned port = port_of(&ss, len, &loopback), peer = 0;
		if (loopback && port) {
			if (getpeername(fd, (struct sockaddr *)&ps, &plen) == 0) peer = port_of(&ps, plen, &peer_loopback);
			char path[96], tmp[128], line[96];
			snprintf(path, sizeof path, "%s/p%u", net_dir(), port);
			snprintf(tmp, sizeof tmp, "%s.%d.%d", path, (int)getpid(), fd);
			int n = snprintf(line, sizeof line, "%d %d %d %u\n", (int)getpid(), (int)getppid(), (int)getuid(), peer);
			int out = (int)syscall(SYS_openat, AT_FDCWD, tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
			if (out >= 0) {
				int complete = write(out, line, (size_t)n) == n;
				close(out);
				if (complete) rename(tmp, path);
				unlink(tmp);
			}
		}
	}
	errno = saved;
}

EXPORT int bind(int fd, const struct sockaddr *address, socklen_t length) {
	REAL(bind);
	int r = real_bind(fd, address, length);
	if (r == 0) record(fd);
	return r;
}

EXPORT int listen(int fd, int backlog) {
	REAL(listen);
	int r = real_listen(fd, backlog);
	if (r == 0) record(fd);
	return r;
}

EXPORT int connect(int fd, const struct sockaddr *address, socklen_t length) {
	REAL(connect);
	int r = real_connect(fd, address, length);
	if (r == 0 || errno == EINPROGRESS) record(fd);
	return r;
}

EXPORT int accept4(int fd, struct sockaddr *address, socklen_t *length, int flags) {
	REAL(accept4);
	int r = real_accept4(fd, address, length, flags);
	if (r >= 0) record(r);
	return r;
}

EXPORT int accept(int fd, struct sockaddr *address, socklen_t *length) {
	REAL(accept);
	int r = real_accept(fd, address, length);
	if (r >= 0) record(r);
	return r;
}

/* In the process that would run lsof: writes its answer and exits. */
static void answer_lsof(const char *path, char *const argv[]) {
	if (!steam() || !argv || strcmp(base(path), "lsof") != 0) return;
	const char *port = NULL;
	for (int i = 0; argv[i]; i++) {
		const char *at = strstr(argv[i], "TCP@");
		if (at && strrchr(at, ':')) port = strrchr(at, ':') + 1;
	}
	if (!port) return;
	char file[96], buf[96];
	snprintf(file, sizeof file, "%s/p%u", net_dir(), (unsigned)atoi(port));
	int in = (int)syscall(SYS_openat, AT_FDCWD, file, O_RDONLY | O_CLOEXEC);
	ssize_t n = in >= 0 ? read(in, buf, sizeof buf - 1) : -1;
	if (in >= 0) close(in);
	if (n <= 0) _exit(1);
	buf[n] = 0;
	int pid = 0, ppid = 0, uid = 0;
	unsigned peer = 0;
	sscanf(buf, "%d %d %d %u", &pid, &ppid, &uid, &peer);
	char out[160];
	int m = peer ? snprintf(out, sizeof out, "p%d\nR%d\nu%d\nn127.0.0.1:%u->127.0.0.1:%u\n", pid, ppid, uid,
				(unsigned)atoi(port), peer)
		     : snprintf(out, sizeof out, "p%d\nR%d\nu%d\nn127.0.0.1:%u\n", pid, ppid, uid, (unsigned)atoi(port));
	_exit(write(1, out, (size_t)m) == m ? 0 : 1);
}

/* ---- exec and spawn ---- */

EXPORT int execve(const char *path, char *const argv[], char *const envp[]) {
	answer_lsof(path, argv);
	REAL(execve);
	return real_execve(path, webhelper_argv(path, argv), envp);
}

EXPORT int execv(const char *path, char *const argv[]) {
	answer_lsof(path, argv);
	REAL(execv);
	return real_execv(path, webhelper_argv(path, argv));
}

EXPORT int execvp(const char *file, char *const argv[]) {
	answer_lsof(file, argv);
	REAL(execvp);
	return real_execvp(file, webhelper_argv(file, argv));
}

EXPORT int execvpe(const char *file, char *const argv[], char *const envp[]) {
	answer_lsof(file, argv);
	REAL(execvpe);
	return real_execvpe(file, webhelper_argv(file, argv), envp);
}

static int spawn_lsof(pid_t *pid, const char *path, char *const argv[]) {
	pid_t child = fork();
	if (child < 0) return errno;
	if (child == 0) {
		answer_lsof(path, argv);
		_exit(127);
	}
	if (pid) *pid = child;
	return 0;
}

EXPORT int posix_spawn(pid_t *pid, const char *path, const posix_spawn_file_actions_t *actions,
	const posix_spawnattr_t *attr, char *const argv[], char *const envp[]) {
	if (steam() && strcmp(base(path), "lsof") == 0 && !actions) return spawn_lsof(pid, path, argv);
	REAL(posix_spawn);
	return real_posix_spawn(pid, path, actions, attr, webhelper_argv(path, argv), envp);
}

EXPORT int posix_spawnp(pid_t *pid, const char *file, const posix_spawn_file_actions_t *actions,
	const posix_spawnattr_t *attr, char *const argv[], char *const envp[]) {
	if (steam() && strcmp(base(file), "lsof") == 0 && !actions) return spawn_lsof(pid, file, argv);
	REAL(posix_spawnp);
	return real_posix_spawnp(pid, file, actions, attr, webhelper_argv(file, argv), envp);
}

/* ---- CPU affinity ---- */

EXPORT int sched_setaffinity(pid_t pid, size_t size, const cpu_set_t *set) {
	REAL(sched_setaffinity);
	int r = real_sched_setaffinity(pid, size, set);
	if (r != 0 && steam() && (errno == EPERM || errno == EINVAL || errno == EACCES)) {
		errno = 0;
		return 0;
	}
	return r;
}
