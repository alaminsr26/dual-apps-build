package id.alamin.dualmerchant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Notifier {
    private const val CH_ALERT = "alert"
    private const val CH_TEST = "test"
    private const val ID_OFF = 1
    private const val ID_TEST = 2

    private fun nm(ctx: Context) = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun ensureChannels(ctx: Context) {
        val nm = nm(ctx)
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Peringatan akun kedua", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Muncul kalau akun kedua mati sehingga pesanan tidak bunyi"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_TEST, "Tes bunyi", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    fun test(ctx: Context, who: String) {
        ensureChannels(ctx)
        val n = Notification.Builder(ctx, CH_TEST)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Tes bunyi — $who")
            .setContentText("Kalau terdengar, notifikasi di $who normal.")
            .setAutoCancel(true)
            .build()
        runCatching { nm(ctx).notify(ID_TEST, n) }
    }

    fun profileOff(ctx: Context) {
        ensureChannels(ctx)
        val open = Intent(ctx, MainActivity::class.java)
            .setAction(Const.ACTION_UNPAUSE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            ctx, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Akun kedua mati")
            .setContentText("Pesanan di akun kedua tidak akan bunyi. Ketuk untuk nyalakan.")
            .setStyle(Notification.BigTextStyle().bigText("Pesanan Grab, GoFood & Shopee di akun kedua tidak akan bunyi. Ketuk untuk nyalakan."))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm(ctx).notify(ID_OFF, n) }
    }

    fun cancelProfileOff(ctx: Context) {
        runCatching { nm(ctx).cancel(ID_OFF) }
    }
}
