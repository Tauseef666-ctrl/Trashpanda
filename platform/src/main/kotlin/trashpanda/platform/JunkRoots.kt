package trashpanda.platform

import trashpanda.platform.volumes.DriveVolume
import java.nio.file.Files
import java.nio.file.Path

/**
 * The scan roots Trashpanda is allowed to walk — one place, both operating systems.
 *
 * FAST ("temp + caches") is the everyday read-only sweep. DEEP only ever uses the
 * mounts belonging to the volume the user explicitly ticked. On Linux a whole-root
 * walk would be millions of files and countless permission denials, so "deep" means
 * every *junk-bearing* mount of that disk, not `/usr` cosplay.
 */
object JunkRoots {

    private fun home(): Path = Path.of(System.getProperty("user.home"))

    private fun envPath(name: String, fallback: Path): Path =
        System.getenv(name)?.takeIf { it.isNotBlank() }?.let { Path.of(it) } ?: fallback

    private fun cacheHome(): Path = envPath("XDG_CACHE_HOME", home().resolve(".cache"))

    fun homeTemp(): List<Path> = if (Platform.isWindows) {
        val local = System.getenv("LOCALAPPDATA") ?: (home().toString() + "\\AppData\\Local")
        listOf(Path.of(local, "Temp"))
    } else {
        listOf(Path.of("/tmp"), Path.of("/var/tmp"))
    }

    /** FAST roots: user caches + temp only, never Documents/Desktop/source trees. */
    fun fast(): List<Path> = if (Platform.isWindows) {
        val local = System.getenv("LOCALAPPDATA") ?: (home().toString() + "\\AppData\\Local")
        listOfNotNull(
            Path.of(local, "Temp"),
            Path.of(local, "CrashDumps"),
            Path.of(local, "Microsoft", "Windows", "WER", "ReportQueue"),
            Path.of(local, "Microsoft", "Windows", "WER", "ReportArchive"),
        )
    } else {
        val h = home()
        val c = cacheHome()
        listOf(
            c,
            h.resolve(".npm"),
            h.resolve(".cargo").resolve("registry"),
            h.resolve(".gradle").resolve("caches"),
            h.resolve(".gradle").resolve("wrapper"),
            h.resolve(".m2").resolve("repository"),
            h.resolve(".local/share/pnpm/store"),
            h.resolve(".bun/install/cache"),
            h.resolve(".conda/pkgs"),
            h.resolve(".var/app"),
            h.resolve(".local/share/Steam/steamapps/shadercache"),
            h.resolve(".steam/steam/steamapps/shadercache"),
            Path.of("/tmp"),
            Path.of("/var/tmp"),
        ).distinct()
    }

    /**
     * DEEP roots for ONE ticked volume. Only mounts that actually belong to that
     * volume are considered; a home cache never leaks into an unrelated disk sweep.
     */
    fun deep(volume: DriveVolume): List<Path> = if (Platform.isWindows) {
        val root = Path.of(volume.root)
        listOf(root.resolve("Windows").resolve("Temp"), root)
    } else {
        val home = home().toAbsolutePath()
        val out = mutableListOf<Path>()
        val mounts = volume.mounts.map { Path.of(it) }

        // Home caches are only part of THIS volume when they live on the same
        // device. A path-prefix check is not enough: /var/tmp and /var/cache can
        // be under the home prefix but on the system disk, and picking /tmp must
        // never side-sweep them.
        if (mounts.any { home.startsWith(it) }) {
            val devs = mounts.mapNotNull { deviceOf(it) }.toSet()
            out.addAll(fast().filter { f ->
                val dev = deviceOf(f)
                f.toString() != "/tmp" && dev != null && dev in devs
            })
        }

        mounts.forEach { mount ->
            when (mount.toString()) {
                "/", "/boot", "/boot/efi", "/home", "/root", "/srv", "/var/log" -> Unit
                "/tmp", "/var/tmp", "/var/cache" -> out.add(mount)
                else -> out.add(mount) // data disk: the whole mount is a legitimate sweep target
            }
        }
        out.distinct().filter { runCatching { Files.isDirectory(it) }.getOrDefault(false) }
    }

    /** Linux device id — the only reliable "same filesystem" test for a path. */
    private fun deviceOf(path: Path): Long? = runCatching {
        (Files.getAttribute(path, "unix:dev") as Number).toLong()
    }.getOrNull()
}
