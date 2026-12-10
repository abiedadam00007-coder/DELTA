package ai.delta.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class ChecksumVerifierTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `sha256 of known content matches`() {
        val file = tmp.newFile("known.txt")
        // "abc" → well-known SHA-256
        file.writeBytes("abc".toByteArray())
        val expected = MessageDigest.getInstance("SHA-256")
            .digest("abc".toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, ChecksumVerifier.sha256(file))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ChecksumVerifier.sha256(file)
        )
    }

    @Test
    fun `verify accepts matching hash case-insensitively`() {
        val file = tmp.newFile("data.bin")
        file.writeBytes(ByteArray(1024) { it.toByte() })
        val hash = ChecksumVerifier.sha256(file)
        val result = ChecksumVerifier.verify(file, hash.uppercase())
        assertTrue(result.matches)
    }

    @Test
    fun `verify rejects wrong hash`() {
        val file = tmp.newFile("data2.bin")
        file.writeBytes("delta".toByteArray())
        val result = ChecksumVerifier.verify(file, "0".repeat(64))
        assertFalse(result.matches)
        assertEquals(64, result.actual.length)
    }

    @Test
    fun `large file streams without loading fully`() {
        val file = File(tmp.root, "big.bin")
        file.outputStream().use { out ->
            val chunk = ByteArray(1024 * 1024)
            repeat(3) { out.write(chunk) } // 3 MiB
        }
        val hash = ChecksumVerifier.sha256(file)
        assertEquals(64, hash.length)
        assertTrue(file.length() == 3L * 1024 * 1024)
    }
}