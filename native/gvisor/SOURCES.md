# gVisor sources

`build.sh` cross-compiles gVisor's `runsc` and Sentry with Go (pure Go, `CGO_ENABLED=0`) and its
pre-start helper (`runsc/prewarmer/prewarmer.c`) with the NDK, for arm64. Upstream's Bazel build is
not used: the `go` branch is gVisor's Go-buildable tree.

| Component | Source | Version | Licence |
|---|---|---|---|
| gVisor | https://github.com/google/gvisor, branch `go` | commit in `REVISION` (2026-12-08) | Apache-2.0 |

The tree is checked out in `third_party/gvisor`, which is not committed; `build.sh` clones it.

## LinDeck's patch (`patches/0001-android-app-sandbox.patch`)

gVisor normally runs as root with namespaces, chroot and its own seccomp filters. In an Android app
process none of these are allowed, and Android's app seccomp policy kills set*id, mount and chroot.
With `RUNSC_NO_HOST_NS=1`:

- No host namespaces, chroot, mounts, ID changes or capability changes; the gofer serves mounts by
  their host paths. The Sentry's own seccomp filter is not installed (Android's still applies).
- Files the app can't stat or read (`/proc/sys/...`, pidfd statfs) and refused `chown` on app storage
  are tolerated.
- File owners in the root file system (`RUNSC_XATTR_OWNERS`, its host path) are kept in the
  `user.lindeck.owner` extended attribute; files without one, and symlinks, belong to root. Sockets
  the sandbox binds, or changes the owner of, have their owner kept in memory (Linux has no user
  attributes for sockets); other sockets keep their host owner, the app's UID. Files
  whose mode denies the app access are opened with a temporary owner permission. Extended attribute
  lists are read whole from the host, since the host's list also holds the owner attribute, which
  isn't listed (Nix sizes its buffer to the list it is told). A directory without write permission for its owner
  gets it while it is moved to another directory, which the host requires (Nix moves read-only
  build outputs out of its build chroot). Hard links, which
  apps may not make, are copies: data written through one copy reaches the others when the file is
  closed, and so do changes to the mode, owner and times (rpm writes a hard link set's data after
  making the links).
- Connections from host sockets (`--host-uds`) report the host peer's UID and GID (`SO_PEERCRED`).
- A Unix socket whose host path is longer than `sockaddr_un` holds is bound through its folder's
  open FD (`/proc/self/fd/N/name`): app storage paths are long, and Python's multiprocessing binds
  its socket in deep build folders (Nix builds).
- `kgslproxy`: Qualcomm KGSL GPU (`/dev/kgsl-*`) and DMA heap (`/dev/dma_heap/*`) passthrough.
- A trivial `CGROUP_SKB` eBPF program loads (runc's attach support check), and hostinet reports a
  loopback interface when Android refuses the netlink query.
- Helper binaries are named `lib*.so`; `GVISOR_SIDECAR_BINARIES_DIR` points at nativeLibraryDir.
- The precompiled systrap and ptrace stub seccomp programs are regenerated for arm64 (the `go`
  branch's are amd64): build `pkg/seccomp/precompiledseccomp/precompile_gen.go` against the
  `stubfilter` package for linux/arm64 and run it on arm64 (`--package=systrap|ptrace`).
- For systemd services, snapd and snap-confine: `keyctl(KEYCTL_LINK)` succeeds (there are no user
  keyrings); `pipe2(O_DIRECT)` is accepted; `MS_UNBINDABLE` mounts (left out of recursive bind
  mounts); an unmount isn't refused because of copies of the mount in other mount namespaces that
  Linux wouldn't count as busy; file capabilities (`security.capability`) are kept in
  `user.lindeck.capability` where owners are emulated.
- For systemd's `SystemCallFilter=`: `seccomp(SECCOMP_GET_ACTION_AVAIL)` reports the supported
  actions, and the `SECCOMP_FILTER_FLAG_LOG` and `SPEC_ALLOW` flags are accepted and ignored.
- `renameat2(RENAME_NOREPLACE)` with `--file-access=shared` goes to the host's `renameat2` (directfs);
  OSTree (Flatpak) uses it.
- systrap doesn't seal its stub memory with `mseal`: Android 14's app seccomp policy predates it and
  kills the process (SIGSYS). The Sentry's standard error goes to runsc's, so such crashes reach the
  app's log.
- FUSE: `mmap` maps a copy of the file in sandbox memory (squashfuse, for snaps), and a server
  without the xattr operations reports EOPNOTSUPP instead of ENOSYS.
- Tuning switches, off by default: `RUNSC_SYSTRAP_FASTPATH=always`, `RUNSC_SYSTRAP_SPIN_NS`,
  `RUNSC_UCLAMP_MIN`.
