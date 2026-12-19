package com.zyyr.zyyrlaux

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.io.File
import java.util.zip.ZipFile

/** Mengimpor .apk / .xapk / .apks / .apkm ke sandbox ZyyrLauX. */
class GameImporter(private val ctx: Context) {

    val root: File get() = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "games")

    fun import(uri: Uri, progress: (String) -> Unit): GameEntry {
        root.mkdirs()
        val tmp = File(ctx.cacheDir, "import_${System.nanoTime()}.bin")
        val staging = File(root, ".staging_${System.nanoTime()}")
        try {
            progress("Membaca berkas…")
            ctx.contentResolver.openInputStream(uri)?.use { i ->
                tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) }
            } ?: error("Tidak bisa membuka berkas")

            val apksDir = File(staging, "apks").apply { mkdirs() }
            File(staging, "obb").mkdirs(); File(staging, "data").mkdirs()

            val single = ZipFile(tmp).use { it.getEntry("AndroidManifest.xml") != null }
            if (single) {
                tmp.copyTo(File(apksDir, "base.apk"), overwrite = true)
            } else {
                progress("Mengekstrak paket (XAPK/APKS)…")
                extractBundle(tmp, staging, apksDir, progress)
            }

            val apks = apksDir.listFiles { f -> f.name.endsWith(".apk") }?.toList().orEmpty()
            if (apks.isEmpty()) error("Tidak ada APK di dalam berkas")
            val base = pickBase(apks)

            progress("Membaca informasi game…")
            val pm = ctx.packageManager
            val pi = pm.getPackageArchiveInfo(base.path, PackageManager.GET_CONFIGURATIONS)
                ?: error("APK tidak valid / rusak")
            val ai = pi.applicationInfo!!.apply { sourceDir = base.path; publicSourceDir = base.path }
            val label = pm.getApplicationLabel(ai).toString()
            val vc = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
            val glEs = pi.configPreferences?.maxOfOrNull { it.reqGlEsVersion } ?: 0

            val target = File(root, pi.packageName)
            if (target.exists()) target.deleteRecursively()
            if (!staging.renameTo(target)) {
                staging.copyRecursively(target, overwrite = true); staging.deleteRecursively()
            }
            val finalApks = File(target, "apks").listFiles { f -> f.name.endsWith(".apk") }!!.toList()

            return GameEntry(
                pkg = pi.packageName,
                label = label,
                versionName = pi.versionName ?: "",
                versionCode = vc,
                abis = Abi.detect(finalApks),
                minSdk = ai.minSdkVersion,
                glEs = glEs,
                dir = target.path,
            )
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        } finally {
            tmp.delete()
        }
    }

    private fun extractBundle(zipFile: File, staging: File, apksDir: File, progress: (String) -> Unit) {
        ZipFile(zipFile).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory) continue
                val seg = e.name.split('/')
                val dest: File? = when {
                    e.name.endsWith(".apk") -> safe(apksDir, seg.last())
                    seg.size > 3 && seg[0] == "Android" && (seg[1] == "obb" || seg[1] == "data") ->
                        safe(File(staging, seg[1]), seg.drop(3).joinToString("/"))
                    else -> null
                }
                if (dest != null) {
                    progress("Mengekstrak ${seg.last()}")
                    dest.parentFile?.mkdirs()
                    z.getInputStream(e).use { i -> dest.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
                }
            }
        }
    }

    private fun pickBase(apks: List<File>): File =
        apks.firstOrNull { it.name == "base.apk" }
            ?: apks.firstOrNull { !it.name.startsWith("config.") && !it.name.startsWith("split_") }
            ?: apks.maxByOrNull { it.length() }!!

    private fun safe(base: File, rel: String): File {
        val f = File(base, rel).canonicalFile
        require(f.path.startsWith(base.canonicalPath + File.separator)) { "Entri zip tidak aman" }
        return f
    }
}
