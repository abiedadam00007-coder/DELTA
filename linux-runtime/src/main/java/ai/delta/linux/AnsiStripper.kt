package ai.delta.linux

/**
 * Minimal ANSI/VT100 handling for DELTA's terminal view.
 *
 * Phase 1 renders a plain-text stream: CSI/OSC sequences are removed, CR
 * and BS are normalised so output stays readable. A full VT100 screen
 * buffer (cursor addressing, alternate screen, colors) lands with the
 * Phase 3 chat/terminal polish — the session itself already speaks real
 * PTY protocol, so upgrading the renderer later changes nothing else.
 */
object AnsiStripper {

    private val CSI_REGEX = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    private val OSC_REGEX = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)?")
    private val OTHER_ESCAPES = Regex("\u001B[@-Z\\\\-_]")

    fun strip(input: String): String {
        var s = input
        s = OSC_REGEX.replace(s, "")
        s = CSI_REGEX.replace(s, "")
        s = OTHER_ESCAPES.replace(s, "")
        // Carriage returns overwrite the current line in a real terminal;
        // for the plain renderer keep the last segment.
        s = s.replace(Regex("[^\r\n]*\r(?![^\r\n])")) { m ->
            m.value.substringAfterLast('\r')
        }
        return s
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace("\b\b", "")
            .replace("", "")
    }
}