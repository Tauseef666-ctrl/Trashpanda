package trashpanda.platform.linux

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A real /proc liveness check: a file held open by this test process (or its parent
 * directory) must be reported in use, and stop being reported once it is closed.
 */
class OpenFilesTest {

    @Test
    fun `an open file and its parent directory are in use`() {
        val dir = Files.createTempDirectory("tp-open-files")
        val file = dir.resolve("held-open.txt")
        Files.writeString(file, "live")
        try {
            Files.newInputStream(file).use {
                OpenFiles.refresh()
                assertTrue(OpenFiles.isInUse(file), "an open file must be in use")
                assertTrue(OpenFiles.isInUse(dir), "its parent directory must be in use")
            }
            OpenFiles.refresh()
            assertFalse(OpenFiles.isInUse(file), "a closed, otherwise untouched file is not in use")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `unrelated files are not in use`() {
        OpenFiles.refresh()
        assertFalse(OpenFiles.isInUse(Path.of("/tmp/tp-open-files-not-here-${System.nanoTime()}")))
    }
}
