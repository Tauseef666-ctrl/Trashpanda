package trashpanda.platform.volumes

/**
 * One real, user-visible volume with its true storage type.
 *
 * On Windows [root] is a drive root (`C:\`). On Linux it is the volume's primary
 * mountpoint (`/`, `/boot`, `/mnt/data`) — a btrfs disk with several subvolume mounts
 * is still ONE volume, because they share one pool of free space. [mounts] keeps the
 * whole mount set so a deep sweep can look at every safe junk location on that disk.
 */
data class DriveVolume(
    val root: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val kind: Kind,
    /** Filesystem spelling for display (`BTRFS`, `EXT4`, `NTFS`, `TMPFS`…). */
    val fsType: String = "",
    /** Backing device/source (`/dev/sda2`, `nas:/export`); used to de-duplicate pools. */
    val device: String = "",
    /** Every mountpoint this volume currently contributes (Linux subvolumes included). */
    val mounts: List<String> = listOf(root),
) {
    enum class Kind(val label: String) {
        FIXED("Fixed"),
        REMOVABLE("Removable"),
        NETWORK("Network"),
        CD_ROM("Optical"),
        RAM("RAM"),
        OTHER("Other"),
    }

    /**
     * Deep-scan targets: real fixed disks and the RAM-backed /tmp (a genuine junk
     * surface). Network shares and removable media are never swept behind the user's
     * back.
     */
    val isScanTarget: Boolean get() = kind == Kind.FIXED || kind == Kind.RAM

    /** "/" for the system disk, otherwise the shortest mountpoint. */
    val label: String get() = root
}
