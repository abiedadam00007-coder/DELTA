# DELTA — Development Phases & Status

Every phase is tested before the next one starts. Status legend: ✅ done · 🚧 in progress · ⬜ planned.

## Phase 0 — Foundation 🚧
- [x] Repository structure, multi-module Gradle setup
- [x] Design system skeleton (palette, glass card, logo, motion tokens)
- [x] RTL/LTR + ar/en/fr string resources
- [x] CI/CD workflow skeletons (`.github/workflows`)
- [x] Keystore generation script + security policy
- [ ] Build toolchain installed locally (JDK + Android SDK), first successful build
- [ ] Gradle wrapper committed
- [ ] Push to GitHub (awaiting repo link/token from owner)

## Phase 1 — Linux environment ⬜
- [ ] PRoot binary (arm64) in jniLibs, Debian rootfs downloader with resume
- [ ] SHA-256 verification, pausable/resumable first-run setup screen
- [ ] Persistent home surviving app updates, process & storage management
- [ ] Real execution self-tests (uname, apt, node) — must pass before Phase 2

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