package com.zyyr.zyyrlaux

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import java.io.File

/**
 * Folder impor data/OBB:
 *   /storage/emulated/0/ZyyrLauX/Android/data&obb/<package>/obb/*.obb
 *   /storage/emulated/0/ZyyrLauX/Android/data&obb/<package>/data/**
 * Juga diterima: <package>/ berisi file langsung, atau file loose "main.<ver>.<package>.obb".
 */
object Storage {
    val root: File get() = File(Environment.getExternalStorageDirectory(), "ZyyrLauX/Android/data&obb")

    fun hasAccess(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun ensure(): Boolean = try { root.mkdirs() || root.isDirectory } catch (_: Exception) { false }

    /** Nama package yang punya data/OBB di folder impor. */
    fun scanPackages(): List<String> {
        val r = root.listFiles() ?: return emptyList()
        val out = linkedSetOf<String>()
        r.forEach { f ->
            if (f.isDirectory) out += f.name
            else if (f.name.endsWith(".obb")) {
                // main.<versi>.<package>.obb
                val p = f.name.removeSuffix(".obb").split('.')
                if (p.size >= 4) out += p.drop(2).joinToString(".")
            }
        }
        return out.toList()
    }
}

data class ImportResult(val files: Int, val bytes: Long, val systemCopied: Boolean, val note: String)

object DataObbImporter {
    private class Stat { var files = 0; var bytes = 0L }

    fun import(game: GameEntry, alsoSystem: Boolean, progress: (String) -> Unit): ImportResult {
        val pkg = game.pkg
        val st = Stat()
        game.obbDir.mkdirs(); game.dataDir.mkdirs()
        copyFor(pkg, game.obbDir, game.dataDir, st, progress)

        var sysOk = false
        var note = "Disalin ke penyimpanan ZyyrLauX."
        if (alsoSystem) {
            val ext = Environment.getExternalStorageDirectory()
            try {
                copyFor(pkg, File(ext, "Android/obb/$pkg"), File(ext, "Android/data/$pkg"), Stat(), progress)
                sysOk = true
                note += " Juga disalin ke Android/obb & Android/data."
            } catch (e: Exception) {
                note += " Android/obb & Android/data tidak bisa ditulis di versi Android ini (dibatasi sistem)."
            }
        }
        return ImportResult(st.files, st.bytes, sysOk, note)
    }

    private fun copyFor(pkg: String, destObb: File, destData: File, st: Stat, progress: (String) -> Unit) {
        val folder = File(Storage.root, pkg)
        if (folder.isDirectory) {
            val o = File(folder, "obb")
            val d = File(folder, "data")
            if (o.isDirectory || d.isDirectory) {
                if (o.isDirectory) copy(o, destObb, st, progress)
                if (d.isDirectory) copy(d, destData, st, progress)
            } else {
                folder.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".obb")) copy(f, File(destObb, f.name), st, progress)
                    else copy(f, File(destData, f.name), st, progress)
                }
            }
        }
        Storage.root.listFiles { f -> f.isFile && f.name.endsWith(".$pkg.obb") }
            ?.forEach { copy(it, File(destObb, it.name), st, progress) }
    }

    private fun copy(src: File, dst: File, st: Stat, progress: (String) -> Unit) {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles()?.forEach { copy(it, File(dst, it.name), st, progress) }
        } else {
            if (dst.exists() && dst.length() == src.length()) return
            dst.parentFile?.mkdirs()
            progress("Menyalin ${src.name}")
            src.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            st.files++; st.bytes += src.length()
        }
    }
}
