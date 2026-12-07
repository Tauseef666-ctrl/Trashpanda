package trashpanda.platform.io

import trashpanda.platform.Platform
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.io.path.isDirectory

/**
 * Freedesktop.org Trash implementation — the ONLY disk-mutating primitive on Linux.
 *
 * Spec (https://specifications.freedesktop.org/trash-spec/):
 *   ~/.local/share/Trash/{files,info}      for files on the home filesystem
 *   $topdir/.Trash-$uid/{files,info}       for files on any other filesystem
 *
 * Every moved item becomes a `files/<name>` + `info/<name>.trashinfo` PAIR, so the
 * desktop's own Trash (Nautilus, Dolphin, gio) sees it and can restore it, and
 * Trashpanda's receipt can restore it byte-for-byte. There is deliberately no
 * `delete` path in this class: a failed move deletes the metadata stub and leaves
 * the original exactly where it was.
 */
class LinuxTrash(
    private val dataHome: Path = defaultDataHome(),
    private val home: Path = Path.of(System.getProperty("user.home")),
) {

    data class TrashDir(val root: Path) {
        val files: Path get() = root.resolve("files")
        val info: Path get() = root.resolve("info")
    }

    data class Result(val ok: Boolean, val trashPath: Path? = null, val error: String? = null)

    /** Moves one path into the spec-correct Trash. Never overwrites, never hard-deletes. */
    fun recycle(raw: Path): Result {
        val source = raw.toAbsolutePath().normalize()
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            return Result(false, error = "path vanished since the scan — left alone")
        }
        if (source.parent == null) return Result(false, error = "refusing to move a filesystem root")
        if (isInsideTrash(source)) return Result(false, error = "refusing to move something out of the Trash")

        return runCatching {
            val dir = trashDirFor(source)
            ensure(dir)
            val name = uniqueName(dir, source.fileName?.toString() ?: "item")
            val infoFile = dir.info.resolve("$name.trashinfo")
            val content = dir.files.resolve(name)

            // Reserve the metadata first: a crash can leave an orphan .trashinfo (safe,
            // empty) but can never leave content the desktop cannot see/restore.
            Files.writeString(
                infoFile,
                trashInfo(source),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            )
            try {
                // No REPLACE/ATOMIC options: a name collision must fail loudly, never
                // overwrite another person's trashed file.
                Files.move(source, content)
            } catch (t: Throwable) {
                runCatching { Files.deleteIfExists(infoFile) }
                return Result(false, error = t.message?.take(180) ?: t::class.simpleName)
            }
            if (!Files.exists(content, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { Files.deleteIfExists(infoFile) }
                return Result(false, error = "move reported success but the Trash copy is missing")
            }
            Result(true, trashPath = content)
        }.getOrElse { t ->
            Result(false, error = t.message?.take(180) ?: t::class.simpleName)
        }
    }

    /** All restorable pairs in one trash folder. Unreadable/foreign metadata is skipped. */
    fun entries(dir: TrashDir): List<BinIndex.Entry> =
        runCatching {
            Files.list(dir.info).use { stream ->
                stream.map { it as Path }
                    .filter { it.fileName.toString().endsWith(".trashinfo") }
                    .toList()
            }
        }.getOrDefault(emptyList()).mapNotNull { infoFile ->
            val parsed = runCatching { parseInfo(Files.readString(infoFile)) }.getOrNull()
                ?: return@mapNotNull null
            val base = infoFile.fileName.toString().removeSuffix(".trashinfo")
            val content = dir.files.resolve(base)
            if (!Files.exists(content, LinkOption.NOFOLLOW_LINKS)) return@mapNotNull null
            BinIndex.Entry(
                indexFile = infoFile,
                contentFile = content,
                originalPath = parsed.path,
                sizeBytes = runCatching {
                    if (content.isDirectory()) 0L else Files.size(content)
                }.getOrDefault(0L),
                deletedAt = parsed.deletedAt,
                isDirectory = content.isDirectory(),
            )
        }

    /** Finds the trash pair whose metadata says it came from [original]. */
    fun findEntry(original: Path): BinIndex.Entry? = entryIndexFor(listOf(original))[canonicalKey(original)]

    /**
     * One pass over every trash folder the receipt's paths can live in. A 17k-item
     * undo must not re-read 17k .trashinfo files 17k times.
     */
    fun entryIndexFor(originals: Collection<Path>): Map<Path, BinIndex.Entry> {
        val dirs = buildList {
            add(TrashDir(dataHome.resolve("Trash")))
            originals.forEach { original -> runCatching { add(trashDirFor(original)) } }
        }.distinctBy { it.root }
        return dirs.asSequence()
            .flatMap { entries(it).asSequence() }
            .associateBy { canonicalKey(Path.of(it.originalPath)) }
    }

    /** The spec's folder for this file. Same filesystem as home → the home Trash. */
    fun trashDirFor(original: Path): TrashDir {
        val abs = original.toAbsolutePath().normalize()
        val homeTrash = TrashDir(dataHome.resolve("Trash"))
        val dev = deviceOf(abs) ?: deviceOf(abs.parent)
        val homeDev = deviceOf(home)
        if (dev == null || homeDev == null || dev == homeDev) return homeTrash
        val top = topDirOf(abs)
        val uid = currentUid()
        val shared = top.resolve(".Trash").resolve(uid)
        return if (usableSharedTrash(shared)) TrashDir(shared) else TrashDir(top.resolve(".Trash-$uid"))
    }

    // ─────────────────────────────────────────────────────── trash metadata

    data class Parsed(val path: String, val deletedAt: Instant?)

    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    private fun trashInfo(original: Path): String =
        "[Trash Info]\n" +
            "Path=${encodePath(original)}\n" +
            "DeletionDate=${stamp.format(LocalDateTime.now())}\n"

    /** Parses the standard [Trash Info] INI block; `Path` may be relative to home. */
    fun parseInfo(text: String): Parsed? {
        var raw: String? = null
        var deleted: Instant? = null
        var inSection = false
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("[") -> inSection = trimmed.equals("[Trash Info]", ignoreCase = true)
                inSection && trimmed.startsWith("Path=") -> raw = trimmed.removePrefix("Path=")
                inSection && trimmed.startsWith("DeletionDate=") -> {
                    val value = trimmed.removePrefix("DeletionDate=")
                    deleted = runCatching {
                        LocalDateTime.parse(value, stamp).atZone(ZoneId.systemDefault()).toInstant()
                    }.getOrNull()
                }
            }
        }
        val decoded = raw?.let { decode(it) } ?: return null
        if (decoded.isBlank()) return null
        val path = if (decoded.startsWith("/")) decoded else home.resolve(decoded).toString()
        return Parsed(path, deleted)
    }

    /** RFC 3986 percent-encoding, segment-wise; `/` stays a separator. */
    fun encodePath(path: Path): String =
        path.toString().split('/').joinToString("/") { encodeSegment(it) }

    private fun encodeSegment(segment: String): String {
        val bytes = segment.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val unreserved = (c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) ||
                (c in '0'.code..'9'.code) || c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (unreserved) sb.append(c.toChar())
            else sb.append('%').append(HEX[c ushr 4]).append(HEX[c and 0x0F])
        }
        return sb.toString()
    }

    private fun decode(encoded: String): String {
        val out = ByteArrayOutputStream(encoded.length)
        var i = 0
        while (i < encoded.length) {
            val c = encoded[i]
            if (c == '%' && i + 2 < encoded.length) {
                val hi = Character.digit(encoded[i + 1], 16)
                val lo = Character.digit(encoded[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            // Not an escape: copy the character's UTF-8 bytes verbatim.
            out.write(c.toString().toByteArray(StandardCharsets.UTF_8))
            i++
        }
        return out.toString(StandardCharsets.UTF_8)
    }

    // ─────────────────────────────────────────────────────────── fs helpers

    private fun ensure(dir: TrashDir) {
        Files.createDirectories(dir.files)
        Files.createDirectories(dir.info)
        // Trash must not be world-readable.
        runCatching {
            val perms = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")
            Files.setPosixFilePermissions(dir.root, perms)
        }
    }

    private fun uniqueName(dir: TrashDir, base: String): String {
        var candidate = base
        var n = 1
        while (Files.exists(dir.files.resolve(candidate), LinkOption.NOFOLLOW_LINKS) ||
            Files.exists(dir.info.resolve("$candidate.trashinfo"), LinkOption.NOFOLLOW_LINKS)
        ) {
            candidate = "$base.$n"
            n++
        }
        return candidate
    }

    private fun isInsideTrash(path: Path): Boolean {
        val text = path.toString()
        return text.contains("/.Trash/") || text.contains("/.Trash-") ||
            text.contains("/Trash/files/") || text.contains("/Trash/info/")
    }

    private fun usableSharedTrash(path: Path): Boolean =
        runCatching {
            if (!Files.isDirectory(path)) return false
            // The shared .Trash dir must be sticky, and $uid must be ours.
            val trashRoot = path.parent
            val mode = Files.getAttribute(trashRoot, "unix:mode") as? Int ?: return false
            val sticky = (mode and 0x200) != 0
            val owner = Files.getAttribute(trashRoot, "unix:uid").toString()
            sticky && owner == currentUid()
        }.getOrDefault(false)

    private fun deviceOf(path: Path?): Long? =
        path?.let { runCatching { (Files.getAttribute(it, "unix:dev") as Number).toLong() }.getOrNull() }

    private fun topDirOf(path: Path): Path {
        var cur = path
        if (!Files.exists(cur, LinkOption.NOFOLLOW_LINKS)) cur = cur.parent ?: return cur
        val dev = deviceOf(cur) ?: return cur.root ?: cur
        while (true) {
            val parent = cur.parent ?: return cur
            if (deviceOf(parent) != dev) return cur
            cur = parent
        }
    }

    private fun currentUid(): String {
        val fromProc = runCatching {
            Files.readAllLines(Path.of("/proc/self/status"))
                .firstOrNull { it.startsWith("Uid:") }
                ?.split(Regex("\\s+"))
                ?.getOrNull(1)
        }.getOrNull()
        return fromProc?.takeIf { it.isNotBlank() }
            ?: System.getenv("UID")?.takeIf { it.isNotBlank() }
            ?: "1000"
    }

    /** Public so the restorer can compare paths the same way the trash recorded them. */
    fun canonicalKey(path: Path): Path = canonical(path)

    private fun canonical(path: Path): Path {
        val abs = path.toAbsolutePath().normalize()
        val parent = abs.parent ?: return abs
        return runCatching { parent.toRealPath().resolve(abs.fileName) }.getOrDefault(abs)
    }

    companion object {
        private val HEX = "0123456789ABCDEF".toCharArray()

        fun defaultDataHome(): Path {
            val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            return xdg?.let { Path.of(it) }
                ?: Path.of(System.getProperty("user.home"), ".local", "share")
        }

        /** The real one, only on Linux. Windows callers never touch this object. */
        val system: LinuxTrash by lazy { LinuxTrash() }

        fun isLinux(): Boolean = Platform.isLinux
    }
}
