package trashpanda.engine.scan

import trashpanda.platform.volumes.DriveVolume
import trashpanda.platform.volumes.Volumes
import java.nio.file.Path

/**
 * Multi-volume awareness. The real enumeration lives in the platform module
 * (Windows drive types / Linux mountinfo); this keeps the engine-facing shape.
 */
object Drives {

    data class Drive(val root: Path, val totalBytes: Long, val freeBytes: Long) {
        val label: String get() = root.toString()
    }

    /** Every fixed, usable volume (Windows drives, Linux fixed mounts). */
    fun fixedDrives(): List<Drive> = fixedVolumes().map {
        Drive(Path.of(it.root), it.totalBytes, it.freeBytes)
    }

    fun fixedVolumes(): List<DriveVolume> = Volumes.list().filter { it.isScanTarget }
}
