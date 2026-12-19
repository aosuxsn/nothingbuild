package com.zyyr.zyyrlaux

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

object Abi {
    const val ARM64 = "arm64-v8a"
    const val ARM32 = "armeabi-v7a"
    const val X86_64 = "x86_64"
    const val X86 = "x86"

    /** Baca ABI dari folder lib/ di dalam APK, dan dari nama split config.<abi>.apk. */
    fun detect(apks: List<File>): List<String> {
        val out = linkedSetOf<String>()
        for (apk in apks) {
            val n = apk.name.lowercase()
            when {
                "arm64_v8a" in n -> out += ARM64
                "armeabi_v7a" in n -> out += ARM32
                "x86_64" in n -> out += X86_64
                n.contains("config.x86") -> out += X86
            }
            try {
                ZipFile(apk).use { z ->
                    for (e in z.entries()) {
                        val p = e.name.split('/')
                        if (p.size >= 3 && p[0] == "lib" && e.name.endsWith(".so")) out += p[1]
                    }
                }
            } catch (_: Exception) { }
        }
        return out.toList()
    }
}

enum class Verdict(val title: String, val detail: String, val native: Boolean) {
    OK("Kompatibel", "ABI game cocok dengan CPU perangkat.", true),
    NEED_32("Perlu runtime 32-bit", "Game 32-bit, tetapi CPU perangkat hanya 64-bit.", false),
    NEED_64("Perlu runtime 64-bit", "Game 64-bit, tetapi CPU/OS perangkat hanya 32-bit.", false),
    NEED_TRANSLATION("Perlu terjemahan ABI", "Arsitektur CPU game berbeda (mis. x86 vs ARM).", false),
}

object Compat {
    fun deviceAbis(): List<String> = Build.SUPPORTED_ABIS.toList()

    fun check(gameAbis: List<String>): Verdict {
        if (gameAbis.isEmpty()) return Verdict.OK // game murni Java/Unity-IL2CPP tanpa .so
        val dev = deviceAbis().toSet()
        if (gameAbis.any { it in dev }) return Verdict.OK
        val has64 = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
        val has32 = Build.SUPPORTED_32_BIT_ABIS.isNotEmpty()
        return when {
            Abi.ARM64 in gameAbis && !has64 -> Verdict.NEED_64
            (Abi.ARM32 in gameAbis || "armeabi" in gameAbis) && !has32 -> Verdict.NEED_32
            else -> Verdict.NEED_TRANSLATION
        }
    }
}

/** Profil spesifikasi yang akan "dipakaikan" ke game oleh engine. */
data class SpecProfile(
    val id: String,
    val name: String,
    val ramMb: Int,
    val cores: Int,
    val resScale: Float,
    val fpsCap: Int,
    val gpu: String,
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("ramMb", ramMb); put("cores", cores)
        put("resScale", resScale.toDouble()); put("fpsCap", fpsCap); put("gpu", gpu)
        put("spoofModel", "ZyyrLauX-$id")
    }
}

object Profiles {
    val LOW = SpecProfile("low", "Minimum (RAM 2 GB, 4 core)", 2048, 4, 0.6f, 30, "Adreno 506")
    val MID = SpecProfile("mid", "Menengah (RAM 4 GB, 6 core)", 4096, 6, 0.8f, 45, "Adreno 618")
    val HIGH = SpecProfile("high", "Tinggi (RAM 8 GB, 8 core)", 8192, 8, 1.0f, 60, "Adreno 730")
    val tiers = listOf(LOW, MID, HIGH)
    val all = listOf(SpecProfile("auto", "Otomatis (sesuaikan game)", 0, 0, 0f, 0, "")) + tiers

    fun byId(id: String) = tiers.firstOrNull { it.id == id }

    fun deviceRamMb(ctx: Context): Int {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return (mi.totalMem / (1024 * 1024)).toInt()
    }

    fun deviceTier(ctx: Context): Int {
        val ram = deviceRamMb(ctx)
        return when {
            ram < 3300 -> 0
            ram < 6500 -> 1
            else -> 2
        }
    }

    /**
     * Heuristik: pilih tier TERENDAH yang masih memadai untuk game, tetapi tidak
     * melebihi kemampuan perangkat. Kebutuhan game ditebak dari OpenGL ES & minSdk.
     */
    fun resolve(ctx: Context, g: GameEntry): SpecProfile {
        byId(g.profileId)?.let { return it }
        val need = if (g.glEs >= 0x30002 || g.minSdk >= 29) 2
        else if (g.glEs >= 0x30000 || g.minSdk >= 26) 1 else 0
        return tiers[minOf(need, deviceTier(ctx))]
    }
}
