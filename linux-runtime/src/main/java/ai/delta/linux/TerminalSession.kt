package ai.delta.linux

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Interactive terminal session inside the DELTA Linux environment.
 *
 * PTY strategy (validated on-device): the guest command runs under
 * `script -qfc <shell> /dev/null`, which allocates a real /dev/pts
 * terminal inside the PRoot guest, so interactive programs (bash prompts,
 * colors, cursor keys, full-screen TUIs) behave like a genuine terminal.
 * DELTA's own PTY-less fallback runs the shell directly when util-linux is
 * missing.
 *
 * Note: window resizing cannot be signalled through script(1)'s pipe, so
 * the session advertises a fixed 80x24 geometry via COLUMNS/LINES env.
 */
class TerminalSession(
    private val env: ProotEnvironment,
    private val shell: String = "/bin/bash --login"
) {

    sealed class Event {
        data class Output(val text: String) : Event()
        data class Exited(val code: Int) : Event()
        data class Failed(val message: String) : Event()
    }

    private val _events = MutableSharedFlow<Event>(
        replay = 0,
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<Event> = _events.asSharedFlow()

    @Volatile
    private var process: Process? = null

    val isRunning: Boolean get() = process?.let { it.isAlive } == true

    /**
     * Attaches to an externally started process (e.g. an agent session
     * launched by AgentManager). Reads its output and writes to its input;
     * does not own the process lifecycle.
     */
    fun attach(proc: Process) {
        stop()
        process = proc
        spawnReader(proc)
    }

    /** Starts the session. Emits [Event.Output] chunks and a final [Event.Exited]. */
    fun start(usePty: Boolean = true) {
        stop()
        val command = if (usePty) {
            listOf("/bin/bash", "-c", "exec script -qfc ${quote(shell)} /dev/null")
        } else {
            // Fallback when util-linux/script is missing: plain pipes, no PTY.
            listOf("/bin/bash", "--login", "-i")
        }
        val proc = try {
            env.processBuilder(command).start()
        } catch (t: Throwable) {
            _events.tryEmit(Event.Failed("Could not start session: ${t.message}"))
            return
        }
        process = proc
        spawnReader(proc)
    }

    private fun spawnReader(proc: Process) {
        val decoder: CharsetDecoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)

        val reader = Thread {
            val buffer = CharBuffer.allocate(8192)
            val byteBuf = ByteArray(8192)
            try {
                val input = proc.inputStream
                while (true) {
                    val read = input.read(byteBuf)
                    if (read < 0) break
                    buffer.clear()
                    decoder.decode(java.nio.ByteBuffer.wrap(byteBuf, 0, read), buffer, false)
                    decoder.flush(buffer)
                    if (buffer.position() > 0) {
                        val text = buffer.flip().toString()
                        _events.tryEmit(Event.Output(text))
                    }
                }
            } catch (_: Exception) {
                // Process destroyed: expected on stop().
            } finally {
                val code = runCatching { proc.waitFor() }.getOrDefault(-1)
                _events.tryEmit(Event.Exited(code))
            }
        }
        reader.isDaemon = true
        reader.name = "delta-terminal-reader"
        reader.start()
    }

    /** Sends user input (keystrokes, including \r for Enter, \x7f for Backspace). */
    fun write(text: String) {
        val proc = process ?: return
        runCatching {
            proc.outputStream.write(text.toByteArray(StandardCharsets.UTF_8))
            proc.outputStream.flush()
        }
    }

    fun stop() {
        process?.destroy()
        process = null
    }

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}