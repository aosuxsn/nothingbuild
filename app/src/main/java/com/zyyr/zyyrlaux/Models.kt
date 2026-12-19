package com.zyyr.zyyrlaux

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Satu game yang sudah diimpor ke ZyyrLauX. */
data class GameEntry(
    val pkg: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val abis: List<String>,
    val minSdk: Int,
    val glEs: Int,
    val dir: String,
    val profileId: String = "auto",
) {
    val dirFile get() = File(dir)
    val obbDir get() = File(dir, "obb")
    val dataDir get() = File(dir, "data")
    fun apkFiles(): List<File> =
        File(dir, "apks").listFiles { f -> f.name.endsWith(".apk") }?.sortedBy { it.name } ?: emptyList()

    fun hasObb() = obbDir.walkTopDown().any { it.isFile }
    fun hasData() = dataDir.walkTopDown().any { it.isFile }

    fun toJson() = JSONObject().apply {
        put("pkg", pkg); put("label", label); put("versionName", versionName)
        put("versionCode", versionCode); put("abis", JSONArray(abis))
        put("minSdk", minSdk); put("glEs", glEs); put("dir", dir); put("profileId", profileId)
    }

    companion object {
        fun fromJson(o: JSONObject) = GameEntry(
            pkg = o.getString("pkg"),
            label = o.getString("label"),
            versionName = o.optString("versionName"),
            versionCode = o.optLong("versionCode"),
            abis = o.getJSONArray("abis").let { a -> (0 until a.length()).map { a.getString(it) } },
            minSdk = o.optInt("minSdk"),
            glEs = o.optInt("glEs"),
            dir = o.getString("dir"),
            profileId = o.optString("profileId", "auto"),
        )
    }
}

class GameRepository(ctx: Context) {
    private val file = File(ctx.filesDir, "library.json")

    fun load(): List<GameEntry> = try {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { GameEntry.fromJson(a.getJSONObject(it)) }
    } catch (e: Exception) {
        emptyList()
    }

    fun save(list: List<GameEntry>) {
        file.writeText(JSONArray(list.map { it.toJson() }).toString())
    }
}
