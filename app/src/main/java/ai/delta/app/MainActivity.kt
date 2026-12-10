package ai.delta.app

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import ai.delta.agents.AgentId
import ai.delta.agents.AgentManager
import ai.delta.linux.AnsiStripper
import ai.delta.linux.LinuxRuntime
import ai.delta.linux.ProotEnvironment
import ai.delta.linux.RootfsSpec
import ai.delta.linux.TerminalSession
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * DELTA single activity. Phase 1-2 flow:
 *  - first run: professional setup screen (download → verify → extract →
 *    configure → test the real PRoot/Ubuntu environment),
 *  - after READY: home with environment info, self-test runner, Linux
 *    terminal and the Agents screen (install/launch/stop Claude Code,
 *    Codex, OpenCode inside the guest).
 *  - Phase 3 replaces the home with the chat experience.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var runtime: LinuxRuntime
    private lateinit var root: LinearLayout

    private enum class Screen { SETUP, HOME, AGENTS, TERMINAL }
    private var currentScreen: Screen? = null
    private var terminalSession: TerminalSession? = null
    private var terminalReturnScreen: Screen = Screen.HOME
    private var pendingTerminalAttach: Process? = null
    private var pendingTerminalLabel: String? = null
    private var agentsRefreshed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -1)
            setBackgroundResource(ai.delta.designsystem.R.drawable.bg_delta_gradient)
        }
        setContentView(root)
        runtime = LinuxRuntime.getInstance(this)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                runtime.state.collect { state ->
                    val target = if (state.stage == LinuxRuntime.Stage.READY) Screen.HOME else Screen.SETUP
                    // Don't yank the user out of an open terminal/agents screen.
                    if (currentScreen != target && currentScreen != Screen.TERMINAL && currentScreen != Screen.AGENTS) {
                        showScreen(target)
                    }
                    if (currentScreen == Screen.SETUP) bindSetup(state)
                }
            }
        }
    }

    override fun onDestroy() {
        terminalSession?.stop()
        super.onDestroy()
    }

    // ---- screen switching ---------------------------------------------------

    private fun showScreen(screen: Screen) {
        if (currentScreen == screen && screen != Screen.TERMINAL) return
        currentScreen = screen
        root.removeAllViews()
        when (screen) {
            Screen.SETUP -> bindSetupView()
            Screen.HOME -> bindHomeView()
            Screen.AGENTS -> bindAgentsView()
            Screen.TERMINAL -> bindTerminalView()
        }
        if (root.childCount > 0) animateIn(root.getChildAt(root.childCount - 1))
    }

    /** Smooth fade + rise for every screen change (DELTA motion language). */
    private fun animateIn(view: View) {
        view.alpha = 0f
        view.translationY = 20f
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(ai.delta.designsystem.DeltaBranding.MOTION_MEDIUM_MS)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    // ---- setup screen ---------------------------------------------------------

    private val stageOrder = listOf(
        LinuxRuntime.Stage.DOWNLOADING to ai.delta.app.R.string.stage_download,
        LinuxRuntime.Stage.VERIFYING to ai.delta.app.R.string.stage_verify,
        LinuxRuntime.Stage.EXTRACTING to ai.delta.app.R.string.stage_extract,
        LinuxRuntime.Stage.CONFIGURING to ai.delta.app.R.string.stage_configure,
        LinuxRuntime.Stage.TESTING to ai.delta.app.R.string.stage_test,
        LinuxRuntime.Stage.READY to ai.delta.app.R.string.stage_ready,
    )

    private var stageRows = listOf<View>()
    private var progressBar: ProgressBar? = null
    private var detailText: TextView? = null
    private var errorCard: LinearLayout? = null
    private var errorFriendly: TextView? = null
    private var pauseButton: MaterialButton? = null

    private fun bindSetupView() {
        val view = layoutInflater.inflate(ai.delta.app.R.layout.view_setup, root, false)
        root.addView(view)

        val storage = runtime.storageInfo()
        view.findViewById<TextView>(ai.delta.app.R.id.storage_required).text =
            LinuxRuntime.formatBytes(storage.requiredBytes)
        view.findViewById<TextView>(ai.delta.app.R.id.storage_available).text =
            LinuxRuntime.formatBytes(storage.availableBytes)

        val stageList = view.findViewById<LinearLayout>(ai.delta.app.R.id.stage_list)
        stageRows = stageOrder.map { (_, labelRes) ->
            layoutInflater.inflate(ai.delta.app.R.layout.view_stage_row, stageList, false).apply {
                findViewById<TextView>(ai.delta.app.R.id.stage_label).setText(labelRes)
                stageList.addView(this)
            }
        }

        progressBar = view.findViewById(ai.delta.app.R.id.setup_progress)
        detailText = view.findViewById(ai.delta.app.R.id.setup_detail)
        errorCard = view.findViewById(ai.delta.app.R.id.error_card)
        errorFriendly = view.findViewById(ai.delta.app.R.id.error_friendly)
        pauseButton = view.findViewById(ai.delta.app.R.id.btn_pause_resume)

        pauseButton?.setOnClickListener {
            if (runtime.state.value.paused) runtime.resume() else runtime.pause()
        }

        view.findViewById<MaterialButton>(ai.delta.app.R.id.btn_error_details).setOnClickListener {
            showTechnicalDetails()
        }
        view.findViewById<MaterialButton>(ai.delta.app.R.id.btn_error_repair).setOnClickListener {
            logToInstall("user triggered auto-repair")
            runtime.repair()
        }
        view.findViewById<MaterialButton>(ai.delta.app.R.id.btn_error_retry).setOnClickListener {
            logToInstall("user triggered retry")
            runtime.start()
        }

        runtime.start()
    }

    private fun logToInstall(message: String) {
        // Best-effort: the runtime log lives in app-private storage; the UI
        // only needs the action recorded for post-mortem debugging.
        runCatching {
            val f = java.io.File(filesDir, "delta-linux/logs/install.log")
            f.parentFile?.mkdirs()
            f.appendText("${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())} UI: $message\n")
        }
    }

    /** Technical error + install-log tail in a scrollable dialog. */
    private fun showTechnicalDetails() {
        val state = runtime.state.value
        val scroll = ScrollView(this).apply {
            val tv = TextView(context).apply {
                text = buildString {
                    appendLine("Stage: ${state.stage}")
                    appendLine("Error: ${state.error ?: "(none)"}")
                    appendLine()
                    appendLine("--- install log (last 200 lines) ---")
                    append(runtime.recentLog(200))
                }
                textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(0xFF94A3B8.toInt())
                setPadding(24, 24, 24, 24)
                setTextIsSelectable(true)
            }
            addView(tv)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.setup_error_details)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun bindSetup(state: LinuxRuntime.State) {
        val currentIndex = stageOrder.indexOfFirst { it.first == state.stage }
        stageRows.forEachIndexed { index, row ->
            val icon = row.findViewById<ImageView>(ai.delta.app.R.id.stage_icon)
            val stateLabel = row.findViewById<TextView>(ai.delta.app.R.id.stage_state)
            when {
                state.stage == LinuxRuntime.Stage.READY || (currentIndex >= 0 && index < currentIndex) -> {
                    icon.setImageResource(ai.delta.designsystem.R.drawable.ic_stage_done)
                    stateLabel.setText(ai.delta.app.R.string.stage_done)
                }
                index == currentIndex -> {
                    icon.setImageResource(ai.delta.designsystem.R.drawable.ic_stage_active)
                    stateLabel.setText(
                        if (state.paused) ai.delta.app.R.string.stage_paused
                        else ai.delta.app.R.string.stage_running
                    )
                }
                else -> {
                    icon.setImageResource(ai.delta.designsystem.R.drawable.ic_stage_pending)
                    stateLabel.setText(ai.delta.app.R.string.stage_waiting)
                }
            }
        }
        progressBar?.progress = (state.progress * 1000).toInt()
        detailText?.text = state.detail
        val friendly = state.friendlyError
        if (state.stage == LinuxRuntime.Stage.FAILED && friendly != null) {
            errorCard?.visibility = View.VISIBLE
            errorFriendly?.text = friendly
        } else {
            errorCard?.visibility = View.GONE
        }
        pauseButton?.setText(
            if (state.paused) ai.delta.app.R.string.setup_resume
            else ai.delta.app.R.string.setup_pause
        )
        pauseButton?.isEnabled = state.stage != LinuxRuntime.Stage.IDLE &&
            state.stage != LinuxRuntime.Stage.READY &&
            state.stage != LinuxRuntime.Stage.FAILED
    }

    // ---- home screen ----------------------------------------------------------

    private fun bindHomeView() {
        val view = layoutInflater.inflate(ai.delta.app.R.layout.view_home, root, false)
        root.addView(view)
        view.findViewById<TextView>(ai.delta.app.R.id.home_env_info).text =
            getString(ai.delta.app.R.string.home_env_ready, RootfsSpec.DISPLAY_NAME, RootfsSpec.ARCH)

        view.findViewById<MaterialButton>(ai.delta.app.R.id.btn_selftest).setOnClickListener { button ->
            val output = view.findViewById<TextView>(ai.delta.app.R.id.selftest_output)
            output.visibility = View.VISIBLE
            output.text = getString(ai.delta.app.R.string.selftest_running)
            button.isEnabled = false
            lifecycleScope.launch {
                val results = runtime.runSelfTests()
                output.text = buildString {
                    results.forEach { r ->
                        append(if (r.passed) "✓ " else "✗ ")
                        append(r.name)
                        append(" — ")
                        append(r.detail)
                        append('\n')
                    }
                    val failed = results.count { !it.passed }
                    append('\n')
                    append(
                        if (failed == 0) getString(ai.delta.app.R.string.selftest_all_passed)
                        else getString(ai.delta.app.R.string.selftest_some_failed, failed)
                    )
                }
                button.isEnabled = true
            }
        }

        view.findViewById<MaterialButton>(ai.delta.app.R.id.btn_terminal).setOnClickListener {
            terminalReturnScreen = Screen.HOME
            pendingTerminalAttach = null
            pendingTerminalLabel = null
            showScreen(Screen.TERMINAL)
        }

        view.findViewById<MaterialButton>(ai.delta.app.R.id.btn_agents).setOnClickListener {
            showScreen(Screen.AGENTS)
        }
    }

    // ---- agents screen ----------------------------------------------------------

    private fun bindAgentsView() {
        val view = layoutInflater.inflate(ai.delta.app.R.layout.view_agents, root, false)
        root.addView(view)
        val container = view.findViewById<LinearLayout>(ai.delta.app.R.id.agents_container)

        val manager = AgentManager.getInstance(this)
        val cards = HashMap<AgentId, AgentCard>()
        for (agent in AgentId.entries) {
            val card = AgentCard(this, agent) { action -> handleAgentAction(agent, action) }
            container.addView(card.build())
            cards[agent] = card
        }

        if (!agentsRefreshed) {
            agentsRefreshed = true
            lifecycleScope.launch { manager.refresh() }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    manager.statuses.collect { statuses ->
                        statuses.forEach { (agent, status) -> cards[agent]?.bind(status) }
                    }
                }
                launch {
                    while (isActive) {
                        manager.sampleResources()
                        delay(2000)
                    }
                }
            }
        }
    }

    private fun handleAgentAction(agent: AgentId, action: AgentCard.AgentAction) {
        val manager = AgentManager.getInstance(this)
        when (action) {
            AgentCard.AgentAction.INSTALL, AgentCard.AgentAction.UPDATE -> {
                Toast.makeText(this, "${agent.displayName}: ${if (action == AgentCard.AgentAction.INSTALL) "installing…" else "updating…"}", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val result = if (action == AgentCard.AgentAction.INSTALL) manager.install(agent) else manager.update(agent)
                    result.onFailure { t ->
                        Toast.makeText(this@MainActivity, "Failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            AgentCard.AgentAction.UNINSTALL -> {
                lifecycleScope.launch {
                    manager.uninstall(agent).onFailure { t ->
                        Toast.makeText(this@MainActivity, "Failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            AgentCard.AgentAction.STOP -> manager.stop(agent)
            AgentCard.AgentAction.LAUNCH -> {
                manager.interactiveProcess(agent)
                    .onSuccess { proc ->
                        terminalReturnScreen = Screen.AGENTS
                        pendingTerminalAttach = proc
                        pendingTerminalLabel = agent.displayName
                        showScreen(Screen.TERMINAL)
                    }
                    .onFailure { t ->
                        Toast.makeText(this, t.message, Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    // ---- terminal screen --------------------------------------------------------

    private fun bindTerminalView() {
        val view = layoutInflater.inflate(ai.delta.app.R.layout.view_terminal, root, false)
        root.addView(view)

        val title = view.findViewById<TextView>(ai.delta.app.R.id.term_title)
        val label = pendingTerminalLabel
        title.text = if (label != null) getString(ai.delta.app.R.string.terminal_title_agent, label)
        else getString(ai.delta.app.R.string.terminal_title)

        val output = view.findViewById<TextView>(ai.delta.app.R.id.term_output)
        val scroll = view.findViewById<ScrollView>(ai.delta.app.R.id.term_scroll)
        val input = view.findViewById<EditText>(ai.delta.app.R.id.term_input)

        val session = TerminalSession(ProotEnvironment(this))
        terminalSession = session
        output.text = ""
        val attach = pendingTerminalAttach
        pendingTerminalAttach = null
        if (attach != null) session.attach(attach) else session.start()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                session.events.collect { event ->
                    when (event) {
                        is TerminalSession.Event.Output -> {
                            output.append(AnsiStripper.strip(event.text))
                            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                        }
                        is TerminalSession.Event.Exited -> {
                            output.append("\n[exit ${event.code}]")
                        }
                        is TerminalSession.Event.Failed -> {
                            Toast.makeText(this@MainActivity, event.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

        val send = {
            val text = input.text.toString()
            if (text.isNotEmpty()) {
                session.write("$text\r")
                input.setText("")
            }
        }
        view.findViewById<MaterialButton>(ai.delta.app.R.id.term_send).setOnClickListener { send() }
        input.setOnEditorActionListener { _, _, _ -> send(); true }
        view.findViewById<MaterialButton>(ai.delta.app.R.id.term_stop).setOnClickListener {
            session.stop()
            showScreen(terminalReturnScreen)
        }
    }
}