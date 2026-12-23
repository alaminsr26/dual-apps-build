package id.alamin.dualmerchant

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * Menggandakan aplikasi ke akun kedua dengan cara yang diizinkan Android 9+ untuk aplikasi biasa:
 * memasang APK asli (sama persis dengan di akun utama) lewat PackageInstaller.
 * Android menampilkan konfirmasi "Instal" sekali per aplikasi. Update dari Play Store di akun utama
 * otomatis ikut ke akun kedua karena paketnya sama.
 *
 * Dijalankan DI DALAM akun kedua, dipandu CloneActivity.
 */
object Installer {
    private const val TAG = "DualMerchant"
    private const val PREFS = "dm_install"

    interface Listener {
        fun onConfirm(confirm: Intent)
        fun onProgress()
        fun onFinished()
    }

    @Volatile
    var listener: Listener? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Sedang menunggu hasil satu pemasangan (maks. 2 menit). */
    fun isBusy(ctx: Context): Boolean =
        SystemClock.elapsedRealtime() - prefs(ctx).getLong("busy_since", 0L) < 120_000

    /** Mulai antrean pemasangan (berurutan, satu konfirmasi per aplikasi). */
    fun start(ctx: Context, pkgs: List<String>) {
        if (pkgs.isEmpty()) { listener?.onFinished(); return }
        prefs(ctx).edit().putString("queue", pkgs.joinToString(",")).putLong("busy_since", 0L).apply()
        Log.i(TAG, "antrean gandakan: $pkgs")
        next(ctx)
    }

    fun next(ctx: Context) {
        val queue = prefs(ctx).getString("queue", "")!!.split(",").filter { it.isNotBlank() }.toMutableList()
        while (queue.isNotEmpty()) {
            val pkg = queue.removeAt(0)
            prefs(ctx).edit().putString("queue", queue.joinToString(",")).apply()
            if (ProfileSetup.isInstalledHere(ctx, pkg)) continue
            val paths = ProfileSetup.sourcePaths(ctx, pkg)
            if (paths.isEmpty()) {
                Log.w(TAG, "gandakan $pkg: file APK tidak ditemukan")
                continue
            }
            if (install(ctx, pkg, paths)) {
                prefs(ctx).edit().putLong("busy_since", SystemClock.elapsedRealtime()).apply()
                return // lanjut setelah hasil diterima InstallReceiver
            }
        }
        prefs(ctx).edit().putLong("busy_since", 0L).apply()
        Log.i(TAG, "antrean gandakan selesai")
        listener?.onFinished()
    }

    fun clearBusy(ctx: Context) = prefs(ctx).edit().putLong("busy_since", 0L).apply()

    private fun install(ctx: Context, pkg: String, paths: List<String>): Boolean {
        val pi = ctx.packageManager.packageInstaller
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(pkg)
            val id = pi.createSession(params)
            pi.openSession(id).use { session ->
                paths.forEachIndexed { i, path ->
                    val f = File(path)
                    f.inputStream().use { input ->
                        session.openWrite("part$i.apk", 0, f.length()).use { out ->
                            input.copyTo(out)
                            session.fsync(out)
                        }
                    }
                }
                val status = PendingIntent.getBroadcast(
                    ctx, id,
                    Intent(ctx, InstallReceiver::class.java).putExtra("pkg", pkg),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                session.commit(status.intentSender)
            }
            Log.i(TAG, "gandakan $pkg: dikirim ke Android (${paths.size} file)")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "gandakan $pkg gagal", t)
            false
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.getStringExtra("pkg") ?: ""
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i("DualMerchant", "hasil gandakan $pkg: status=$status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""}")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val l = Installer.listener
                if (l != null) l.onConfirm(confirm)
                else runCatching { context.startActivity(confirm) }
                    .onFailure { Log.w("DualMerchant", "konfirmasi instal gagal dibuka", it) }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                ProfileSetup.afterCloned(context, pkg)
                Installer.listener?.onProgress()
                Installer.next(context)
            }
            else -> {
                // Dibatalkan/gagal: berhenti di sini; CloneActivity menawarkan "Lanjutkan"
                Installer.clearBusy(context)
                Installer.listener?.onProgress()
            }
        }
    }
}
