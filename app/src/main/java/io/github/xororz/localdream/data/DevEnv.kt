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

    // Not an environment variable: when set (and a plain DiT file exists next to the
    // ConvRot one) the backend is started without --dit_convrot.
    const val NO_CONVROT_KEY = "dev_no_convrot"

    fun noConvRot(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(NO_CONVROT_KEY, false)

    fun setNoConvRot(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(NO_CONVROT_KEY, value).apply()
    }

    /** `text` with every line that sets [name] removed and, if [value] is not null, NAME=VALUE appended. */
    fun with(text: String, name: String, value: String?): String {
        val kept = text.lines().filter { raw ->
            val line = raw.trim()
            val eq = line.indexOf('=')
            !(eq > 0 && line.substring(0, eq).trim() == name)
        }.dropLastWhile { it.isBlank() }
        val out = if (value == null) kept else kept + "$name=$value"
        return out.joinToString("\n")
    }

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
