package ai.delta.app

import android.app.Application

/**
 * DELTA application entry point.
 * Initialises the design system, the Linux runtime manager and the
 * agent registry. Heavy work (rootfs download, agent installs) always
 * happens off the main thread inside their respective modules.
 */
class DeltaApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // Phase 1+: LinuxRuntime.getInstance(this).start()
        // Phase 2+: AgentRegistry.getInstance(this).refresh()
    }
}