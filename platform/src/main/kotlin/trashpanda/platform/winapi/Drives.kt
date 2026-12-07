package trashpanda.platform.winapi

import trashpanda.platform.volumes.DriveVolume
import trashpanda.platform.volumes.Volumes

typealias DriveVolume = trashpanda.platform.volumes.DriveVolume

/**
 * Backwards-compatible facade. The real enumeration lives in
 * [trashpanda.platform.volumes.Volumes] and now understands Linux mounts too, so
 * every existing `Drives.volumes()` caller keeps working on both operating systems.
 */
object Drives {

    fun volumes(): List<DriveVolume> = Volumes.list()

    /** Fixed volumes only — the DEEP scan scope. */
    fun fixedVolumes(): List<DriveVolume> = volumes().filter { it.isScanTarget }
}
