# DELTA Build Guide

## The aarch64-on-Android constraint (read this first)

DELTA is developed **on the phone itself**. Android's build toolchain has
one hard limitation on this hardware: Google publishes `aapt2` (the
resource compiler AGP invokes) only for `linux` (x86_64), `osx` and
`windows` — there is **no linux-aarch64 build** for any AGP version
(verified against the Google Maven repository, 2026-12-10). A full
`:app:assembleDebug` therefore cannot run natively on an arm64 Android
device.

DELTA's answer — and it is the professional setup anyway:

| Task | Where it runs |
|---|---|
| Code, Kotlin edits, docs | on the phone |
| JVM unit tests (`:linux-runtime:test`, pure-logic modules) | on the phone (JDK 17 + Gradle) |
| Resource compilation, dexing, APK assembly | **GitHub Actions** (`ubuntu-latest`, x86_64) |
| Release signing + SHA-256 checksums | **GitHub Actions** (secrets, never the repo) |
| On-device verification of the built APK | install the CI artifact on the phone |

CI workflows: `.github/workflows/ci.yml` (tests + debug build on every
push/PR) and `.github/workflows/release.yml` (signed release on tags).

## Local toolchain (phone)

```bash
# one-time
pkg install openjdk-17
export ANDROID_HOME=~/android-sdk        # platforms;android-35 for compileSdk
./gradlew :linux-runtime:test            # JVM unit tests — works on-device
```

## CI builds

Push to `main` → CI runs unit tests + `assembleDebug` and uploads the
debug APK as the `delta-debug-apk` artifact. Download with:

```bash
gh run download <run-id> --name delta-debug-apk -R abiedadam00007-coder/DELTA
```

## Release signing

See `docs/SECURITY.md` and `scripts/make-keystore.sh`. The release
keystore lives in GitHub Secrets (`DELTA_KEYSTORE_BASE64`,
`DELTA_KEYSTORE_PASSWORD`, `DELTA_KEY_ALIAS`, `DELTA_KEY_PASSWORD`) and
is **never** committed. One keystore signs every version (v1.0.0 →
future), which is what makes DELTA Updater's signature check and
data-preserving updates possible.

## Versioning

`app/build.gradle.kts`: `versionName`/`versionCode` are the single
source of truth; release tags `vX.Y.Z` must match `versionName`.