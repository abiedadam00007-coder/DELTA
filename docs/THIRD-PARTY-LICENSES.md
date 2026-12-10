# Third-party components

## Bundled native binaries (linux-runtime assets)

DELTA ships PRoot and its two runtime libraries inside
`linux-runtime/src/main/assets/delta-bin/` so the Linux environment works
without any app-store dependency on Termux.

| File | Origin | License | Source |
|---|---|---|---|
| `proot` | Termux package `proot` 5.1.107 (built with NDK r30, arm64) | GPL-2.0-or-later | https://github.com/termux/proot / https://proot-me.github.io |
| `libtalloc.so.2` | Termux package `libtalloc` 2.5.0 | LGPL-3.0-or-later | https://talloc.samba.org / https://github.com/termux/termux-packages/tree/master/packages/libtalloc |
| `libandroid-shmem.so` | Termux package `libandroid-shmem` | MIT | https://github.com/termux/termux-packages/tree/master/packages/libandroid-shmem |

The complete corresponding source for each binary is available from the
links above (GPL/LGPL source requirement satisfied by pointing at the exact
package versions; rebuilt binaries can be produced with the Termux
package build scripts).

**Roadmap:** replace the bundled Termux builds with DELTA's own NDK-built
static `libproot` in a later release, compiled in CI from the pinned
proot source tag, removing this dependency entirely.

## Linux distribution

Ubuntu 24.04.5 LTS base rootfs — canonical, downloaded at runtime from
`https://cdimage.ubuntu.com/` and verified against the official
`SHA256SUMS`. Ubuntu is a trademark of Canonical Ltd.; DELTA is not
affiliated with Canonical. License: various (open source components),
see https://ubuntu.com/legal.

## Gradle / AndroidX / Kotlin / OkHttp / Apache Commons Compress

Standard open-source dependencies pulled from Google Maven and Maven
Central at build time (Apache-2.0, MIT or EPL-2.0 as applicable). See
`gradle/libs.versions.toml` for exact versions.