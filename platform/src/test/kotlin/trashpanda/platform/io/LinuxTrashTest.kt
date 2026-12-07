package trashpanda.platform.io

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The freedesktop Trash contract, exercised against a THROWAWAY data home — the real
 * user Trash is never touched by tests. This is what makes the Linux build honest:
 * a moved file is a real `files/` + `.trashinfo` pair that Nautilus/Dolphin/gio can
 * see and restore, and the path is percent-encoded per the spec.
 */
class LinuxTrashTest {

    private val sandbox = Files.createTempDirectory("tp-linuxtrash")
    private val dataHome = sandbox.resolve("data")
    private val home = sandbox.resolve("home").createDirectories()
    private val trash = LinuxTrash(dataHome = dataHome, home = home)

    @AfterTest
    fun cleanup() {
        sandbox.toFile().deleteRecursively()
    }

    @Test
    fun `recycle writes a spec-correct files and trashinfo pair`() {
        val original = home.resolve("with space & umlaut-ä.txt")
        original.writeText("payload")

        val result = trash.recycle(original)
        assertTrue(result.ok, result.error ?: "recycle must succeed")
        assertTrue(!Files.exists(original), "original leaves its old path")

        val moved = assertNotNull(result.trashPath)
        assertEquals("payload", moved.readText())
        val info = dataHome.resolve("Trash/info/${moved.fileName}.trashinfo").readText()
        assertTrue(info.startsWith("[Trash Info]"), info)
        assertTrue(info.contains("Path=$home/with%20space%20%26%20umlaut-%C3%A4.txt"), info)
        assertTrue(info.contains("DeletionDate="), info)
    }

    @Test
    fun `duplicate names never overwrite each other`() {
        val a = home.resolve("same.txt").apply { writeText("first") }
        val first = trash.recycle(a)
        assertTrue(first.ok, first.error ?: "")
        a.writeText("second")
        val second = trash.recycle(a)
        assertTrue(second.ok, second.error ?: "")

        assertEquals("same.txt", first.trashPath?.fileName?.toString())
        assertEquals("same.txt.1", second.trashPath?.fileName?.toString())
        assertEquals("first", first.trashPath?.readText())
        assertEquals("second", second.trashPath?.readText())
    }

    @Test
    fun `findEntry matches the recorded original path`() {
        val original = home.resolve("nested/dir/file.bin")
        original.parent.createDirectories()
        original.writeText("x")
        assertTrue(trash.recycle(original).ok)

        val entry = assertNotNull(trash.findEntry(original))
        assertEquals(original.toString(), entry.originalPath)
        assertTrue(entry.contentFile.toFile().exists())
    }

    @Test
    fun `trashinfo path decoding handles escapes and relative home paths`() {
        val decoded = assertNotNull(
            trash.parseInfo(
                """
                [Trash Info]
                Path=Documents/100%25%20done.txt
                DeletionDate=2026-01-02T03:04:05
                """.trimIndent(),
            ),
        )
        assertEquals(home.resolve("Documents/100% done.txt").toString(), decoded.path)
        assertNotNull(decoded.deletedAt)

        assertNull(trash.parseInfo("[Trash Info]\nDeletionDate=2026-01-02T03:04:05\n"))
        assertNull(trash.parseInfo("not an ini file"))
    }

    @Test
    fun `nothing is ever deleted when the move fails`() {
        val missing = home.resolve("never-existed.txt")
        val result = trash.recycle(missing)
        assertTrue(!result.ok)
        assertTrue(!Files.exists(missing))
    }

    @Test
    fun `refuses to recycle an existing filesystem root`() {
        val result = trash.recycle(Path.of("/"))
        assertTrue(!result.ok)
        assertTrue(Files.isDirectory(Path.of("/")))
    }
}
