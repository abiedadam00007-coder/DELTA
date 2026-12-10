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
import ai.delta.linux.AnsiStripper
import ai.delta.linux.LinuxRuntime
import ai.delta.linux.ProotEnvironment
import ai.delta.linux.RootfsSpec
import ai.delta.linux.TerminalSession
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

/**
 * DELTA single activity. Phase 1 flow:
 *  - first run: professional setup screen (download → verify → extract →
 *    configure → test the real PRoot/Ubuntu environment),
 *  - after READY: home with environment info, full self-test runner and a
 *    real terminal into the guest,
 *  - later phases replace the home with chat/agents navigation.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var runtime: LinuxRuntime
    private lateinit var root: LinearLayout

    private enum class Screen { SETUP, HOME, TERMINAL }
    private var currentScreen: Screen? = null
    private var terminalSession: TerminalSession? = null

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
                    when (state.stage) {
                        LinuxRuntime.Stage.READY -> showScreen(Screen.HOME)
                        LinuxRuntime.Stage.FAILED -> showScreen(Screen.SETUP)
                        else -> showScreen(Screen.SETUP)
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
        if (currentScreen == screen) return
        currentScreen = screen
        root.removeAllViews()
        when (screen) {
            Screen.SETUP -> bindSetupView()
            Screen.HOME -> bindHomeView()
            Screen.TERMINAL -> bindTerminalView()
        }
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
    private var errorText: TextView? = null
    private var pauseButton: MaterialButton? = null
    private var retryButton: MaterialButton? = null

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
        errorText = view.findViewById(ai.delta.app.R.id.setup_error)
        pauseButton = view.findViewById(ai.delta.app.R.id.btn_pause_resume)
        retryButton = view.findViewById(ai.delta.app.R.id.btn_retry)

        pauseButton?.setOnClickListener {
            if (runtime.state.value.paused) runtime.resume() else runtime.pause()
        }
        retryButton?.setOnClickListener { runtime.repair() }

        if (!runtime.start()) {
            // Already ready between frames; collector will switch screens.
        }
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
        val error = state.error
        errorText?.visibility = if (error != null) View.VISIBLE else View.GONE
        errorText?.text = error ?: ""
        pauseButton?.setText(
            if (state.paused) ai.delta.app.R.string.setup_resume
            else ai.delta.app.R.string.setup_pause
        )
        pauseButton?.isEnabled = state.stage != LinuxRuntime.Stage.IDLE &&
            state.stage != LinuxRuntime.Stage.READY
        retryButton?.visibility =
            if (state.stage == LinuxRuntime.Stage.FAILED) View.VISIBLE else View.GONE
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
            showScreen(Screen.TERMINAL)
        }
    }

    // ---- terminal screen --------------------------------------------------------

    private fun bindTerminalView() {
        val view = layoutInflater.inflate(ai.delta.app.R.layout.view_terminal, root, false)
        root.addView(view)

        val output = view.findViewById<TextView>(ai.delta.app.R.id.term_output)
        val scroll = view.findViewById<ScrollView>(ai.delta.app.R.id.term_scroll)
        val input = view.findViewById<EditText>(ai.delta.app.R.id.term_input)

        val session = TerminalSession(ProotEnvironment(this))
        terminalSession = session
        output.text = ""
        session.start()

        lifecycleScope.launch {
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
            showScreen(Screen.HOME)
        }
    }
}