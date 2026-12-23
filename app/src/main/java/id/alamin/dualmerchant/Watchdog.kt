package id.alamin.dualmerchant

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

/** Mencari akun kedua (Work Profile) dari akun utama. */
object Profiles {
    private const val TYPE_MANAGED = "android.os.usertype.profile.MANAGED"

    fun find(ctx: Context): UserHandle? {
        val um = ctx.getSystemService(Context.USER_SERVICE) as UserManager
        val me = Process.myUserHandle()
        val others = um.userProfiles.filter { it != me }
        if (others.isEmpty()) return null
        if (Build.VERSION.SDK_INT >= 35) {
            // Android 15 bisa punya "Private Space"; pilih yang Work Profile.
            val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
            var anyKnown = false
            for (h in others) {
                val type = runCatching { la.getLauncherUserInfo(h)?.userType }.getOrNull()
                if (type != null) anyKnown = true
                if (type == TYPE_MANAGED) return h
            }
            if (anyKnown) return null
        }
        return others.first()
    }

    fun isPaused(ctx: Context, h: UserHandle): Boolean {
        val um = ctx.getSystemService(Context.USER_SERVICE) as UserManager
        return runCatching { um.isQuietModeEnabled(h) }.getOrDefault(false)
    }
}

object Watchdog {
    private const val JOB_ID = 4242

    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if (js.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, WatchdogJob::class.java))
            .setPeriodic(15 * 60 * 1000L)
            .setPersisted(true)
            .build()
        runCatching { js.schedule(job) }
    }

    fun check(ctx: Context) {
        if (ProfileSetup.isProfileOwner(ctx)) {
            // Di akun kedua: pasang ulang izin supaya tetap bunyi, dan cek aplikasi yang berhenti.
            ProfileSetup.maintain(ctx)
            val here = ProfileSetup.merchantsInstalledHere(ctx)
            Health.notify(ctx, Health.stoppedHere(ctx, here), here, "akun kedua")
            return
        }
        PrinterSwitchService.start(ctx)
        val parentApps = Merchants.installedInParent(ctx).map { it.pkg }
        Health.notify(ctx, Health.stoppedHere(ctx, parentApps), parentApps, "akun utama")
        val h = Profiles.find(ctx) ?: return
        if (Profiles.isPaused(ctx, h)) Notifier.profileOff(ctx) else Notifier.cancelProfileOff(ctx)
    }
}

class WatchdogJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        runCatching { Watchdog.check(this) }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching {
            Watchdog.schedule(context)
            Watchdog.check(context)
        }
    }
}
