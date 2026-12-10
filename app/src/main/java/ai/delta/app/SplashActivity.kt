package ai.delta.app

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import ai.delta.designsystem.DeltaBranding

/**
 * DELTA splash: branded logo with a soft glow pulse, then a smooth
 * hand-off to the main activity. Kept short (~1.1 s) and skippable by
 * tap; never blocks on heavy work — environment bootstrap lives in
 * MainActivity's setup flow.
 */
class SplashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        val logo = findViewById<View>(R.id.splash_logo)
        val glow = findViewById<View>(R.id.splash_glow)
        val name = findViewById<View>(R.id.splash_name)
        val tagline = findViewById<View>(R.id.splash_tagline)
        val content = findViewById<View>(R.id.splash_content)

        // Entrance: fade + rise.
        content.alpha = 0f
        content.translationY = 24f
        content.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(DeltaBranding.MOTION_MEDIUM_MS)
            .setStartDelay(80)
            .start()

        // Gentle glow pulse (scale) while visible.
        val pulse = ObjectAnimator.ofFloat(glow, "scaleX", 1f, 1.12f, 1f).apply {
            duration = DeltaBranding.MOTION_GLOW_PULSE_MS * 2
        }
        val pulseY = ObjectAnimator.ofFloat(glow, "scaleY", 1f, 1.12f, 1f).apply {
            duration = pulse.duration
        }
        AnimatorSet().apply {
            playTogether(pulse, pulseY)
            startDelay = 300
            start()
        }

        // Logo entrance pop.
        logo.alpha = 0f
        logo.scaleX = 0.8f
        logo.scaleY = 0.8f
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(DeltaBranding.MOTION_MEDIUM_MS)
            .setStartDelay(150)
            .start()

        // Proceed after the branding moment; tap to skip early.
        val go = Runnable {
            if (!isFinishing) {
                startActivity(Intent(this, MainActivity::class.java))
                finish()
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            }
        }
        content.postDelayed(go, 1100)
        content.setOnClickListener {
            content.removeCallbacks(go)
            go.run()
        }
        name.alpha = 0.85f
        tagline.alpha = 0f
        tagline.animate().alpha(0.75f).setDuration(400).setStartDelay(400).start()
    }
}