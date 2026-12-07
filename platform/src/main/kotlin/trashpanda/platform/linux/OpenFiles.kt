package trashpanda.platform.linux

import trashpanda.platform.Platform
import java.nio.file.Files
import java.nio.file.Path

/**
 * "Is something using this right now?" — read straight from /proc.
 *
 * The safety gate's age check catches files that were *edited* recently, but a running
 * process can hold a week-old file open (a JVM's `modules`, a database, a log, an
 * extracted toolchain in /tmp). Moving such a file is exactly the "working file"
 * disaster Trashpanda must never cause, so Linux gets a real liveness probe:
 *
 *  - every `/proc/<pid>/fd` symlink (open files, directories, sockets are skipped)
 *  - every mapped file in `/proc/<pid>/maps` (shared libraries, jars, mmap'ed data)
 *
 * The snapshot is cached for a couple of seconds: an executor pass sees one coherent
 * view, and a long scan does not re-read /proc for every item.
 */
object OpenFiles {

    private const val TTL_NANOS = 2_000_000_000L

    private class Snapshot(val open: Set<Path>, val parents: Set<Path>)

    @Volatile private var builtAt: Long = 0L
    @Volatile private var valid: Boolean = false
    @Volatile private var snapshot: Snapshot = Snapshot(emptySet(), emptySet())

    /** Forces the next [isInUse] call to re-read /proc (tests, pre-execute checks). */
    fun refresh() {
        valid = false
    }

    /** True when [path] is open, mapped, or is an ancestor/descendant of one. */
    fun isInUse(path: Path): Boolean {
        if (!Platform.isLinux) return false
        val abs = path.toAbsolutePath().normalize()
        val snap = current()
        if (abs in snap.parents) return true
        var cur: Path? = abs
        while (cur != null) {
            if (cur in snap.open) return true
            cur = cur.parent
        }
        return false
    }

    private fun current(): Snapshot {
        if (valid && System.nanoTime() - builtAt < TTL_NANOS) return snapshot
        synchronized(this) {
            if (!valid || System.nanoTime() - builtAt >= TTL_NANOS) {
                snapshot = scan()
                builtAt = System.nanoTime()
                valid = true
            }
            return snapshot
        }
    }

    private fun scan(): Snapshot {
        val open = HashSet<Path>(512)
        val parents = HashSet<Path>(512)
        val proc = Path.of("/proc")
        runCatching {
            Files.newDirectoryStream(proc).use { pids ->
                pids.forEach { pid ->
                    if (pid.fileName.toString().toIntOrNull() == null) return@forEach
                    readFds(pid, open)
                    readMaps(pid, open)
                }
            }
        }
        for (p in open) {
            var cur: Path? = p.parent
            var guard = 0
            while (cur != null && guard < 64) {
                parents.add(cur)
                cur = cur.parent
                guard++
            }
        }
        return Snapshot(open, parents)
    }

    private fun readFds(pid: Path, out: MutableSet<Path>) {
        runCatching {
            Files.newDirectoryStream(pid.resolve("fd")).use { fds ->
                fds.forEach { fd ->
                    val target = runCatching { Files.readSymbolicLink(fd).toString() }.getOrNull()
                        ?: return@forEach
                    if (target.startsWith("/")) {
                        runCatching { out.add(Path.of(target).normalize()) }
                    }
                }
            }
        }
    }

    private fun readMaps(pid: Path, out: MutableSet<Path>) {
        runCatching {
            Files.newBufferedReader(pid.resolve("maps")).useLines { lines ->
                lines.forEach { line ->
                    // address perms offset dev inode pathname
                    val idx = line.indexOf(" /")
                    if (idx < 0) return@forEach
                    var raw = line.substring(idx + 1).trim()
                    if (raw.endsWith(" (deleted)")) raw = raw.removeSuffix(" (deleted)")
                    if (raw.startsWith("/")) runCatching { out.add(Path.of(raw).normalize()) }
                }
            }
        }
    }
}
