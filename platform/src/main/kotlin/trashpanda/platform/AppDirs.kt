package trashpanda.platform

import java.nio.file.Files
import java.nio.file.Path

/**
 * Trashpanda's own data home (DESIGN §5.8) — nothing outside it is ever written.
 *
 *   Windows: %APPDATA%\Trashpanda\{receipts,logs}
 *   Linux:   $XDG_DATA_HOME/Trashpanda (default ~/.local/share/Trashpanda)
 *
 * Receipts are the undo contract, so the folder must be stable and user-writable
 * without root. It deliberately lives OUTSIDE the Trash itself: emptying the desktop
 * trash can never destroy Trashpanda's own memory of what it moved.
 */
object AppDirs {

    val root: Path by lazy {
        if (Platform.isWindows) {
            val appData = System.getenv("APPDATA")
                ?: (System.getProperty("user.home") + "\\AppData\\Roaming")
            Path.of(appData, "Trashpanda")
        } else {
            val dataHome = System.getenv("XDG_DATA_HOME")
                ?.takeIf { it.isNotBlank() }
                ?.let { Path.of(it) }
                ?: Path.of(System.getProperty("user.home"), ".local", "share")
            dataHome.resolve("Trashpanda")
        }
    }

    val receipts: Path get() = root.resolve("receipts")
    val logs: Path get() = root.resolve("logs")

    /** settings.json (DESIGN §3 "user-visible structure"): theme, exclusions, flags. */
    val settings: Path get() = root.resolve("settings.json")

    /** Creates the layout on demand; callers must treat failures as fatal-to-feature, never as a prompt. */
    fun ensure(): Path {
        Files.createDirectories(receipts)
        Files.createDirectories(logs)
        return root
    }
}
