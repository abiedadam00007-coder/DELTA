package ai.delta.linux

import org.junit.Assert.assertEquals
import org.junit.Test

class AnsiStripperTest {

    @Test
    fun `strips CSI color sequences`() {
        val input = "[31mRED[0m and [1;32mGREEN[0m"
        assertEquals("RED and GREEN", AnsiStripper.strip(input))
    }

    @Test
    fun `strips cursor movement sequences`() {
        val input = "hello[2K[1A[10GX"
        assertEquals("helloX", AnsiStripper.strip(input))
    }

    @Test
    fun `normalizes CR LF to newline`() {
        assertEquals("line1\nline2\n", AnsiStripper.strip("line1\r\nline2\r\n"))
    }

    @Test
    fun `keeps last segment on carriage return overwrite`() {
        // Progress-bar style: "50%\r100%" should render as "100%"
        val input = "Downloading 50%\rDownloading 100%"
        val out = AnsiStripper.strip(input)
        assertEquals("Downloading 100%", out)
    }

    @Test
    fun `strips OSC title sequences`() {
        val input = "]0;titlevisible"
        assertEquals("visible", AnsiStripper.strip(input))
    }

    @Test
    fun `plain text passes through unchanged`() {
        val input = "Ubuntu 24.04.5 LTS\naarch64\n"
        assertEquals(input, AnsiStripper.strip(input))
    }
}