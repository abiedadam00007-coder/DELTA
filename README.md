# DELTA

**Your local AI agent platform for Android.**

DELTA is a native Android application (Kotlin, native Views — no WebView UI) that builds a **real local Linux environment** on your phone (Ubuntu 24.04.5 LTS arm64 via PRoot) and runs real CLI AI agents inside it: **Claude Code**, **Codex** and **OpenCode** — with a provider manager, MCP/plugins/skills marketplace, per-agent personal memory, voice chat, and a GitHub-Releases-based updater.

## Identity

- Dark Navy / Deep Black base, Purple + Electric Blue accents with subtle glow.
- Careful glassmorphism, smooth professional animations.
- Full RTL/LTR support; languages: Arabic, English, French (+ more planned).
- One unified release signing key across every version (v1.0.0 and beyond).

## Modules

| Module | Role |
|---|---|
| `app` | Application shell, navigation, first-run setup flow |
| `design-system` | DELTA visual identity: palette, glass cards, glow, motion tokens |
| `linux-runtime` | PRoot + Ubuntu 24.04.5 arm64 rootfs: download/resume/verify, PTY terminal runtime, self-repair |
| `agent-manager` | Install/run/update/uninstall Claude Code, Codex, OpenCode; verified installs only |
| `provider-manager` | 12+ AI providers, key testing, model fetching, Keystore-encrypted storage |
| `memory-engine` | Real per-agent long/short-term memory, search, sharing with permission |
| `updater` | GitHub Releases update checker, resumable download, SHA-256 + signature checks |

## Build

Requires JDK 17+ and the Android SDK (see [docs/BUILD.md](docs/BUILD.md) — including why APK assembly runs in CI on arm64 devices).

```bash
./gradlew assembleDebug      # debug build
./gradlew test               # unit tests
./gradlew assembleRelease    # needs keystore.properties (see docs/SECURITY.md)
```

## Development phases

See [docs/PHASES.md](docs/PHASES.md) for the full phased plan and current status. Architecture: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Security & signing: [docs/SECURITY.md](docs/SECURITY.md).

## License

Proprietary — all rights reserved (until the owner decides otherwise).