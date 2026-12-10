package ai.delta.linux

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Streaming SHA-256 verification for downloaded archives.
 * Reads in 64 KiB chunks so multi-hundred-MB files never load into memory.
 */
object ChecksumVerifier {

    private const val CHUNK = 64 * 1024

    /** Computes the SHA-256 of [file] as lowercase hex. */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Verifies [file] against [expectedHex] (case-insensitive).
     * Returns the computed hash so callers can log mismatches.
     */
    fun verify(file: File, expectedHex: String): VerificationResult {
        val actual = sha256(file)
        return VerificationResult(
            matches = actual.equals(expectedHex, ignoreCase = true),
            actual = actual,
            expected = expectedHex.lowercase()
        )
    }

    data class VerificationResult(
        val matches: Boolean,
        val actual: String,
        val expected: String
    )
}