package trashpanda.platform.volumes

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Kernel32Util
import trashpanda.platform.Platform
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * True volume enumeration + STORAGE TYPE detection, one OS at a time.
 *
 * Windows: GetLogicalDriveStringsW + GetDriveTypeW (no guessing).
 * Linux: /proc/self/mountinfo + sysfs removable flag. Pseudo filesystems are filtered
 * out; a btrfs disk with many subvolume mounts is collapsed into ONE volume so the
 * storage donut never counts the same free space five times.
 *
 * Any failure yields [], never a throw — a missing volume is a UI problem, not a crash.
 */
object Volumes {

    private val NETWORK_FS = setOf(
        "nfs", "nfs4", "cifs", "smb3", "smbfs", "sshfs", "fuse.sshfs", "9p",
        "virtiofs", "fuse.rclone", "fuse.smbnetfs", "afpfs", "davfs",
    )

    private val REAL_FS = setOf(
        "ext2", "ext3", "ext4", "btrfs", "xfs", "f2fs", "vfat", "exfat", "ntfs",
        "ntfs3", "fuseblk", "zfs", "bcachefs", "reiserfs", "jfs", "iso9660", "udf",
    ) + NETWORK_FS + setOf("tmpfs", "ramfs", "zram")

    fun list(): List<DriveVolume> = runCatching {
        if (Platform.isWindows) windowsVolumes() else linuxVolumes()
    }.getOrDefault(emptyList())

    /**
     * If [path] lives on a secondary/data mount (external disk, second SSD, NAS…),
     * returns that mountpoint; otherwise null. Used by the engine's safety gate so a
     * data-disk sweep can still only touch recognizable junk subtrees.
     *
     * The system disk ("/") and OS-owned mounts never count as data surfaces.
     */
    fun dataMountOf(path: Path): Path? {
        if (!Platform.isLinux) return null
        val abs = path.toAbsolutePath().normalize()
        val best = mountRows()
            .filter { it.fsType in REAL_FS && it.fsType !in NETWORK_FS }
            .filter { abs.startsWith(it.mountPoint) }
            .maxByOrNull { it.mountPoint.nameCount } ?: return null
        val mp = best.mountPoint
        if (mp.nameCount <= 1) return null
        val prefix = mp.toString()
        if (SYSTEM_MOUNTS.any { prefix == it || prefix.startsWith("$it/") }) return null
        if (prefix.startsWith("/home") || prefix.startsWith("/srv") || prefix.startsWith("/opt")) return null
        return mp
    }

    @Volatile
    private var cached: List<MountRow>? = null

    private fun mountRows(): List<MountRow> = cached ?: readMountInfo().also { cached = it }

    // ────────────────────────────────────────────────────────────── Windows

    private fun windowsVolumes(): List<DriveVolume> {
        val roots: List<String> = runCatching { Kernel32Util.getLogicalDriveStrings() }
            .getOrDefault(emptyList())
        return roots.mapNotNull { root ->
            runCatching {
                val kind = when (Kernel32.INSTANCE.GetDriveType(root)) {
                    3 -> DriveVolume.Kind.FIXED
                    2 -> DriveVolume.Kind.REMOVABLE
                    4 -> DriveVolume.Kind.NETWORK
                    5 -> DriveVolume.Kind.CD_ROM
                    else -> DriveVolume.Kind.OTHER
                }
                val f = File(root)
                if (kind == DriveVolume.Kind.OTHER || f.totalSpace <= 0L) return@runCatching null
                val fs = runCatching { Files.getFileStore(Path.of(root)).type().uppercase() }
                    .getOrDefault("")
                DriveVolume(
                    root = root,
                    totalBytes = f.totalSpace,
                    freeBytes = f.freeSpace,
                    kind = kind,
                    fsType = fs,
                    device = root,
                    mounts = listOf(root),
                )
            }.getOrNull()
        }
    }

    // ──────────────────────────────────────────────────────────────── Linux

    private data class MountRow(
        val devId: String,
        val mountPoint: Path,
        val fsType: String,
        val source: String,
    )

    private fun linuxVolumes(): List<DriveVolume> {
        val rows = readMountInfo()
            .filter { it.fsType in REAL_FS }
            .filter { it.fsType != "tmpfs" || it.mountPoint == Path.of("/tmp") }
            .filter { row ->
                SYSTEM_MOUNTS.none { sys ->
                    val p = Path.of(sys)
                    row.mountPoint == p || row.mountPoint.startsWith(p)
                }
            }
            .filter { row -> runCatching { Files.isDirectory(row.mountPoint) }.getOrDefault(false) }
            .distinctBy { it.mountPoint }

        // Physical filesystems (same block device = same storage pool, e.g. btrfs
        // subvolumes) are grouped; network shares and tmpfs stay one card per mount.
        val groups = rows.groupBy { row ->
            if (row.fsType in NETWORK_FS) "mount:${row.mountPoint}" else "dev:${row.devId}"
        }

        return groups.values.mapNotNull { group ->
            runCatching {
                val ordered = group.sortedWith(compareBy({ it.mountPoint.nameCount }, { it.mountPoint.toString() }))
                val primary = ordered.first()
                val f = File(primary.mountPoint.toString())
                if (f.totalSpace <= 0L) return@runCatching null
                DriveVolume(
                    root = primary.mountPoint.toString(),
                    totalBytes = f.totalSpace,
                    freeBytes = f.usableSpace,
                    kind = kindOf(primary),
                    fsType = primary.fsType.uppercase(),
                    device = primary.source,
                    mounts = ordered.map { it.mountPoint.toString() }.distinct(),
                )
            }.getOrNull()
        }.sortedWith(compareBy({ it.root != "/" }, { it.root }))
    }

    private fun kindOf(row: MountRow): DriveVolume.Kind {
        if (row.fsType in NETWORK_FS) return DriveVolume.Kind.NETWORK
        if (row.fsType == "tmpfs" || row.fsType == "ramfs" || row.fsType == "zram") {
            return DriveVolume.Kind.RAM
        }
        if (row.fsType == "iso9660" || row.fsType == "udf" || row.source.startsWith("/dev/sr")) {
            return DriveVolume.Kind.CD_ROM
        }
        if (isRemovable(row)) return DriveVolume.Kind.REMOVABLE
        return DriveVolume.Kind.FIXED
    }

    /** True when the kernel says the backing block device is removable (USB stick, SD…). */
    private fun isRemovable(row: MountRow): Boolean {
        if (row.mountPoint.startsWith("/run/media") || row.mountPoint.startsWith("/media/")) return true
        val sys = Path.of("/sys/dev/block/${row.devId}")
        val flag = runCatching { Files.readString(sys.toRealPath().parent.resolve("removable")).trim() }
            .getOrNull()
        if (flag != null) return flag == "1"
        // Fallback: sdX / nvmeXnY / mmcblkX — strip a trailing partition number.
        val name = runCatching { Path.of(row.source).fileName.toString() }.getOrNull() ?: return false
        val disk = name.replace(Regex("(?<=[a-z])\\d+$"), "")
        return runCatching { Files.readString(Path.of("/sys/block/$disk/removable")).trim() == "1" }
            .getOrDefault(false)
    }

    private fun readMountInfo(): List<MountRow> =
        runCatching {
            Files.readAllLines(Path.of("/proc/self/mountinfo")).mapNotNull { line ->
                val fields = line.split(' ')
                val sep = fields.indexOf("-")
                if (sep < 6 || fields.size < sep + 3) return@mapNotNull null
                MountRow(
                    devId = fields[2],
                    mountPoint = Path.of(unescape(fields[4])),
                    fsType = fields[sep + 1],
                    source = unescape(fields[sep + 2]),
                )
            }
        }.getOrDefault(emptyList())

    /** mountinfo escapes space/tab/newline/backslash as 3-digit octal (\040 …). */
    private fun unescape(raw: String): String {
        if ('\\' !in raw) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 3 < raw.length) {
                val oct = raw.substring(i + 1, i + 4)
                if (oct.all { it in '0'..'7' }) {
                    out.append(oct.toInt(8).toChar())
                    i += 4
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    /** Never show or scan these as storage surfaces. */
    private val SYSTEM_MOUNTS = listOf(
        "/proc", "/sys", "/dev", "/snap", "/var/lib", "/nix/store",
        "/var/lib/docker", "/var/lib/containers",
    )
}
