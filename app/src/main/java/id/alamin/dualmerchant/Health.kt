package id.alamin.dualmerchant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.os.UserHandle

/**
 * Mendeteksi aplikasi merchant yang tidak berjalan: "dihentikan paksa" (Force stop) atau belum
 * pernah dibuka setelah digandakan. Dalam keadaan ini Android tidak mengirim notifikasi pesanan
 * sama sekali, jadi pesanan tidak bunyi.
 */
object Health {
    private const val CH = "app_stopped"

    private fun isStopped(ai: ApplicationInfo?) = ai != null && ai.flags and ApplicationInfo.FLAG_STOPPED != 0

    /** Aplikasi merchant di akun ini yang sedang berhenti. */
    fun stoppedHere(ctx: Context, pkgs: Collection<String>): List<String> =
        pkgs.filter { p -> isStopped(runCatching { ctx.packageManager.getApplicationInfo(p, 0) }.getOrNull()) }

    /** Dari akun utama: aplikasi di akun kedua yang sedang berhenti. */
    fun stoppedInProfile(ctx: Context, h: UserHandle, pkgs: Collection<String>): List<String> {
        val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        return pkgs.filter { p -> isStopped(runCatching { la.getApplicationInfo(p, 0, h) }.getOrNull()) }
    }

    /** Notifikasi berbunyi per aplikasi yang berhenti; ketuk untuk membuka (menyalakan lagi) aplikasinya. */
    fun notify(ctx: Context, stopped: List<String>, all: Collection<String>, who: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CH, "Aplikasi merchant berhenti", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Muncul kalau Grab/GoFood/Shopee berhenti sehingga pesanan tidak bunyi"
            }
        )
        for (p in all) {
            val id = 1000 + (p.hashCode() and 0xFFF)
            if (p !in stopped) { runCatching { nm.cancel(id) }; continue }
            val label = runCatching {
                ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(p, 0)).toString()
            }.getOrDefault(p)
            val launch = ctx.packageManager.getLaunchIntentForPackage(p) ?: continue
            val pi = PendingIntent.getActivity(ctx, id, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(ctx, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("$label ($who) tidak berjalan")
                .setContentText("Pesanan tidak akan masuk & bunyi. Ketuk untuk membuka.")
                .setStyle(Notification.BigTextStyle().bigText("$label di $who sedang berhenti, jadi pesanan tidak akan masuk & bunyi. Ketuk untuk membuka lalu pastikan sudah login."))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            runCatching { nm.notify(id, n) }
        }
    }
}
