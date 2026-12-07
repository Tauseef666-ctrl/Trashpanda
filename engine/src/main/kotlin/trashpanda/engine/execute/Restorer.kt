package trashpanda.engine.execute

import trashpanda.platform.AppDirs
import trashpanda.platform.Platform
import trashpanda.platform.io.BinIndex
import trashpanda.platform.io.LinuxTrash
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.name

/**
 * Undo (DESIGN §4.1 004/006): restores receipt items from the desktop Trash to their
 * original paths. The trash's own record of the original path must match the receipt's
 * — a bin entry is only ever moved back to where it claims (and the receipt says) it
 * came from. Collisions get "(2)" suffixes, never overwrites.
 *
 * Linux reads `.trashinfo`; Windows reads `$I` metadata. Tests can inject a fixture
 * folder through [binFolders], which bypasses the platform lookup entirely.
 *
 * Order is parent-first: a folder and a file inside it can share one receipt, and the
 * folder must be home before the child is moved into it.
 */
class Restorer(
    private val store: ReceiptStore = ReceiptStore(AppDirs.receipts),
    /** Which bin folders to search. Null = the real platform trash; tests inject a fixture. */
    private val binFolders: ((Path) -> List<Path>)? = null,
) {

    fun restore(receipt: Receipt): Receipt {
        val restoreOrder = receipt.items
            .withIndex()
            .filter { it.value.status == Status.RECYCLED }
            .sortedBy { ( _, item) -> depth(item.originalPath) } // parents before children

        val lookup = entryLookup(receipt.items.map { Path.of(it.originalPath) })
        val updated = mutableMapOf<Int, ReceiptItem>()
        for ((index, item) in restoreOrder) {
            updated[index] = restoreItem(item, lookup)
        }

        val newItems = receipt.items.mapIndexed { i, item -> updated[i] ?: item }
        val newReceipt = receipt.copy(items = newItems)
        store.update(newReceipt)
        return newReceipt
    }

    private fun restoreItem(item: ReceiptItem, lookup: (Path) -> BinIndex.Entry?): ReceiptItem {
        val original = Path.of(item.originalPath)

        // The trash keeps its own record of where this entry came from; both must agree.
        val entry = lookup(original)
        if (entry == null) {
            return item.copy(status = Status.FAILED, error = "not in the Recycle Bin/Trash (emptied or foreign bin)")
        }
        if (!entry.contentFile.exists()) {
            return item.copy(status = Status.FAILED, error = "trash metadata found but its contents are gone")
        }

        val target = freeTarget(original)
        return runCatching {
            Files.createDirectories(target.parent)
            // REPLACE only matches our freeTarget contract (target was just verified free).
            Files.move(entry.contentFile, target, StandardCopyOption.REPLACE_EXISTING)
        }.fold(
            onSuccess = {
                // The metadata stub is now an orphan; removing it is housekeeping inside the trash.
                runCatching { Files.deleteIfExists(entry.indexFile) }
                item.copy(status = Status.RESTORED, restoredTo = target.toString(), error = null)
            },
            onFailure = {
                item.copy(status = Status.FAILED, error = "restore failed: ${it.message?.take(160) ?: "unknown"}")
            },
        )
    }

    /** First free "original (n)" slot — never overwrites anything, per DESIGN §4.1 006. */
    private fun freeTarget(original: Path): Path {
        if (!original.exists()) return original
        val parent = original.parent
        val base = original.name
        val dot = base.lastIndexOf('.')
        val stem = if (dot > 0) base.substring(0, dot) else base
        val ext = if (dot > 0) base.substring(dot) else ""
        for (n in 2..999) {
            val candidate = parent.resolve("$stem ($n)$ext")
            if (!candidate.exists()) return candidate
        }
        return parent.resolve("$stem (collisions too high)$ext")
    }

    /**
     * Builds the lookup ONCE for the whole receipt. Linux indexes every relevant
     * trash folder in a single pass; Windows keeps its per-path bin query. Tests may
     * still inject fixture folders.
     */
    private fun entryLookup(originals: List<Path>): (Path) -> BinIndex.Entry? {
        val injected = binFolders
        if (injected != null) {
            val index = originals.asSequence()
                .flatMap { original -> injected(original).asSequence() }
                .distinct()
                .flatMap { BinIndex.entries(it).asSequence() }
                .toList()
            return { original ->
                index.firstOrNull { sameOriginal(it.originalPath, original) }
            }
        }
        if (Platform.isLinux) {
            val index = LinuxTrash.system.entryIndexFor(originals)
            return { original -> index[LinuxTrash.system.canonicalKey(original)] }
        }
        return { original -> BinIndex.findEntry(original) }
    }

    private fun sameOriginal(recorded: String, original: Path): Boolean =
        if (Platform.isLinux) canonical(Path.of(recorded)) == canonical(original)
        else canonicalText(recorded) == canonicalText(original.toString())

    /**
     * The bin records LONG paths; callers may hand us 8.3 short forms (TAUSEE~1 …).
     * Canonicalization resolves short names and case on the EXISTING parent, then
     * re-attaches the leaf. Falls back to the raw text when parents are gone.
     */
    private fun canonicalText(path: String): String {
        val trimmed = path.trim()
        val p = runCatching { Path.of(trimmed) }.getOrNull() ?: return normalize(trimmed)
        val parent = p.parent
        if (parent == null) return normalize(trimmed)
        val realParent = runCatching { parent.toRealPath() }.getOrDefault(parent)
        return normalize(realParent.resolve(p.fileName).toString())
    }

    private fun canonical(path: Path): Path {
        val abs = path.toAbsolutePath().normalize()
        val parent = abs.parent ?: return abs
        return runCatching { parent.toRealPath().resolve(abs.fileName) }.getOrDefault(abs)
    }

    private fun normalize(path: String): String =
        path.trim().replace('/', '\\').lowercase().trimEnd('\\') // case + separator insensitive, like Windows

    private fun depth(path: String): Int = path.count { it == '\\' || it == '/' }
}
