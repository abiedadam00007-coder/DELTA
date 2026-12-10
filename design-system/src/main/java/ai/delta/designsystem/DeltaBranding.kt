package ai.delta.designsystem

/**
 * DELTA visual identity constants: palette, glow radii and motion tokens.
 * Phase 8 turns these into a runtime ThemeManager (Aurora, Midnight, …).
 */
object DeltaBranding {
    const val NAME = "DELTA"
    const val TAGLINE = "Your local AI agent platform"

    // Core palette (mirrors colors.xml for programmatic use)
    const val COLOR_NAVY_DEEP = 0xFF0A0E1A.toInt()
    const val COLOR_NAVY = 0xFF101627.toInt()
    const val COLOR_PURPLE = 0xFF8B5CF6.toInt()
    const val COLOR_BLUE = 0xFF38BDF8.toInt()

    // Motion tokens
    const val MOTION_SHORT_MS = 150L
    const val MOTION_MEDIUM_MS = 300L
    const val MOTION_GLOW_PULSE_MS = 1200L
}