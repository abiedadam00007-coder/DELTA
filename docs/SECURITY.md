# DELTA — Security & Signing Policy

## Signing (mandatory, unified)

- **One** release keystore signs **every** DELTA version (v1.0.0, v1.1.0, v2.0.0, …). The application ID `ai.delta.app` is fixed forever.
- **Stable debug keystore**: CI debug builds sign with a dedicated debug key stored in GitHub Secrets (`DELTA_DEBUG_KEYSTORE`, `DELTA_DEBUG_KEYSTORE_PASSWORD`, `DELTA_DEBUG_KEY_ALIAS`, `DELTA_DEBUG_KEY_PASSWORD`). Without it, every runner generates a fresh random debug key and update-installs across CI builds fail with signature conflicts (hit this on 2026-12-10). The debug key is debug-only material — it never signs releases and grants nothing beyond installing debug builds on the owner's own device.
- The keystore files and their passwords are **never committed** (`.gitignore` blocks `*.jks`, `*.keystore`, `keystore.properties`, `debug-keystore.properties`).
- Local builds: run `scripts/make-keystore.sh` once, keep the backup safe, then create `keystore.properties` (git-ignored) pointing at it.
- CI builds: the release keystore (base64) and passwords live in **GitHub Secrets** (`DELTA_KEYSTORE`, `DELTA_KEYSTORE_PASSWORD`, `DELTA_KEY_ALIAS`, `DELTA_KEY_PASSWORD`) and are reconstructed only inside the release job.
- The owner must keep an offline backup of the release keystore; losing it means updates can never be signed again.

## Secrets in the app

- API keys are encrypted at rest with Android Keystore-backed AES-256-GCM keys.
- No secrets in URLs, logs, analytics or crash reports.
- `android:allowBackup="false"` and no cleartext traffic.

## Update integrity

- Every release APK is published with a SHA-256 checksum; the updater verifies the download against it before installation.
- Signature compatibility with the installed package is verified before handing the APK to the system installer.
- Unsigned or checksum-mismatched files are rejected and never installed.