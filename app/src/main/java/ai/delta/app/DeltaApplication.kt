package ai.delta.app

import android.app.Application
import ai.delta.linux.LinuxRuntime

/**
 * DELTA application entry point.
 * Initialises the design system, the Linux runtime manager and the
 * agent registry. Heavy work (rootfs download, agent installs) always
 * happens off the main thread inside their respective modules.
 */
class DeltaApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        val runtime = LinuxRuntime.getInstance(this)
        if (runtime.isReady()) {
            // Environment already installed: make sure guest DNS works
            // immediately (agents, terminals) without a new bootstrap.
            runtime.ensureDnsForwarder()
        }
        // Phase 2+: AgentManager.getInstance(this) — refreshed from the UI
    }
}