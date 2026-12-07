package trashpanda.platform

/**
 * The tiny bit of OS identity the rest of the app is allowed to branch on.
 * Everything else stays behind an abstraction so a Linux run never touches a
 * Windows-only native library (and vice versa).
 */
object Platform {

    private val osName: String = System.getProperty("os.name").orEmpty().lowercase()

    val isWindows: Boolean = osName.contains("win")
    val isLinux: Boolean = osName.contains("linux")
    val isMac: Boolean = osName.contains("mac") || osName.contains("darwin")

    /** Human label for receipts and the UI. */
    val label: String = when {
        isWindows -> "Windows"
        isLinux -> "Linux"
        isMac -> "macOS"
        else -> osName.ifBlank { "unknown" }
    }
}
