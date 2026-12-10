# DELTA — Architecture

## Stack

- **Native Android**, Kotlin, native Views (Material 3 components). No WebView for the UI.
- Single activity + fragments navigation; ViewModels with Kotlin coroutines/Flow.
- minSdk 26 (Android 8.0), targetSdk 35, arm64-v8a primary (x86_64 optional later).

## Linux runtime (Phase 1)

PRoot-based Debian arm64 user-space:

1. First run shows a professional setup screen (logo, storage info, animated progress, per-stage details, pause/resume, integrity verification).
2. Rootfs = official Debian arm64 tarball downloaded with HTTP resume; SHA-256 verified before extraction.
3. PRoot native binary bundled in `jniLibs/arm64-v8a`; binds `/proc`, `/sys`, `/dev` and a persistent `$HOME` under app-private storage (`files/delta-linux/home`) so the environment and user files survive app updates.
4. A native terminal runtime (PTY emulation) executes commands inside the rootfs; background processes are managed with a foreground service.
5. Self-repair: `verify()` re-checks integrity, `reinstall()` rebuilds the rootfs while preserving the persistent home.
6. Exit criteria: real execution tests pass (`uname -a`, `apt --version`, `node -v`) before Phase 2 starts.

## Agent manager (Phase 2)

Each agent (Claude Code, Codex, OpenCode) is a descriptor with an official install method verified against arm64 Linux at build time (documented per agent in `docs/agents/`). Install state transitions only to `INSTALLED` after the binary executes and prints a version inside the rootfs. Each agent owns an isolated config directory; launch/stop is supervised by the runtime's process manager with resource sampling.

## Providers (Phase 5)

Provider registry with base URL, key (Keystore-encrypted, AES-256-GCM), connectivity test, model list cache. Keys never leave the device except to the provider's own API endpoint.

## Memory (Phase 7)

Per-agent encrypted memory store with kinds (short/long/preference/decision), full-text search, user-approved cross-agent sharing, and bridging into each agent's native memory files so memory actually influences agent behavior.

## Updater (Phase 9)

GitHub Releases API → update dialog → resumable download → SHA-256 check → signature-compatibility check → `PackageInstaller` handoff (user confirms; system protection is never bypassed). User data, Linux rootfs and agent configs live in app-private storage keyed by package name and survive updates.

## CI/CD

- `ci.yml`: lint + unit tests + debug build on every push/PR.
- `release.yml`: on version tag — release build signed with the unified key from GitHub Secrets, SHA-256 checksums, GitHub Release with APK + notes.