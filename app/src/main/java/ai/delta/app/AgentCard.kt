package ai.delta.app

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import ai.delta.agents.AgentId
import ai.delta.agents.AgentManager
import com.google.android.material.button.MaterialButton

/**
 * One agent's card on the Agents screen: identity, live status, resource
 * usage and the full action set (Install/Update, Launch, Stop, Uninstall).
 * Built programmatically on top of the DELTA glass-card style.
 */
class AgentCard(
    private val context: Context,
    private val agent: AgentId,
    private val onAction: (AgentAction) -> Unit
) {

    enum class AgentAction { INSTALL, UPDATE, LAUNCH, STOP, UNINSTALL }

    private lateinit var root: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var versionText: TextView
    private lateinit var resourceText: TextView
    private lateinit var detailText: TextView
    private lateinit var primaryButton: MaterialButton
    private lateinit var launchButton: MaterialButton
    private lateinit var stopButton: MaterialButton
    private lateinit var uninstallButton: MaterialButton

    fun build(): View {
        root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(ai.delta.designsystem.R.drawable.bg_glass_card)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(12)
            layoutParams = lp
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        // Title row: name + status
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val nameText = TextView(context).apply {
            text = agent.displayName
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFFF1F5F9.toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusText = TextView(context).apply {
            textSize = 12f
            setTextColor(0xFF94A3B8.toInt())
        }
        titleRow.addView(nameText)
        titleRow.addView(statusText)
        root.addView(titleRow)

        // Description
        root.addView(TextView(context).apply {
            text = agent.description
            textSize = 12f
            setTextColor(0xFF94A3B8.toInt())
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(4)
            layoutParams = lp
        })

        // Version
        versionText = TextView(context).apply {
            textSize = 13f
            setTextColor(0xFF38BDF8.toInt())
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(6)
            layoutParams = lp
            visibility = View.GONE
        }
        root.addView(versionText)

        // Resource usage (visible while running)
        resourceText = TextView(context).apply {
            textSize = 12f
            setTextColor(0xFF34D399.toInt())
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(4)
            layoutParams = lp
            visibility = View.GONE
        }
        root.addView(resourceText)

        // Detail / error line
        detailText = TextView(context).apply {
            textSize = 12f
            setTextColor(0xFFF87171.toInt())
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(4)
            layoutParams = lp
            visibility = View.GONE
        }
        root.addView(detailText)

        // Action buttons
        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(10)
            layoutParams = lp
        }
        primaryButton = glowButton(context.getString(R.string.agent_install)) { onAction(AgentAction.INSTALL) }
        launchButton = glowButton(context.getString(R.string.agent_launch)) { onAction(AgentAction.LAUNCH) }
        stopButton = glowButton(context.getString(R.string.agent_stop)) { onAction(AgentAction.STOP) }
        uninstallButton = ghostButton(context.getString(R.string.agent_uninstall)) { onAction(AgentAction.UNINSTALL) }
        buttonRow.addView(primaryButton)
        buttonRow.addView(launchButton)
        buttonRow.addView(stopButton)
        buttonRow.addView(uninstallButton)
        root.addView(buttonRow)

        return root
    }

    fun bind(status: AgentManager.AgentStatus) {
        val ctx = context
        when (status.installState) {
            AgentManager.InstallState.NOT_INSTALLED -> {
                statusText.text = ctx.getString(R.string.agent_state_not_installed)
                statusText.setTextColor(0xFF94A3B8.toInt())
                primaryButton.setText(R.string.agent_install)
                primaryButton.isEnabled = true
                primaryButton.visibility = View.VISIBLE
                launchButton.visibility = View.GONE
                stopButton.visibility = View.GONE
                uninstallButton.visibility = View.GONE
                versionText.visibility = View.GONE
            }
            AgentManager.InstallState.INSTALLING -> {
                statusText.text = ctx.getString(R.string.agent_state_installing)
                statusText.setTextColor(0xFF8B5CF6.toInt())
                primaryButton.isEnabled = false
                primaryButton.setText(R.string.agent_install)
                launchButton.visibility = View.GONE
                stopButton.visibility = View.GONE
                uninstallButton.visibility = View.GONE
            }
            AgentManager.InstallState.UPDATING -> {
                statusText.text = ctx.getString(R.string.agent_state_updating)
                statusText.setTextColor(0xFF8B5CF6.toInt())
                primaryButton.isEnabled = false
                primaryButton.setText(R.string.agent_update)
                launchButton.visibility = View.GONE
                stopButton.visibility = View.GONE
                uninstallButton.visibility = View.GONE
            }
            AgentManager.InstallState.FAILED -> {
                statusText.text = ctx.getString(R.string.agent_state_failed)
                statusText.setTextColor(0xFFF87171.toInt())
                primaryButton.isEnabled = true
                primaryButton.setText(R.string.agent_retry)
                launchButton.visibility = View.GONE
                stopButton.visibility = View.GONE
                uninstallButton.visibility = View.GONE
            }
            AgentManager.InstallState.INSTALLED -> {
                statusText.text = if (status.running) ctx.getString(R.string.agent_state_running)
                else ctx.getString(R.string.agent_state_installed)
                statusText.setTextColor(if (status.running) 0xFF34D399.toInt() else 0xFF34D399.toInt())
                primaryButton.setText(R.string.agent_update)
                primaryButton.isEnabled = !status.running
                primaryButton.visibility = View.VISIBLE
                launchButton.isEnabled = !status.running
                launchButton.visibility = if (status.running) View.GONE else View.VISIBLE
                stopButton.visibility = if (status.running) View.VISIBLE else View.GONE
                uninstallButton.isEnabled = !status.running
                uninstallButton.visibility = if (status.running) View.GONE else View.VISIBLE
                versionText.text = ctx.getString(R.string.agent_version, status.version ?: "?")
                versionText.visibility = View.VISIBLE
            }
        }

        val error = status.error
        val detail = status.detail
        when {
            error != null -> {
                detailText.text = error
                detailText.setTextColor(0xFFF87171.toInt())
                detailText.visibility = View.VISIBLE
            }
            detail.isNotBlank() && status.installState == AgentManager.InstallState.INSTALLING -> {
                detailText.text = detail
                detailText.setTextColor(0xFF94A3B8.toInt())
                detailText.visibility = View.VISIBLE
            }
            else -> detailText.visibility = View.GONE
        }

        if (status.running && (status.cpuPercent != null || status.rssMb != null)) {
            resourceText.text = context.getString(
                R.string.agent_resources,
                String.format("%.1f", status.cpuPercent ?: 0.0),
                String.format("%.0f", status.rssMb ?: 0.0)
            )
            resourceText.visibility = View.VISIBLE
        } else {
            resourceText.visibility = View.GONE
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun glowButton(label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = label
            textSize = 12f
            isClickable = true
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF8B5CF6.toInt())
            setTextColor(0xFFF1F5F9.toInt())
            cornerRadius = dp(10)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
            lp.marginEnd = dp(6)
            layoutParams = lp
            setOnClickListener { onClick() }
        }

    private fun ghostButton(label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = label
            textSize = 12f
            isClickable = true
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF26334D.toInt())
            setTextColor(0xFFF1F5F9.toInt())
            cornerRadius = dp(10)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
            lp.marginEnd = dp(6)
            layoutParams = lp
            setOnClickListener { onClick() }
        }
}