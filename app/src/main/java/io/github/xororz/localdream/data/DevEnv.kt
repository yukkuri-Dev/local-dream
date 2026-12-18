package io.github.xororz.localdream.data

import android.content.Context

/**
 * Developer-only environment overrides for the native backend process.
 *
 * Stored as plain text, one KEY=VALUE per line ('#' starts a comment), in the
 * app_prefs file so it survives restarts. Only GGML_* and LOCALDREAM_* names
 * are passed on: the library and DSP search paths the app sets itself must
 * not be overridable from here.
 */
object DevEnv {
    const val PREFS = "app_prefs"
    const val KEY = "dev_env"

    private val NAME = Regex("^(GGML|LOCALDREAM)_[A-Z0-9_]+$")

    fun load(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") ?: ""

    fun save(context: Context, text: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, text).apply()
    }

    /** Valid entries in order; later lines win. */
    fun parse(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val name = line.substring(0, eq).trim()
            if (!NAME.matches(name)) continue
            out[name] = line.substring(eq + 1).trim()
        }
        return out
    }

    /** Names on lines that parse() drops, to tell the user what was ignored. */
    fun rejected(text: String): List<String> = text.lines().mapNotNull { raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
        val eq = line.indexOf('=')
        val name = if (eq > 0) line.substring(0, eq).trim() else line
        if (eq > 0 && NAME.matches(name)) null else name
    }
}
