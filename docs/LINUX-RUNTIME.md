# DELTA Linux Runtime — Technical Documentation

Phase 1 of the DELTA platform: a real, local Linux environment on the
phone, no root, no cloud.

## Architecture

```
┌────────────────────────────────────────────────────────────┐
│ DELTA app (Kotlin, native views)                           │
│                                                            │
│  Setup screen ──► LinuxRuntime (state machine)             │
│                     │  download → verify → extract →       │
│                     │  configure → self-test               │
│  Terminal screen ──► TerminalSession (PTY via script(1))   │
│                     │                                     │
│  files/delta-linux/ │                                     │
│    ├─ rootfs/       ▼   Ubuntu 24.04.5 LTS arm64          │
│    ├─ bin/proot      (PRoot 5.1.107, bundled in assets)   │
│    ├─ lib/           (libtalloc, libandroid-shmem)        │
│    ├─ tmp/  → guest /tmp                                  │
│    ├─ home/ → guest /root   (PERSISTENT user data)        │
│    └─ state.properties (ready marker)                     │
└────────────────────────────────────────────────────────────┘
```

## Distribution choice

Ubuntu 24.04.5 LTS "Noble Numbat", official **base** rootfs, arm64:

- Source: `https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz`
- Size: 29,936,675 bytes compressed, ~110 MB extracted.
- Integrity: SHA-256 `a91d5a93…05914f2`, taken from the official
  `SHA256SUMS` published next to the release and pinned in
  `RootfsSpec.kt`. Mismatch ⇒ archive deleted, setup fails visibly.
- Why Ubuntu over Debian: first-class arm64 base images with published
  checksums, glibc toolchain identical to what Claude Code / Codex /
  OpenCode targets, and `apt` works out of the box under PRoot fake-root.

## PRoot invocation (validated on-device, 2026-12-10)

```
proot --kill-on-exit --link2symlink --sysvipc --change-id=0:0
      --rootfs=<rootfs> --cwd=/root
      --bind=/dev --bind=/proc --bind=/sys
      --bind=/dev/urandom:/dev/random
      --bind=<tmp>:/tmp --bind=<home>:/root
      --bind=/storage/self/primary:/sdcard
      /usr/bin/env -i HOME=/root USER=root TERM=xterm-256color
      LANG=C.UTF-8 PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
      COLUMNS=80 LINES=24 <command…>
```

Critical details discovered during on-device validation:

1. **Clean host environment is mandatory.** An inherited `LD_PRELOAD`
   (shell-integration libraries, for example) makes `execve` inside the
   guest fail with `EACCES`. `ProotEnvironment.processBuilder()` clears
   the environment and re-adds only `LD_LIBRARY_PATH` (needed by the host
   dynamic linker to load proot's own `libtalloc`/`libandroid-shmem`).
2. **`--change-id=0:0`** fakes root (uid/gid 0) inside the guest so
   `apt-get`, package installs and file ownership behave normally
   without any real root on the phone.
3. **`--link2symlink`** resolves Ubuntu's merged-`/usr` symlinks
   (`/bin → usr/bin`).
4. **Guest environment via `/usr/bin/env -i`** — the guest never sees
   host variables.

## Terminal & PTY

`TerminalSession` runs the guest shell under `script -qfc <shell>
/dev/null` (util-linux, installed during CONFIGURING). `script` allocates
a real `/dev/pts/N` inside the guest, so bash prompts, colors, cursor
keys and full-screen programs work. Verified on-device: `tty` returns
`/dev/pts/1`. Window resizing is not signalled through the pipe; the
session fixes geometry at 80×24 via `COLUMNS`/`LINES` until a JNI PTY
wrapper lands (roadmap item).

## DNS (the hard-won part — validated on-device 2026-12-10)

Android devices with Private DNS / app-firewall policies **refuse
outbound port 53 from app processes** (verified: UDP times out, TCP gets
RST — from both the host app and inside PRoot). The guest's glibc
resolver therefore cannot reach 1.1.1.1/8.8.8.8, while the Android system
resolver (netd, used by the app itself) works fine.

DELTA's solution, a two-piece bridge:

1. **`DnsForwarder`** (app side): a UDP DNS server on `127.0.0.1:25353`
   (high ports are bindable by apps; :53 is not). It parses A/AAAA
   questions, resolves names through `InetAddress.getAllByName` (netd),
   caches answers 60 s and writes standard DNS responses back.
2. **`dns_hook.c`** (guest side): a tiny LD_PRELOAD library that
   overrides `getaddrinfo()` and forwards queries to the forwarder, with
   fallback to the real glibc resolver when the forwarder is unreachable.
   Installed by `ProotEnvironment.ensureDnsHook()` into
   `/usr/lib/delta/libdelta_dns.so`; `guestEnv()` adds the LD_PRELOAD.

Build constraints discovered the hard way:

- The hook must be **pure Linux ABI with no libc dependency** (all symbols
  undefined, resolved from the guest's glibc at load). Bionic-targeted
  clang builds contain bionic-isms (`__errno`, …) that make glibc
  consumers segfault. The shipped binary is built with
  `zig cc -target aarch64-linux-musl` + `zig ld.lld -shared` — see
  `scripts/build-dns-hook.sh` (source of truth: `dns_hook.c`, committed).
- Service names must resolve properly: `atoi("http")` = 0 broke apt
  ("connect to ports.ubuntu.com:0"). The hook implements numeric → common
  services → `/etc/services` lookup.
- Many mobile networks have no IPv6 route: CONFIGURING writes
  `/etc/apt/apt.conf.d/99delta` with `Acquire::ForceIPv4 "true"` so apt
  doesn't stall on unreachable AAAA answers.

Validated end-to-end on-device: python `getaddrinfo`, curl HTTPS to
registry.npmjs.org, `apt-get update` + `apt-get install curl` — all green
through the hook → forwarder → netd chain.

Raw-DNS tools (dig, nslookup, getent's nss module) deliberately do NOT
work through the hook — they bypass `getaddrinfo`. Everything DELTA runs
(apt, curl, npm, node, rust/Bun binaries) uses getaddrinfo.

## Setup flow (first run)

Stage machine in `LinuxRuntime`: `CHECKING → DOWNLOADING → VERIFYING →
EXTRACTING → CONFIGURING → TESTING → READY` (or `FAILED`).

- **Pause/Resume**: pausing cancels the coroutine and keeps the `.part`
  file; resuming restarts the pipeline and the downloader continues with
  an HTTP `Range` request. Extract/configure/test stages are idempotent
  and restart cleanly.
- **CONFIGURING** writes `/etc/resolv.conf` (1.1.1.1, 9.9.9.9, 8.8.8.8 —
  Android resolves through netd, the guest needs real resolvers) and runs
  `apt-get update && apt-get install` for base tooling
  (`ca-certificates curl procps util-linux tar gzip nano less file
  iputils-ping dnsutils`). Package failure is non-fatal (recorded as a
  warning); the self-tests decide pass/fail.
- **TESTING** runs nine real execution checks inside the guest:
  kernel arch, distribution identity, shell execution with arithmetic,
  persistent filesystem write/read, `/proc` visibility, apt, network
  (HTTPS to cdimage.ubuntu.com), PTY allocation, `/sdcard` bind.
- **READY marker**: `state.properties` records the spec id; on the next
  app start the runtime quick-checks marker + binaries + rootfs and goes
  straight to READY (no re-download).

## Data survival

Everything lives under the app's private `files/delta-linux/`:

- App **update** (including DELTA Updater installs): data preserved —
  Android keeps `/data/data/<pkg>` across updates with the same signing
  key (hence the unified release keystore requirement).
- **Repair/reinstall** (`LinuxRuntime.repair()`): deletes rootfs +
  marker, keeps `home/` (user data) and re-runs the pipeline.
- **Uninstall / clear data**: removes everything, by Android design.

## Bundled binaries & licensing

`proot`, `libtalloc.so.2`, `libandroid-shmem.so` ship in
`linux-runtime/src/main/assets/delta-bin/` (Termux builds, GPL-2.0 /
LGPL-3.0 / MIT — see `docs/THIRD-PARTY-LICENSES.md`). They are copied to
`files/delta-linux/bin|lib` at runtime and chmod'ed `rwx------`.
Roadmap: replace with DELTA's own NDK static build in CI.

## Known limitations (documented, not hidden)

- **Android blocks hard links for apps.** Every third-party app runs in the
  `untrusted_app` SELinux domain, which denies `linkat()` with EACCES —
  verified on-device 2026-12-10 (`ln` fails in every directory, including
  the app's own tmp). The Ubuntu base archive contains two hard-link pairs
  (`usr/bin/perl5.38.2 → usr/bin/perl`, `usr/bin/uncompress →
  usr/bin/gunzip`); the extractor therefore **falls back to symlinks** for
  hard links, which is functionally equivalent for every use inside a
  rootfs (execution, reading, package scripts). This was the root cause of
  the first on-device "Extraction failed: …/perl5.38.2 -> …/perl" report;
  `RealArchiveExtractionTest` now extracts the genuine 3,413-entry archive
  and asserts the perl pair resolves correctly.
- No JNI PTY ⇒ no live window resize; geometry fixed 80×24.
- Terminal renderer is plain-text (ANSI stripped) in Phase 1; a VT100
  screen buffer with colors arrives with the Phase 3 UI polish.
- Device nodes in the rootfs tarball are skipped; `/dev`, `/proc`,
  `/sys` come from Android bind mounts (standard PRoot practice).
- `systemd` does not run under PRoot; services are managed as plain
  processes (which is exactly how the AI agents run).