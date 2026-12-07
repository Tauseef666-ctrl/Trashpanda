package trashpanda.platform.io

import trashpanda.platform.Platform

/**
 * Expands environment variables in rule patterns.
 *
 * Windows uses the classic `%VAR%` names. Linux has no `%USERPROFILE%`, so the same
 * rule catalog is made portable with XDG aliases — a rule written as
 * `%USERPROFILE%/.gradle/caches/...` means `~/.gradle/caches/...` on both systems,
 * instead of silently matching nothing.
 *
 * Unknown variables are left in place — a pattern that can't resolve must never
 * silently match some other location (TrashPanda rule 6: show the exact path).
 */
object EnvExpand {

    // %VAR% — parens/spaces allowed for names like ProgramFiles(x86)
    private val ENV = Regex("%([A-Za-z0-9_()\\- ]+)%")

    fun expand(pattern: String, env: Map<String, String> = System.getenv()): String {
        val withEnv = pattern.replace(ENV) { m ->
            resolve(m.groupValues[1], env) ?: m.value
        }
        return expandTilde(withEnv, env)
    }

    private fun resolve(name: String, env: Map<String, String>): String? {
        env[name]?.let { return it }
        if (Platform.isWindows) return null
        val home = home(env)
        return when (name.uppercase()) {
            "USERPROFILE", "HOME" -> home
            "APPDATA", "XDG_CONFIG_HOME" ->
                env["XDG_CONFIG_HOME"]?.takeIf { it.isNotBlank() } ?: "$home/.config"
            "LOCALAPPDATA", "XDG_CACHE_HOME" ->
                env["XDG_CACHE_HOME"]?.takeIf { it.isNotBlank() } ?: "$home/.cache"
            "PROGRAMDATA" -> "/var/lib"
            "TEMP", "TMP" -> "/tmp"
            else -> null
        }
    }

    private fun expandTilde(path: String, env: Map<String, String>): String {
        if (path == "~") return home(env)
        if (path.startsWith("~/") || path.startsWith("~\\")) {
            return home(env) + path.drop(1)
        }
        return path
    }

    /**
     * An explicit USERPROFILE in the supplied map wins (Windows semantics and the
     * unit tests that model a Windows profile on any host). Otherwise HOME, then the
     * JVM's home — never an empty string.
     */
    private fun home(env: Map<String, String>): String =
        env["USERPROFILE"]?.takeIf { it.isNotBlank() }
            ?: env["HOME"]?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home")
            ?: "."
}
