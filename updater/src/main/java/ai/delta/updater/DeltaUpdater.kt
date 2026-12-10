package ai.delta.updater

/**
 * Phase 9 core: DELTA Updater based on GitHub Releases.
 *
 * Flow:
 *  1. Scheduled + manual check against the GitHub Releases API.
 *  2. Professional update dialog (current vs new version, date, size,
 *     release notes, Update Now / Later; mandatory updates explain why).
 *  3. Resumable APK download with real progress, speed and size.
 *  4. SHA-256 verification against the release checksums.
 *  5. Signature-compatibility check against the installed package
 *     (same certificate => same signing key, enforced by CI).
 *  6. Hand off to the Android system Package Installer (user confirms;
 *     we never bypass the system protection).
 *  7. User data, Linux environment and agent configs survive the update
 *     because they live in app-private storage keyed by package name.
 *
 * Phase 0 skeleton — implementation lands in Phase 9.
 */
object DeltaUpdater {

    data class UpdateInfo(
        val versionName: String,
        val versionCode: Int,
        val releaseDate: String,
        val apkSizeBytes: Long,
        val sha256: String,
        val notes: String,
        val mandatory: Boolean = false
    )

    suspend fun checkForUpdate(): UpdateInfo? { TODO("Phase 9") }
    suspend fun downloadAndInstall(info: UpdateInfo) { TODO("Phase 9") }
}