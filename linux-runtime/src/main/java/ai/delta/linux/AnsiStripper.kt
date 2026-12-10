package ai.delta.linux

/**
 * Minimal ANSI/VT100 handling for DELTA's terminal view.
 *
 * Phase 1 renders a plain-text stream: CSI/OSC sequences are removed, a
 * lone carriage return keeps the last segment of its line (terminal
 * overwrite approximation), CR/LF normalise to newlines. A full VT100
 * screen buffer (cursor addressing, alternate screen, colors) lands with
 * the Phase 3 UI polish — the session itself already speaks real PTY
 * protocol, so upgrading the renderer later changes nothing else.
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
        s = s.replace("\u0007", "")       // bell
        s = s.replace("\r\n", "\n")        // CRLF → LF
        // Lone CR = carriage return: keep the last segment of each line.
        s = s.split("\n").joinToString("\n") { line ->
            if (line.contains('\r')) line.substringAfterLast('\r') else line
        }
        s = s.replace("\b", "")            // backspace (naive)
        return s
    }
}