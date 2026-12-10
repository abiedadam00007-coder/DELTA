package ai.delta.app

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import ai.delta.designsystem.DeltaBranding

/**
 * Single-activity host. Phase 0 shows the branded shell; the setup flow
 * (Phase 1) and the chat/agents navigation (Phase 2-3) replace this content
 * via fragments as the project progresses.
 */
class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            buildPlaceholderShell()
        )
    }

    private fun buildPlaceholderShell(): android.view.View {
        val root = androidx.constraintlayout.widget.ConstraintLayout(this)
        root.background = null
        val label = android.widget.TextView(this).apply {
            text = getString(ai.delta.designsystem.R.string.delta_branding)
            textSize = 28f
            setTextColor(android.graphics.Color.WHITE)
        }
        root.addView(
            label,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.CENTER
            }
        )
        return root
    }
}