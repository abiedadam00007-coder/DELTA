package ai.delta.linux

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Phase 1 core: a real local Linux environment (Debian rootfs for arm64)
 * executed through PRoot, plus a native terminal runtime.
 *
 * Design:
 *  - Rootfs: official Debian arm64 tarball, downloaded with resume support,
 *    verified with SHA-256 before first boot.
 *  - PRoot: ships as a native binary in jniLibs (arm64-v8a), started with
 *    bind mounts for /dev, /proc, /sys and a persistent home under
 *    files/delta-linux (survives app updates).
 *  - Setup is pausable/resumable and reports per-stage progress.
 *  - Self-repair: `verify()` re-checks checksums; `reinstall()` rebuilds
 *    the rootfs while preserving user data in the persistent home.
 *
 * This file is the Phase 0 skeleton; the implementation lands in Phase 1
 * together with the setup screen and the real execution tests.
 */
class LinuxRuntime private constructor(private val context: Context) {

    enum class Stage { IDLE, DOWNLOADING, VERIFYING, EXTRACTING, CONFIGURING, TESTING, READY, FAILED }

    data class State(
        val stage: Stage = Stage.IDLE,
        val progress: Float = 0f,
        val messageRes: Int? = null,
        val error: String? = null
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Called by the first-run setup screen. Safe to pause and resume. */
    suspend fun bootstrap() {
        TODO("Phase 1: download Debian arm64 rootfs -> verify -> extract -> configure PRoot -> run tests")
    }

    /** Real execution test: run `uname -a` and `apt --version` inside the rootfs. */
    suspend fun runSelfTest(): Boolean {
        TODO("Phase 1")
    }

    companion object {
        @Volatile private var instance: LinuxRuntime? = null
        fun getInstance(context: Context): LinuxRuntime =
            instance ?: synchronized(this) {
                instance ?: LinuxRuntime(context.applicationContext).also { instance = it }
            }
    }
}