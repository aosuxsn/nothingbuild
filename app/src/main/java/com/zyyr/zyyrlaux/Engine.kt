package com.zyyr.zyyrlaux

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import java.io.File

/**
 * Lapisan eksekusi game. Ada dua implementasi:
 *  - [SystemInstallEngine]: pasang lewat PackageInstaller Android (bekerja nyata, tapi hanya untuk
 *    game yang ABI-nya cocok dengan CPU perangkat).
 *  - [VirtualEngine]: titik sambung untuk container/virtualisasi (belum terpasang, lihat README).
 */
interface GameEngine {
    val name: String
    fun isAvailable(): Boolean
    fun install(ctx: Context, game: GameEntry)
    /** Mengembalikan pesan error, atau null jika berhasil. */
    fun launch(ctx: Context, game: GameEntry, profile: SpecProfile): String?
}

object Engines {
    val system = SystemInstallEngine()
    val virtual = VirtualEngine()

    fun forGame(g: GameEntry): GameEngine? =
        if (Compat.check(g.abis).native) system else if (virtual.isAvailable()) virtual else null
}

/** Menulis profil spesifikasi ke <game>/profile.json agar bisa dibaca engine virtual. */
fun writeProfile(game: GameEntry, p: SpecProfile) {
    File(game.dir, "profile.json").writeText(p.toJson().toString(2))
}

class SystemInstallEngine : GameEngine {
    override val name = "Pemasangan sistem"
    override fun isAvailable() = true

    override fun install(ctx: Context, game: GameEntry) {
        val apks = game.apkFiles()
        require(apks.isNotEmpty()) { "APK tidak ditemukan" }
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(game.pkg)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            for (f in apks) {
                f.inputStream().use { i ->
                    s.openWrite(f.name, 0, f.length()).use { o -> i.copyTo(o, 1 shl 16); s.fsync(o) }
                }
            }
            val intent = Intent(ctx, InstallResultReceiver::class.java).setAction(InstallResultReceiver.ACTION)
            val pi = PendingIntent.getBroadcast(
                ctx, id, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            s.commit(pi.intentSender)
        }
    }

    override fun launch(ctx: Context, game: GameEntry, profile: SpecProfile): String? {
        writeProfile(game, profile)
        val i = ctx.packageManager.getLaunchIntentForPackage(game.pkg)
            ?: return "Game belum terpasang. Tekan “Pasang” dulu."
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return null
    }
}

/**
 * TITIK SAMBUNG untuk engine virtualisasi (mis. container ala VirtualApp / runtime 32-bit /
 * penerjemah ARM). Kelas ini sengaja belum mengimplementasikan eksekusi: lihat README.
 * Yang sudah disiapkan untuk engine: APK + split di <game>/apks, OBB di <game>/obb,
 * data di <game>/data, dan profil spesifikasi di <game>/profile.json.
 */
class VirtualEngine : GameEngine {
    override val name = "Container virtual"
    override fun isAvailable() = false
    override fun install(ctx: Context, game: GameEntry) = error("Engine virtual belum terpasang")
    override fun launch(ctx: Context, game: GameEntry, profile: SpecProfile): String? {
        writeProfile(game, profile)
        return "Engine virtual belum terpasang."
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (confirm != null) ctx.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS ->
                Toast.makeText(ctx, "Game berhasil dipasang", Toast.LENGTH_LONG).show()
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                val hint = if (msg.contains("ABI", true)) "\nCPU perangkat tidak cocok dengan game ini." else ""
                Toast.makeText(ctx, "Gagal memasang ($st): $msg$hint", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object { const val ACTION = "com.zyyr.zyyrlaux.INSTALL_RESULT" }
}
