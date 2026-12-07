package trashpanda.engine.execute

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import trashpanda.platform.linux.OpenFiles
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The "can never delete an important or working file" promise, pinned as tests.
 *
 * Every case is a path Trashpanda must refuse even if a rule matched it and a user
 * ticked it — the executor calls the same gate a second time immediately before the
 * move, so this table is the contract for both the report and the disk.
 */
class SafetyGateTest {

    private val home: Path = Path.of(System.getProperty("user.home"))

    private fun refusal(path: Path, isDir: Boolean = false, reparse: Boolean = false, mtime: Instant? = null) =
        SafetyGate.refusal(path, isDir, reparse, mtime)

    @Test
    fun `system trees and filesystem roots are refused`() {
        listOf(
            Path.of("/"),
            Path.of("/etc/passwd"),
            Path.of("/usr/lib/libc.so"),
            Path.of("/boot/vmlinuz-linux"),
            Path.of("/var/lib/docker/overlay2/x"),
            Path.of("/proc/1/environ"),
            Path.of("/root/.bashrc"),
            Path.of("/opt/trashpanda/bin/Trashpanda"),
        ).forEach { assertNotNull(refusal(it, isDir = it == Path.of("/")), "must refuse $it") }
    }

    @Test
    fun `personal folders and loose home files are refused`() {
        listOf(
            home.resolve("Documents/taxes-2026.xlsx"),
            home.resolve("Desktop/notes.txt"),
            home.resolve("Downloads/installer.iso"),
            home.resolve("Pictures/holiday.jpg"),
            home.resolve("Videos/clip.mp4"),
            home.resolve("taxes-2026.xlsx"),
            home.resolve("notes.md"),
        ).forEach { assertNotNull(refusal(it), "must refuse $it") }
    }

    @Test
    fun `secrets, configs and git metadata are refused`() {
        listOf(
            home.resolve(".ssh/id_ed25519"),
            home.resolve(".gnupg/private-keys-v1.d/x.key"),
            home.resolve(".config/hypr/hyprland.conf"),
            home.resolve(".local/share/keyrings/login.keyring"),
            home.resolve("project/.git/objects/ab/cdef"),
            home.resolve("project/.env"),
            home.resolve("wallet.dat"),
        ).forEach { assertNotNull(refusal(it), "must refuse $it") }
    }

    @Test
    fun `source and project roots are refused even when the name looks disposable`() {
        assertNotNull(refusal(home.resolve("project/src"), isDir = true))
        assertNotNull(refusal(home.resolve("project/config"), isDir = true))
        val realProject = Files.createTempDirectory("tp-real-project")
        try {
            Files.writeString(realProject.resolve("package.json"), "{}")
            Files.createDirectories(realProject.resolve("src"))
            // The project root itself is never a checkbox, whatever its name.
            assertNotNull(refusal(realProject, isDir = true), "project root must be refused")
            // And neither is its source directory.
            assertNotNull(refusal(realProject.resolve("src"), isDir = true))
        } finally {
            realProject.toFile().deleteRecursively()
        }
    }

    @Test
    fun `symlinks are never followed or moved`() {
        val link = Files.createTempDirectory("tp-link").resolve("passwd-link")
        try {
            Files.createSymbolicLink(link, Path.of("/etc/passwd"))
            assertNotNull(refusal(link, reparse = true), "reparse point must be refused")
        } finally {
            link.parent.toFile().deleteRecursively()
        }
    }

    @Test
    fun `freshly modified files count as in use`() {
        assertNotNull(
            refusal(Path.of("/tmp/tp-working-file"), mtime = Instant.now().minus(Duration.ofMinutes(5))),
            "touched in the last hour must be refused",
        )
        assertNull(
            refusal(Path.of("/tmp/tp-abandoned-file"), mtime = Instant.now().minus(Duration.ofHours(3))),
            "an abandoned temp file is allowed",
        )
    }

    @Test
    fun `caches and old temp are allowed surfaces`() {
        assertNull(refusal(home.resolve(".cache/thumbnails/abc.png")))
        assertNull(refusal(home.resolve(".gradle/caches/modules-2/files.jar")))
        assertNull(refusal(home.resolve(".npm/_cacache/index")))
        assertNull(refusal(Path.of("/var/cache/pacman/pkg/x.pkg.tar.zst")))
        assertNull(refusal(Path.of("/tmp/old-scratch.log"), mtime = Instant.now().minus(Duration.ofDays(2))))
    }

    @Test
    fun `the trash itself and trashpanda receipts are refused`() {
        listOf(
            home.resolve(".local/share/Trash/files/old.txt"),
            home.resolve(".local/share/Trashpanda/receipts/r1.json"),
            Path.of("/mnt/disk/.Trash-1000/files/x"),
        ).forEach { assertNotNull(refusal(it), "must refuse $it") }
    }

    @Test
    fun `relative paths are refused - the executor only moves absolute targets`() {
        assertNotNull(refusal(Path.of("build/output")))
    }

    @Test
    fun `projects and source files in temp are refused`() {
        val repo = Files.createTempDirectory("tp-temp-repo")
        try {
            Files.createDirectories(repo.resolve(".git"))
            Files.createDirectories(repo.resolve("src"))
            val source = repo.resolve("src/Main.kt")
            Files.writeString(source, "fun main() {}")
            assertNotNull(refusal(source), "source inside a temp git worktree must be refused")

            // A build output inside the same project is regenerable and allowed.
            val build = repo.resolve("build").resolve("out.jar")
            Files.createDirectories(build.parent)
            Files.writeString(build, "jar")
            assertNull(refusal(build), "build output inside a project stays eligible")

            // Even without a marker, loose source/document files are never junk.
            val loose = Files.createTempDirectory("tp-loose-source").resolve("script.py")
            Files.writeString(loose, "print('hi')")
            assertNotNull(refusal(loose), "a loose .py in temp must be refused")
            val doc = Files.createTempDirectory("tp-loose-doc").resolve("thesis.docx")
            Files.writeString(doc, "doc")
            assertNotNull(refusal(doc), "a loose .docx in temp must be refused")
        } finally {
            repo.toFile().deleteRecursively()
        }
    }

    @Test
    fun `an open file is refused even when it is old enough`() {
        val live = Files.createTempFile("tp-safety-open", ".tmp")
        try {
            Files.setLastModifiedTime(live, FileTime.from(Instant.now().minus(Duration.ofDays(30))))
            Files.newInputStream(live).use {
                OpenFiles.refresh()
                val why = SafetyGate.refusalLive(live)
                assertNotNull(why, "an open file must be refused")
                assertTrue(why.contains("in use"), why)
            }
        } finally {
            Files.deleteIfExists(live)
        }
    }

    @Test
    fun `live check reads disk attributes and refuses an existing recent file`() {
        val fresh = Files.createTempFile("tp-safety-live", ".tmp")
        try {
            assertNotNull(SafetyGate.refusalLive(fresh), "just-created file must look in use")
            Files.setLastModifiedTime(fresh, FileTime.from(Instant.now().minus(Duration.ofDays(2))))
            assertNull(SafetyGate.refusalLive(fresh), "aged temp file is eligible")
        } finally {
            Files.deleteIfExists(fresh)
        }
    }
}
