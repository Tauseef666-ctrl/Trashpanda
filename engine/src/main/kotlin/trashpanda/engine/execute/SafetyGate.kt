package trashpanda.engine.execute

import trashpanda.platform.AppDirs
import trashpanda.platform.Platform
import trashpanda.platform.linux.OpenFiles
import trashpanda.platform.volumes.Volumes
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.name

/**
 * The last line of defence for the Linux build — and the whole "it can never delete an
 * important or working file" promise.
 *
 * Every recyclable item passes through [refusal] TWICE: once when the plan is built
 * (so a protected file never even appears in the report) and again immediately before
 * the trash move (so a stale plan, a forged item or a future rule bug still cannot
 * move it). A refusal is a plain-language sentence, never a silent skip.
 *
 * Hard stops:
 *  - OS/system trees (`/usr`, `/etc`, `/boot`, `/var/lib`, …) — only /tmp, /var/tmp
 *    and /var/cache are writable junk surfaces
 *  - the home directory itself and all personal folders (Documents, Desktop,
 *    Downloads, Pictures, Music, Videos), plus every dotfile/config/secret store
 *  - anything inside a git repository's `.git`, or a directory that IS a project root
 *  - symlinks, mount points, filesystem roots, the Trash itself, Trashpanda's receipts
 *  - anything modified in the last hour (an open/working file)
 *  - the allowlist: only known cache/build/junk surfaces may pass, so a bad rule can
 *    never reach `~/taxes-2026.xlsx` even if its glob is wrong
 */
object SafetyGate {

    private val RECENT = Duration.ofHours(1)

    /** Null = allowed. Non-null = human explanation of why this item must never move. */
    fun refusal(
        path: Path,
        isDirectory: Boolean,
        isReparse: Boolean = false,
        mtime: Instant? = null,
    ): String? {
        if (!Platform.isLinux) return null // Windows keeps its existing executor guards
        if (!path.isAbsolute) return "not an absolute path"
        val abs = path.normalize()
        if (abs.nameCount == 0) return "filesystem root"
        if (isReparse) return "symbolic link / junction"
        if (mtime != null && mtime.isAfter(Instant.now().minus(RECENT))) {
            return "modified in the last hour — looks like it is still in use"
        }
        // Age is not enough: a week-old file can be held open or memory-mapped by a
        // running program (toolchains in /tmp, databases, logs, JVM modules). Never
        // move a live file, whatever its timestamp says.
        if (OpenFiles.isInUse(abs)) return "in use by a running process (open or memory-mapped)"

        val home = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize()
        val text = abs.toString()

        if (abs == home) return "the home directory itself"
        if (abs.startsWith(AppDirs.root)) return "Trashpanda's own receipts and logs"
        if (isTrashPath(abs)) return "the Trash itself"
        if (abs.any { it.toString() == ".git" }) return "inside a git repository's .git"

        // ── OS-owned trees ─────────────────────────────────────────────────
        if (abs == Path.of("/")) return "the filesystem root"
        val osRoots = listOf(
            "/bin", "/boot", "/dev", "/etc", "/lib", "/lib32", "/lib64", "/opt",
            "/proc", "/root", "/run", "/sbin", "/srv", "/sys", "/usr", "/nix", "/snap",
        )
        if (osRoots.any { abs.startsWith(it) }) return "operating-system files"
        if (abs.startsWith("/var") && !abs.startsWith("/var/tmp") && !abs.startsWith("/var/cache")) {
            return "operating-system data under /var"
        }
        if (abs.startsWith("/home") && abs.nameCount == 2) return "another user's home directory"

        // ── Personal + config/secret space inside home ─────────────────────
        if (abs.startsWith(home)) {
            val rel = home.relativize(abs).toString().replace('\\', '/')
            val first = rel.substringBefore('/')
            if (first in PERSONAL_DIRS) return "personal folder ($first) — never a cleanup target"
            if (first in SECRET_DIRS && !homeCacheAllow(rel)) {
                return "settings, secrets or app data ($first)"
            }
            if (first.startsWith(".") && first !in HOME_CACHE_ROOTS && !homeCacheAllow(rel)) {
                return "hidden config/secret data ($first)"
            }
            if (!homeCacheAllow(rel)) {
                // Outside a known cache subfolder the home is a working surface.
                return "outside a known cache folder in the home directory"
            }
        }

        // ── Project + worktree protection ──────────────────────────────────
        // Temp folders and data disks are swept by broad rules, so they get the same
        // worktree fence as home: a source tree, a git repo or a project marker in any
        // ancestor blocks the item. Build/cache subtrees inside a project still pass.
        if (isLooseSurface(abs) && insideProjectTree(abs)) {
            return "inside a project or git worktree"
        }
        if (!isDirectory && isLooseSurface(abs) && abs.fileName.toString().substringAfterLast('.', "").lowercase() in SOURCE_EXTS) {
            return "a source or document file"
        }

        if (isDirectory) {
            if (abs.name in SENSITIVE_DIR_NAMES) return "source/config folder (${abs.name})"
            if (abs.name !in BUILD_DIR_NAMES && isProjectRoot(abs)) {
                return "a project root (contains .git / build manifest / source)"
            }
            if (isMountPoint(abs)) return "a mount point"
            val cwd = Path.of("").toAbsolutePath().normalize()
            if (cwd.startsWith(abs)) return "an ancestor of the running working directory"
        }

        // ── Secret-bearing files never travel, no matter the rule ──────────
        if (!isDirectory && isSecretFile(abs.name)) return "a key, wallet or credential file"

        // ── Allowlist: only real junk surfaces survive ─────────────────────
        if (!isAllowedSurface(abs, isDirectory, home)) {
            return "not a known cache, temp or build-output surface"
        }

        return null
    }

    /** Fresh attributes for the executor's second pass. */
    fun refusalLive(path: Path): String? {
        val attrs = runCatching {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        }.getOrNull()
        return refusal(
            path = path,
            isDirectory = attrs?.isDirectory ?: Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS),
            isReparse = attrs?.isSymbolicLink ?: Files.isSymbolicLink(path),
            mtime = attrs?.lastModifiedTime()?.toInstant(),
        )
    }

    fun isTrashPath(path: Path): Boolean =
        path.any {
            val n = it.toString()
            n == ".Trash" || n.startsWith(".Trash-") || n == "Trash"
        } || path.toString().contains("/Trash/files/") ||
        path.toString().contains("/Trash/info/")

    private fun isAllowedSurface(path: Path, isDirectory: Boolean, home: Path): Boolean {
        val text = path.toString()
        if (text.startsWith("/tmp/") || text.startsWith("/var/tmp/") || text.startsWith("/var/cache/")) {
            return true
        }
        if (path.startsWith(home) && homeCacheAllow(home.relativize(path).toString().replace('\\', '/'))) {
            return true
        }
        val leaf = path.fileName?.toString()?.lowercase() ?: return false
        if (isDirectory && leaf in BUILD_DIR_NAMES) return true
        if (!isDirectory && (leaf.endsWith(".dmp") || leaf.endsWith(".chk"))) return true
        if (!isDirectory && leaf in setOf("thumbs.db", "desktop.ini")) return true
        // A secondary disk (external drive, second SSD) is only ever swept through a
        // recognizable junk subtree — never at its root and never through Documents.
        if (isDataJunk(path, isDirectory)) return true
        return false
    }

    /** True for recognizable cache/temp/build subtrees on a mounted data disk. */
    private fun isDataJunk(path: Path, isDirectory: Boolean): Boolean {
        val mount = Volumes.dataMountOf(path) ?: return false
        val comps = mount.relativize(path).map { it.toString() }
        if (comps.isEmpty()) return false
        if (comps.any { it in DATA_JUNK_NAMES }) return true
        if (isDirectory && comps.last().lowercase() in setOf("tmp", "temp")) return true
        return false
    }

    /**
     * The home's writable junk surfaces. Everything else in `~` is data, source or
     * configuration and is fenced off by default.
     */
    private fun homeCacheAllow(rel: String): Boolean {
        if (rel.isEmpty()) return false
        val first = rel.substringBefore('/')
        if (first in HOME_CACHE_ROOTS) return true
        return HOME_CACHE_PATHS.any { rel == it || rel.startsWith("$it/") }
    }

    /**
     * True when [path] sits under a directory that carries a project marker (.git,
     * package.json, Cargo.toml, build.gradle.kts…). The item itself may be a build
     * directory or cache inside that project — those are regenerable and allowed.
     */
    private fun insideProjectTree(path: Path): Boolean {
        var dir = path.parent
        var guard = 0
        while (dir != null && dir.nameCount > 0 && guard < 64) {
            if (hasProjectMarker(dir)) {
                val rel = dir.relativize(path)
                val buildish = rel.any { it.toString() in BUILD_DIR_NAMES || it.toString() in LOOSE_JUNK_COMPONENTS }
                return !buildish
            }
            val name = dir.toString()
            if (name == "/tmp" || name == "/var/tmp" || name == "/var/cache" || name == "/") break
            dir = dir.parent
            guard++
        }
        return false
    }

    private val markerCache = ConcurrentHashMap<Path, Boolean>()

    private fun hasProjectMarker(dir: Path): Boolean {
        if (markerCache.size > 20_000) markerCache.clear()
        return markerCache.computeIfAbsent(dir) {
            runCatching {
                Files.list(dir).use { children ->
                    children.anyMatch { child ->
                        val n = child.fileName.toString()
                        n == ".git" || n == ".hg" || n == ".svn" || n in PROJECT_MARKERS
                    }
                }
            }.getOrDefault(false)
        }
    }

    private fun isLooseSurface(path: Path): Boolean {
        val text = path.toString()
        if (text.startsWith("/tmp/") || text.startsWith("/var/tmp/")) return true
        return dataMountCache.computeIfAbsent(path) { Volumes.dataMountOf(it) != null }
    }

    private val dataMountCache = ConcurrentHashMap<Path, Boolean>()

    private fun isProjectRoot(dir: Path): Boolean = runCatching {
        Files.list(dir).use { stream ->
            stream.anyMatch { child ->
                val n = child.fileName.toString()
                n == ".git" || n in PROJECT_MARKERS || n.endsWith(".sln") || n.endsWith(".csproj")
            }
        }
    }.getOrDefault(false)

    private fun isMountPoint(dir: Path): Boolean = runCatching {
        val parent = dir.parent ?: return@runCatching false
        val dev = Files.getAttribute(dir, "unix:dev") as Number
        val parentDev = Files.getAttribute(parent, "unix:dev") as Number
        dev.toLong() != parentDev.toLong()
    }.getOrDefault(false)

    private fun isSecretFile(name: String): Boolean {
        val n = name.lowercase()
        if (n in SECRET_FILES) return true
        if (n.startsWith("id_rsa") || n.startsWith("id_ed25519") || n.startsWith("id_ecdsa")) return true
        return n.endsWith(".pem") || n.endsWith(".key") || n.endsWith(".p12") || n.endsWith(".pfx") ||
            n.endsWith(".kdbx") || n.endsWith(".gpg") || n.endsWith(".asc")
    }

    private val PERSONAL_DIRS = setOf(
        "Documents", "Desktop", "Downloads", "Pictures", "Videos", "Music",
        "Public", "Templates", "Desktop",
    )

    private val SECRET_DIRS = setOf(
        ".ssh", ".gnupg", ".password-store", ".aws", ".kube", ".docker", ".pki",
        ".mozilla", ".thunderbird", ".config", ".local", ".var",
    )

    /** Whole home subtrees that are caches by definition. */
    private val HOME_CACHE_ROOTS = setOf(".cache", ".npm")

    /** Narrow exceptions inside otherwise-protected roots. */
    private val HOME_CACHE_PATHS = setOf(
        ".cargo/registry",
        ".gradle/caches",
        ".gradle/wrapper",
        ".m2/repository",
        ".bun/install/cache",
        ".conda/pkgs",
        ".var/app",
        ".ollama/models",
        ".local/share/pnpm/store",
        ".local/share/Steam/steamapps/shadercache",
        ".steam/steam/steamapps/shadercache",
        ".config/Code/Cache",
        ".config/Code/Code Cache",
        ".config/Code/CachedData",
        ".config/Code/GPUCache",
        ".config/Code/logs",
        ".config/Cursor/Cache",
        ".config/Cursor/Code Cache",
        ".config/Cursor/CachedData",
        ".config/Cursor/GPUCache",
        ".config/Cursor/logs",
        ".config/Antigravity IDE/Cache",
        ".config/Antigravity IDE/CachedData",
        ".config/Antigravity IDE/GPUCache",
    )

    private val BUILD_DIR_NAMES = setOf(
        "build", "dist", "out", "target", "node_modules", "__pycache__", ".next",
        ".dart_tool", ".pytest_cache", ".mypy_cache", ".ruff_cache", ".tox", ".nuxt",
        ".turbo", ".parcel-cache", "shadercache", "_cacache",
    )

    private val SENSITIVE_DIR_NAMES = setOf(
        "src", "source", "sources", "docs", "doc", "config", "configs", "scripts",
        "keys", "wallets", "secrets", "credentials", "include",
    )

    private val PROJECT_MARKERS = setOf(
        ".git", "Cargo.toml", "package.json", "pnpm-lock.yaml", "yarn.lock",
        "build.gradle.kts", "settings.gradle.kts", "pom.xml", "go.mod", "pyproject.toml",
        "setup.py", "composer.json", "Gemfile", "CMakeLists.txt", "Makefile",
    )

    /** File types that represent human work, never loose temp junk. */
    private val SOURCE_EXTS = setOf(
        "kt", "kts", "java", "py", "pyw", "rs", "go", "c", "cc", "cpp", "cxx", "h", "hpp",
        "cs", "fs", "vb", "js", "mjs", "cjs", "ts", "tsx", "jsx", "vue", "svelte", "php",
        "rb", "pl", "lua", "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd", "sql",
        "md", "rst", "adoc", "tex", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "odt", "ods", "odp", "epub", "html", "htm", "css", "scss", "sass", "less",
    )

    /** Components that mean "inside a project, but regenerable". */
    private val LOOSE_JUNK_COMPONENTS = setOf(
        "cache", "Cache", "caches", "Caches", ".cache",
        "temp", "Temp", "tmp", "Tmp", "logs", "Logs",
        "node_modules", "__pycache__", ".pytest_cache", ".mypy_cache", ".ruff_cache",
        ".tox", ".next", ".nuxt", ".turbo", ".parcel-cache", ".dart_tool",
    )

    /** Folder names that mean "regenerable junk" on a data disk. */
    private val DATA_JUNK_NAMES = setOf(
        "cache", "Cache", "caches", "Caches", ".cache",
        "temp", "Temp", "tmp", "Tmp", ".tmp",
        "logs", "Logs", "log", "Log",
        "shadercache", "node_modules", "__pycache__", ".pytest_cache",
        ".mypy_cache", ".ruff_cache", ".tox", ".next", ".nuxt", ".turbo",
        ".parcel-cache", ".dart_tool", "build", "dist", "out", "target",
        "Trash", ".Trash",
    )

    private val SECRET_FILES = setOf(
        ".env", ".git-credentials", ".netrc", "credentials.json", "auth.json",
        "cookies.sqlite", "login data", "wallet.dat", "known_hosts",
    )
}
