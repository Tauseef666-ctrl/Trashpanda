package trashpanda.platform

import trashpanda.platform.volumes.DriveVolume
import trashpanda.platform.volumes.Volumes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * DEEP is a per-volume promise: picking one disk or mount must never add roots
 * from another filesystem. These are live-machine tests (the same discipline as
 * the volume enumeration itself) and are skipped on Windows.
 */
class JunkRootsTest {

    private fun deviceOf(path: Path): Long? = runCatching {
        (Files.getAttribute(path, "unix:dev") as Number).toLong()
    }.getOrNull()

    @Test
    fun `every deep root stays on the picked volume's device`() {
        if (Platform.isWindows) return
        val volumes = Volumes.list().filter {
            it.kind == DriveVolume.Kind.FIXED || it.kind == DriveVolume.Kind.REMOVABLE
        }
        assertTrue(volumes.isNotEmpty(), "the live machine should expose at least one volume")

        for (volume in volumes) {
            val devs = volume.mounts.mapNotNull { deviceOf(Path.of(it)) }.toSet()
            assertTrue(devs.isNotEmpty(), "volume ${volume.root} should have at least one readable mount")
            for (root in JunkRoots.deep(volume)) {
                val dev = deviceOf(root)
                assertTrue(
                    dev != null && dev in devs,
                    "root $root for volume ${volume.root} is on a different filesystem (${volume.mounts})",
                )
            }
        }
    }

    @Test
    fun `picking tmp scans exactly tmp when home is elsewhere`() {
        if (Platform.isWindows) return
        val home = Path.of(System.getProperty("user.home")).toAbsolutePath()
        if (home.startsWith("/tmp") || home.startsWith("/var/tmp")) return

        val tmp = Volumes.list().firstOrNull { it.root == "/tmp" } ?: return
        assertEquals(listOf(Path.of("/tmp")), JunkRoots.deep(tmp))
    }
}
