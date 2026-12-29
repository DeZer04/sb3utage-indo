// What the studio remembers (shell.js store / kv): the theme, the mod form, the tested bases, the last game file or
// folder (a persisted SAF Uri permission, "Buka lagi") and the base .patch.
package io.github.dezer04.sb3umodstudio

import android.content.Context
import io.github.dezer04.sb3umodstudio.core.Json
import io.github.dezer04.sb3umodstudio.core.studio.ModForm

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("sb3ums", Context.MODE_PRIVATE)

    var theme: String
        get() = p.getString("theme", "") ?: ""
        set(v) = p.edit().putString("theme", v).apply()

    var form: ModForm
        get() = try {
            @Suppress("UNCHECKED_CAST") val m = Json.parse(p.getString("meta", "{}") ?: "{}") as Map<String, Any?>
            fun s(k: String, d: String = "") = (m[k] as? String)?.takeIf { it.isNotEmpty() } ?: d
            ModForm(s("id"), s("name"), s("version", "1.0"), s("author"), s("description"), s("license"))
        } catch (e: Exception) { ModForm() }
        set(f) = p.edit().putString("meta", Json.stringify(linkedMapOf("id" to f.id, "name" to f.name, "version" to f.version, "author" to f.author,
            "description" to f.description, "license" to f.license))).apply()

    private fun list(k: String, d: List<String>): List<String> {
        val v = p.getString(k, null) ?: return d
        return try { (Json.parse(v) as List<*>).map { it.toString() } } catch (e: Exception) { d }
    }
    var tested: List<String>
        get() = list("tested", listOf("jp"))
        set(v) = p.edit().putString("tested", Json.stringify(v)).apply()
    var testedExtra: List<String>
        get() = list("testedExtra", emptyList())
        set(v) = p.edit().putString("testedExtra", Json.stringify(v)).apply()
    var basesOnly: Boolean
        get() = p.getBoolean("basesOnly", false)
        set(v) = p.edit().putBoolean("basesOnly", v).apply()

    /** the beta switch of Buat Karakter */
    var maker: Boolean
        get() = p.getBoolean("maker", true)
        set(v) = p.edit().putBoolean("maker", v).apply()

    /** the last game: Uri, "disc" or "folder", display name */
    class Last(val uri: String, val kind: String, val name: String)
    var last: Last?
        get() = p.getString("lastUri", null)?.let { Last(it, p.getString("lastKind", "disc")!!, p.getString("lastName", "")!!) }
        set(v) { p.edit().apply { if (v == null) remove("lastUri") else { putString("lastUri", v.uri); putString("lastKind", v.kind); putString("lastName", v.name) } }.apply() }

    /** the base .patch (Uri, file name) and whether "JP + patch" is chosen */
    var patchUri: String?
        get() = p.getString("patchUri", null)
        set(v) = p.edit().putString("patchUri", v).apply()
    var patchName: String
        get() = p.getString("patchName", "") ?: ""
        set(v) = p.edit().putString("patchName", v).apply()
    var usePatch: Boolean
        get() = p.getBoolean("usePatch", false)
        set(v) = p.edit().putBoolean("usePatch", v).apply()
}
