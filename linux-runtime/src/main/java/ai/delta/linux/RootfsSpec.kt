package ai.delta.linux

/**
 * Pinned specification of the Linux distribution DELTA installs.
 *
 * Ubuntu 24.04.5 LTS "Noble Numbat" base rootfs, official arm64 image from
 * cdimage.ubuntu.com. The SHA-256 below is taken from the official
 * SHA256SUMS file published next to the release:
 *   https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/SHA256SUMS
 *
 * Never change the URL/SHA pair without updating docs/LINUX-RUNTIME.md and
 * re-verifying against the official checksums.
 */
object RootfsSpec {
    const val SPEC_ID = "ubuntu-24.04.5-arm64"
    const val DISPLAY_NAME = "Ubuntu 24.04.5 LTS"
    const val ARCH = "aarch64"

    const val DOWNLOAD_URL =
        "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"

    const val FILE_NAME = "ubuntu-base-24.04.5-base-arm64.tar.gz"

    const val SHA256 =
        "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"

    /** Compressed archive size in bytes (official image, verified 2026-12-10). */
    const val ARCHIVE_SIZE_BYTES = 29_936_675L

    /** Approximate extracted rootfs size in bytes. */
    const val EXTRACTED_SIZE_BYTES = 110_000_000L

    /** Extra headroom for apt cache, package installs and agent runtimes. */
    const val SETUP_OVERHEAD_BYTES = 1_500_000_000L

    /** Total storage DELTA asks for during first-run setup. */
    val REQUIRED_BYTES: Long get() = ARCHIVE_SIZE_BYTES + EXTRACTED_SIZE_BYTES + SETUP_OVERHEAD_BYTES

    /**
     * Packages installed during the CONFIGURING stage. util-linux provides
     * script(1), which DELTA uses to give terminal sessions a real PTY.
     */
    val BASE_PACKAGES = listOf(
        "ca-certificates",
        "curl",
        "procps",
        "util-linux",
        "tar",
        "gzip",
        "nano",
        "less",
        "file",
        "iputils-ping",
        "dnsutils",
    )
}