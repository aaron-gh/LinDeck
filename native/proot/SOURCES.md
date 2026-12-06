# proot sources

`build.sh` compiles these with the NDK (27.3.13750724, arm64-v8a, android-31) through
`CMakeLists.txt`. Upstream build scripts (GNUmakefile, talloc's waf/configure) are not used.
Both trees are checked out under `third_party/`, which is not committed.

| Component | Source | Version | Licence |
|---|---|---|---|
| proot | https://github.com/termux/proot (git clone) | commit c0b2d098469a64a88c0a7e240b1a1dc252988cdb, `git describe` v5.1.107.104 (2026-11-24) | GPL-2.0-or-later |
| talloc | https://www.samba.org/ftp/talloc/talloc-2.4.4.tar.gz | 2.4.4, SHA-256 55e47994018c13743485544e7206780ffbb3c8495e704a99636503e6e77abf59 | LGPL-3.0-or-later |

Fetch:

```
git clone https://github.com/termux/proot third_party/proot
git -C third_party/proot checkout c0b2d098469a64a88c0a7e240b1a1dc252988cdb
curl -LO https://www.samba.org/ftp/talloc/talloc-2.4.4.tar.gz   # check SHA-256 above
mkdir -p third_party/talloc && tar -xzf talloc-2.4.4.tar.gz -C third_party/talloc --strip-components=1
```

Build differences from proot's GNUmakefile:

- The loader is unbundled (`PROOT_UNBUNDLE_LOADER`) and installed as `libproot-loader.so`;
  the app sets `PROOT_LOADER` to it. No 32-bit loader is built, so 32-bit ARM guest binaries
  do not run.
- `build.h` is written by CMake with `HAVE_PROCESS_VM` and `HAVE_SECCOMP_FILTER` (both present in
  bionic for API 31) instead of compile probes.
- `loader-info.c` (`offset_to_pokedata_workaround`) is generated from `llvm-readelf -s` by
  `gen-loader-info.cmake` instead of `loader-info.awk`. The loader links with `--no-gc-sections`,
  since the NDK toolchain's default `--gc-sections` drops `pokedata_workaround`.
- proot sources are compiled with `-include string.h`: some call `memset`/`strcmp` without the
  include, which clang 18 rejects.
- talloc is compiled from `talloc.c` alone with `talloc-shim/replace.h` (config defines and a
  `memset_s` fallback) in place of Samba's lib/replace.

LinDeck's changes are in `patches/`; `build.sh` applies each one that is not already applied:

- `0001-ignore-setid-option.patch`: the `--ignore-setid` option (`ignore_setid.c`).
- `0002-no-socket-traps.patch`: `PROOT_NO_SOCKET_TRAPS` leaves sendmsg, recvmsg, sendto and
  recvfrom untraced.
- `0003-x86-64-runner.patch`: `PROOT_X86_64_RUNNER` starts x86_64 ELF files through the named
  guest program (box64), as binfmt_misc would.
