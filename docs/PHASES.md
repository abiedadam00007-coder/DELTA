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

## Phase 1 — Linux environment 🚧 (code complete, on-device validation pending)
- [x] PRoot approach validated on-device (Ubuntu 24.04.5 rootfs, real
      command execution, PTY via script(1) → /dev/pts)
- [x] Rootfs pinned: official Ubuntu 24.04.5 arm64 + SHA-256 from
      cdimage.ubuntu.com SHA256SUMS (RootfsSpec.kt; download re-verified
      2026-12-10)
- [x] Resumable downloader (HTTP Range, .part file, speed reporting)
- [x] Streaming SHA-256 verification with retry-once semantics
- [x] Tar.gz extractor (permissions, symlinks, hard links, device-node skip;
      symlink-chmod corruption bug found by unit tests and fixed)
- [x] ProotEnvironment: clean-env exec (LD_PRELOAD EACCES pitfall documented
      and handled), persistent home bind, /sdcard bind, fake-root via
      --change-id=0:0
- [x] **DNS bridge (the hard part)**: Android blocks outbound :53 for apps
      (verified). In-app DnsForwarder (netd-backed, loopback:25353) +
      zig-built libc-free LD_PRELOAD getaddrinfo hook + apt ForceIPv4.
      Validated on-device: python getaddrinfo, curl HTTPS, apt update+install
- [x] LinuxRuntime state machine: pausable/resumable bootstrap, READY
      marker, repair(), 10 real in-guest self-tests
- [x] TerminalSession (PTY + attach mode) + ANSI-stripping renderer
- [x] First-run setup screen (logo, stages, storage, progress, pause/resume)
- [x] Unit tests: checksum, extractor, ANSI — 12/12 green locally and in CI
- [x] CI green: debug APK builds (artifact `delta-debug-apk`)
- [ ] On-device: install APK, run setup + self-tests through the app UI
      (APK delivered to /sdcard/Download/DELTA-debug.apk, awaiting install)

## Phase 2 — Agent manager 🚧 (code complete, CI-verified)
- [x] Official install methods confirmed: npm -g inside rootfs
      (@anthropic-ai/claude-code, @openai/codex, opencode-ai), Node 22
      bootstrapped from NodeSource
- [x] AgentManager: install/update/uninstall with execution-verified state,
      launch (tracked process), stop, CPU/RAM sampling, persisted versions
- [x] Agents screen: per-agent cards, full action set, live status,
      resource display (ar/en/fr)
- [x] Terminal attach mode for interactive agent sessions
- [ ] On-device: install all three agents inside the app and run them
      (claude-code npm install test running on the dev container)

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