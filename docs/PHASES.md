# DELTA — Development Phases & Status

Every phase is tested before the next one starts. Status legend: ✅ done · 🚧 in progress · ⬜ planned.

## Phase 0 — Foundation ✅
- [x] Repository structure, multi-module Gradle setup
- [x] Design system skeleton (palette, glass card, logo, motion tokens)
- [x] RTL/LTR + ar/en/fr string resources
- [x] CI/CD workflow skeletons (`.github/workflows`)
- [x] Keystore generation script + security policy
- [x] Gradle wrapper committed (8.9)
- [x] Pushed to GitHub: https://github.com/abiedadam00007-coder/DELTA
- [ ] Local Android SDK toolchain finish (aarch64 constraint: APK assembly
      runs in CI — see docs/BUILD.md; JVM unit tests run on-device)

## Phase 1 — Linux environment 🚧
- [x] PRoot approach validated on-device (Ubuntu 24.04.5 rootfs, real
      command execution, PTY via script(1) → /dev/pts)
- [x] Rootfs pinned: official Ubuntu 24.04.5 arm64 + SHA-256 from
      cdimage.ubuntu.com SHA256SUMS (RootfsSpec.kt)
- [x] Resumable downloader (HTTP Range, .part file, speed reporting)
- [x] Streaming SHA-256 verification with retry-once semantics
- [x] Tar.gz extractor (permissions, symlinks, hard links, device-node skip)
- [x] ProotEnvironment: clean-env exec (LD_PRELOAD pitfall documented),
      persistent home bind, /sdcard bind, fake-root via --change-id=0:0
- [x] LinuxRuntime state machine: pausable/resumable bootstrap, READY
      marker, repair(), 9 real self-tests
- [x] TerminalSession (PTY) + ANSI-stripping renderer
- [x] First-run setup screen (logo, stages, storage, progress, pause/resume)
- [x] Unit tests (checksum, extractor, ANSI) + docs/LINUX-RUNTIME.md
- [ ] First CI-built debug APK installed on a device and self-tests pass
      through the app UI (blocked on toolchain/CI verification)
- [ ] Bundle proot libs license audit complete (THIRD-PARTY-LICENSES.md ✅)

## Phase 2 — Agent manager ⬜
- [ ] Verify official install methods for Claude Code / Codex / OpenCode on arm64 Linux
- [ ] Install, version management, launch/stop/uninstall, resource usage
- [ ] Agents UI page; "installed" only after verified execution

## Phase 3 — Main chat UI ⬜
- [ ] Text chat with streaming, voice input, live voice call with waveforms
- [ ] Agent/model picker, file & image upload/preview/download, regenerate/copy/share
- [ ] Conversation list: new/search/rename/delete/archive, local storage

## Phase 4 — Real per-agent settings ⬜
- [ ] Claude Code: providers, keys, models, permissions, rules, hooks, MCP, plugins, skills, memory, auth, environment, advanced — all bound to real config files
- [ ] Codex: providers, models, API config, instructions, rules, MCP, skills, permissions, memory, sandbox, advanced
- [ ] OpenCode: providers, models, keys, agents, rules, permissions, MCP, plugins, skills, commands, memory, configuration

## Phase 5 — Provider manager ⬜
- [ ] OpenRouter, OpenAI, Anthropic, Gemini, Groq, Mistral, DeepSeek, Together, Fireworks, Ollama, custom OpenAI/Anthropic-compatible
- [ ] Add/test keys, fetch models, defaults, multi-key, custom base URLs, status & errors
- [ ] Android Keystore encrypted storage

## Phase 6 — MCP / Plugins / Skills marketplace ⬜
- [ ] MCP manager (STDIO + HTTP), connection test, tool permissions
- [ ] Plugin store (search, categories, install/update/remove, permissions)
- [ ] Skills manager (browse, install, update, link to compatible agents)

## Phase 7 — Memory engine ⬜
- [ ] Long/short-term memory, preferences, projects, decisions
- [ ] Search, view/edit/delete, on/off, per-agent isolation + approved sharing
- [ ] Injection into agents' native memory mechanisms

## Phase 8 — General settings & theming ⬜
- [ ] General, themes (Aurora, Midnight, Emerald, Ocean, Sunset, Light, Dark Pro), languages, notifications, storage, Linux env, privacy & security, backup & restore, about

## Phase 9 — Updater, signing & v1.0.0 ⬜
- [ ] GitHub Releases checker (scheduled + manual), professional update dialog
- [ ] Resumable download, SHA-256 + signature verification, system installer handoff
- [ ] Mandatory/optional updates, release history, failure handling
- [ ] Unified signing key in GitHub Secrets, release workflow with checksums
- [ ] Full test pass (fresh install, restart, update-from-previous, data survival)
- [ ] **DELTA v1.0.0 release**