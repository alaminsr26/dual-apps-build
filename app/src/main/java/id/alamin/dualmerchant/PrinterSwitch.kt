package id.alamin.dualmerchant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * PRINTER BERSAMA
 *
 * Hasil tes di Sunmi V3 (Android 13): layanan printer Sunmi berjalan terpisah di tiap akun,
 * dan salinan yang terakhir mencetak memegang printer sampai prosesnya mati. Cetakan dari akun
 * lain hanya tertahan di antrean, lalu langsung keluar begitu salinan pemegang printer dimatikan.
 *
 * Jadi saat akun X mau mencetak, Dual Merchant (lewat Shizuku):
 *  1. mematikan layanan printer di akun lain → printer lepas, cetakan X yang tertahan keluar;
 *  2. memulai ulang aplikasi merchant di akun lain (di latar belakang) supaya sambungan
 *     printernya tersambung lagi ke layanan printer yang baru — tanpa itu cetakan berikutnya
 *     dari akun itu gagal ("printerService is null").
 */
object PrinterSwitch {
    private const val TAG = "DualMerchant"
    const val PRINTER_PKG = "woyou.aidlservice.jiuiv5"
    private const val PREFS = "dm_switch"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context) = prefs(ctx).getBoolean("on", true)

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("on", on).apply()
        if (on) PrinterSwitchService.start(ctx) else ctx.stopService(Intent(ctx, PrinterSwitchService::class.java))
    }

    /** Akun yang sekarang memegang printer (0 = utama, 10 = kedua, -1 = belum tahu). */
    fun owner(ctx: Context): Int = prefs(ctx).getInt("owner", -1)

    private fun setOwner(ctx: Context, user: Int) = prefs(ctx).edit().putInt("owner", user).apply()

    /**
     * Catatan pemegang printer hanya tebakan. Setelah Sunmi restart, Shizuku mati/hidup lagi, atau
     * Dual Merchant dimulai ulang, cetakan bisa terjadi tanpa terdeteksi → catatan dikosongkan.
     */
    fun resetOwner(ctx: Context) = setOwner(ctx, -1)

    /** akun → kapan printer terakhir dilepas untuk akun itu (dalam proses ini). */
    val releasedTo = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    fun lastEvent(ctx: Context): String? = prefs(ctx).getString("last", null)

    private fun log(ctx: Context, s: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        Log.i(TAG, "printer bersama: $s")
        prefs(ctx).edit().putString("last", "$t  $s").apply()
    }

    /** Nomor akun kedua (biasanya 10), atau null kalau belum ada. */
    fun profileUser(ctx: Context): Int? = Profiles.find(ctx)?.hashCode() // UserHandle.hashCode() = nomor user

    fun userLabel(user: Int) = if (user == 0) "akun utama" else "akun kedua"

    /** Paket merchant yang dipantau & dimulai ulang. */
    fun merchantPackages(ctx: Context): List<String> =
        (Merchants.installedInParent(ctx).map { it.pkg } + Merchants.knownPackages)
            .distinct()
            .filter { runCatching { ctx.packageManager.getApplicationInfo(it, 0) }.isSuccess }

    @Volatile private var lastSwitchAt = 0L

    /** "user:paket" → waktu terakhir dimulai ulang oleh Dual Merchant (aturan anti bolak-balik). */
    val restartedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Aplikasi ("user:paket") yang sambungan printernya putus tapi belum dimulai ulang karena sedang dipakai. */
    private fun stale(ctx: Context): Set<String> = prefs(ctx).getStringSet("stale", emptySet()) ?: emptySet()

    /**
     * Pindahkan printer ke [target]. Aman dipanggil berulang: kalau [target] sudah pemegang printer
     * dan tidak [force], tidak melakukan apa-apa.
     * [restartHere]: aplikasi di akun [target] yang sambungan printernya putus → dimulai ulang & dibuka lagi.
     */
    @Synchronized
    fun handover(ctx: Context, target: Int, reason: String, force: Boolean = false, restartHere: String? = null): Boolean {
        val profile = profileUser(ctx) ?: return false
        if (target != 0 && target != profile) return false
        if (Shell.state(ctx) != Shell.State.READY) {
            log(ctx, "tidak bisa memindah printer: Shizuku belum aktif")
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if (!force && owner(ctx) == target && restartHere == null) return true
        if (!force && owner(ctx) == target && now - lastSwitchAt < 3000) return true // log beruntun
        val other = if (target == 0) profile else 0
        val switching = force || owner(ctx) != target

        // 1) Lepas printer dari akun lain: cetakan akun target yang tertahan langsung keluar
        if (switching) {
            Shell.run("am force-stop --user $other $PRINTER_PKG")
            setOwner(ctx, target)
            lastSwitchAt = now
            releasedTo[target] = now
        }

        val fg = foregroundPackage()

        // 2) Aplikasi di akun target yang sambungannya putus: mulai ulang (dibuka lagi kalau sedang tampil)
        val stale = stale(ctx)
        val toRestart = stale.filter { it.startsWith("$target:") }.map { it.substringAfter(':') }.toMutableSet()
        if (restartHere != null) toRestart += restartHere
        val deadHere = mutableListOf<String>()
        for (pkg in toRestart) {
            val showing = fg != null && fg.first == target && fg.second == pkg
            if (!restartApp(target, pkg, reopen = showing || pkg == restartHere)) deadHere += pkg
        }
        warnStopped(ctx, target, deadHere)
        val newStale = stale.filterNot { it.startsWith("$target:") }.toMutableSet()

        // 3) Aplikasi merchant di akun lain: sambungan printernya putus → tandai untuk dimulai ulang
        //    BELAKANGAN (restartStale). Kalau dimulai ulang sekarang, aplikasi itu langsung menyambung &
        //    mengirim perintah awal ke printer sehingga printer direbut lagi sebelum struk akun target keluar.
        if (switching) for (pkg in merchantPackages(ctx)) {
            if (isInstalledFor(pkg, other)) newStale += "$other:$pkg"
        }
        prefs(ctx).edit().putStringSet("stale", newStale).apply()
        log(ctx, if (switching) "printer → ${userLabel(target)} ($reason)" else "aplikasi dimulai ulang ($reason)")
        PrinterSwitchService.refreshNotification(ctx)
        return true
    }

    /**
     * Mulai ulang (di latar belakang) aplikasi di akun [user] yang sambungan printernya putus,
     * kecuali yang sedang tampil di layar. Mengembalikan jumlah aplikasi yang dimulai ulang.
     */
    @Synchronized
    fun restartStale(ctx: Context, user: Int): Int {
        if (Shell.state(ctx) != Shell.State.READY) return 0
        val stale = stale(ctx)
        val fg = foregroundPackage()
        val left = stale.toMutableSet()
        var n = 0
        val dead = mutableListOf<String>()
        for (key in stale.filter { it.startsWith("$user:") }) {
            val pkg = key.substringAfter(':')
            if (fg != null && fg.first == user && fg.second == pkg) continue // sedang dipakai: nanti
            if (!restartApp(user, pkg, reopen = false)) dead += pkg
            left -= key
            n++
        }
        prefs(ctx).edit().putStringSet("stale", left).apply()
        if (n > 0) log(ctx, "$n aplikasi ${userLabel(user)} dimulai ulang" + if (dead.isEmpty()) "" else ", ${dead.size} masih berhenti")
        warnStopped(ctx, user, dead)
        return n
    }

    /** Aplikasi yang tetap "berhenti" tidak menerima notifikasi pesanan → beri tahu kasir sekarang juga. */
    private fun warnStopped(ctx: Context, user: Int, pkgs: List<String>) {
        for (pkg in pkgs) {
            val name = runCatching {
                ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
            PrinterSwitchService.alert(
                ctx, 10 + (pkg.hashCode() and 0xFF) + user,
                "$name ${userLabel(user)} berhenti",
                "Pesanan $name ${userLabel(user)} tidak akan masuk sampai aplikasinya dibuka. Buka $name ${userLabel(user)} sekarang."
            )
        }
    }

    /** true kalau aplikasi [pkg] di akun [user] sedang "berhenti" (tidak menerima notifikasi pesanan). */
    private fun isStopped(user: Int, pkg: String): Boolean? {
        val out = Shell.run("dumpsys package $pkg | grep -E '^ *User $user:'")
        val m = Regex("""stopped=(true|false)""").find(out) ?: return null
        return m.groupValues[1] == "true"
    }

    /**
     * Mulai ulang aplikasi di akun [user]. reopen=false: hidup lagi di latar belakang (notifikasi tetap masuk).
     * Mengembalikan false kalau aplikasi masih "berhenti" setelah semua cara dicoba.
     */
    private fun restartApp(user: Int, pkg: String, reopen: Boolean): Boolean {
        restartedAt["$user:$pkg"] = SystemClock.elapsedRealtime()
        Shell.run("am force-stop --user $user $pkg")
        if (reopen) {
            val comp = Shell.run(
                "cmd package resolve-activity --brief --user $user -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $pkg"
            ).lines().map { it.trim() }.lastOrNull { it.contains('/') }
            if (comp != null) Shell.run("am start --user $user -n $comp")
        } else {
            // force-stop membuat aplikasi "berhenti" (tidak menerima notifikasi pesanan sampai dibuka).
            // Kirim siaran ke penerima androidx bawaan aplikasi supaya prosesnya hidup lagi & status berhenti hilang.
            Shell.run(
                "am broadcast --user $user -f 0x20 -a androidx.profileinstaller.action.SAVE_PROFILE " +
                    "-n $pkg/androidx.profileinstaller.ProfileInstallReceiver"
            )
            if (isStopped(user, pkg) == true) {
                // Pintu cadangan: penerima siaran lain milik aplikasi itu (mis. penerima saat HP menyala)
                val receivers = Shell.run(
                    "cmd package query-receivers --brief --user $user -a android.intent.action.BOOT_COMPLETED -p $pkg"
                ).lines().map { it.trim() }.filter { it.startsWith("$pkg/") }
                for (comp in receivers) {
                    Shell.run("am broadcast --user $user -f 0x20 -a id.alamin.dualmerchant.WAKE -n $comp")
                    if (isStopped(user, pkg) == false) break
                }
            }
        }
        val stopped = isStopped(user, pkg)
        Log.i(TAG, "printer bersama: $pkg akun $user dimulai ulang, berhenti=$stopped")
        return stopped != true
    }

    private fun isInstalledFor(pkg: String, user: Int): Boolean =
        Shell.run("pm list packages --user $user $pkg").lines().any { it.trim() == "package:$pkg" }

    /** (user, paket) aplikasi yang sedang tampil di layar. */
    fun foregroundPackage(): Pair<Int, String>? {
        val out = Shell.run("dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'")
        val m = Regex("""\bu(\d+) ([\w.]+)/""").find(out) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2]
    }
}

/**
 * Layanan di AKUN UTAMA: membaca log Android lewat Shizuku dan memindah printer ke akun
 * yang sedang mencetak atau sedang dibuka.
 */
class PrinterSwitchService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    @Volatile private var reader: Thread? = null
    @Volatile private var proc: Process? = null
    @Volatile private var stopped = false
    @Volatile private var warnedDown = false

    /** appId (uid % 100000) → paket merchant. */
    private var merchantByAppId: Map<Int, String> = emptyMap()

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("printer-switch").apply { start() }
        worker = Handler(thread.looper)
        // Begitu Shizuku menyala, langsung mulai membaca log (tanpa menunggu 15 detik)
        runCatching { rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(binderListener) }
    }

    private val binderListener = rikka.shizuku.Shizuku.OnBinderReceivedListener {
        worker.post(ensureReader)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        when (intent?.action) {
            ACTION_TO_MAIN -> worker.post {
                val p = PrinterSwitch.profileUser(this)
                if (PrinterSwitch.handover(this, 0, "manual", force = true) && p != null) restartLater(0, p)
            }
            ACTION_TO_PROFILE -> worker.post {
                PrinterSwitch.profileUser(this)?.let { if (PrinterSwitch.handover(this, it, "manual", force = true)) restartLater(it, 0) }
            }
        }
        worker.removeCallbacks(ensureReader)
        worker.post(ensureReader)
        worker.post(goHome)
        return START_STICKY
    }

    /** Jaga pembaca log tetap jalan; coba lagi tiap 15 detik kalau Shizuku belum aktif. */
    private val ensureReader: Runnable = object : Runnable {
        override fun run() {
            if (stopped) return
            worker.removeCallbacks(this) // satu rantai saja walau dipanggil dari beberapa tempat
            val ready = Shell.state(this@PrinterSwitchService) == Shell.State.READY
            if (reader?.isAlive != true && ready) startReader()
            if (!ready && !warnedDown) {
                warnedDown = true
                alert(this@PrinterSwitchService, 2, "Printer bersama tidak aktif",
                    "Shizuku belum berjalan, struk akun kedua bisa tertahan. Jalankan Shizuku (START-SHIZUKU.bat atau Wireless debugging).")
            }
            if (ready) warnedDown = false
            refreshNotification(this@PrinterSwitchService)
            worker.postDelayed(this, 15_000)
        }
    }

    private fun startReader() {
        // Selama pembaca log mati, cetakan tidak terdeteksi → jangan percaya catatan lama
        PrinterSwitch.resetOwner(this)
        PrinterSwitch.releasedTo.clear()
        merchantByAppId = (PrinterSwitch.merchantPackages(this) + packageName).mapNotNull { pkg ->
            runCatching { packageManager.getApplicationInfo(pkg, 0).uid % 100_000 to pkg }.getOrNull()
        }.toMap()
        reader = Thread({
            try {
                // -T 1: hanya log baru. events: wm_on_resume_called (aplikasi dibuka); main: log cetak aplikasi.
                val p = Shell.start("logcat", "-v", "threadtime", "-v", "uid", "-b", "main", "-b", "events", "-T", "1")
                proc = p
                Log.i(TAG, "printer bersama: membaca log")
                p.inputStream.bufferedReader().forEachLine { line -> if (!stopped) onLine(line) }
            } catch (e: Throwable) {
                Log.w(TAG, "printer bersama: pembaca log berhenti: ${e.message}")
            }
        }, "printer-switch-log").apply { isDaemon = true; start() }
    }

    // Kolom log "-v threadtime -v uid": tanggal jam uid pid tid level tag: pesan
    private val lineRe = Regex("""^\S+\s+\S+\s+(\d+)\s+\d+\s+\d+\s+\w\s+(.*?):\s(.*)$""")

    private fun onLine(line: String) {
        val m = lineRe.find(line) ?: return
        val uid = m.groupValues[1].toIntOrNull() ?: return
        val pkg = merchantByAppId[uid % 100_000] ?: return
        val user = uid / 100_000
        val tag = m.groupValues[2].trim()
        val msg = m.groupValues[3]
        val now = SystemClock.elapsedRealtime()
        if (pkg == packageName) {
            // Tes printer Dual Merchant dari akun mana pun
            if (msg.contains(PRINT_MARK)) { lastPrintAt[user] = now; post(user, "tes printer", printing = true) }
            return
        }
        // Aturan 2: aplikasi yang baru dimulai ulang menulis log sambung-printer saat start → abaikan,
        // KECUALI log cetak sungguhan (pesanan yang masuk di jeda ini tetap harus keluar).
        val restarted = PrinterSwitch.restartedAt["$user:$pkg"] ?: 0L
        val strong = PRINT_STRONG.containsMatchIn(msg)
        if (now - restarted < IGNORE_AFTER_RESTART_MS && !strong) return
        val resumed = tag == "wm_on_resume_called"
        // Akun ini melakukan sesuatu yang berhubungan dengan printer → catatan pemegang printer tidak bisa dipercaya
        if (strong || resumed || (ACTIVITY.containsMatchIn(msg) && !NOT_ACTIVITY.containsMatchIn(msg))) lastActivityAt[user] = now
        if (strong) { lastPrintAt[user] = now; printingSince.putIfAbsent(user, now) }
        if (PRINT_DONE.containsMatchIn(msg)) { lastPrintAt[user] = now; lastPrintDoneAt[user] = now; printingSince.remove(user) }
        when {
            // Sambungan printer aplikasi ini putus → pindahkan printer & mulai ulang aplikasinya
            DEAD.containsMatchIn(msg) -> post(user, "sambungan $pkg putus", restart = pkg)
            // Aplikasi sedang mencetak
            strong -> post(user, "mencetak dari $pkg", printing = true)
            PRINT.containsMatchIn(msg) -> post(user, "printer dipakai $pkg")
            // Aplikasi merchant dibuka di layar
            resumed -> post(user, "${pkg.substringAfterLast('.')} dibuka")
        }
    }

    /** "user:paket" → kapan terakhir dipulihkan (per aplikasi, supaya dua aplikasi yang putus bersamaan sama-sama dipulihkan). */
    private val lastRestart = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Waktu terakhir tiap akun mengirim cetakan (aturan 1). */
    private val lastPrintAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /** Waktu terakhir tiap akun memberi tanda "selesai mencetak" (Grab: onPrintResult). */
    private val lastPrintDoneAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /** A1: akun yang sedang mencetak (log mulai cetak sudah terlihat, tanda selesai belum) → waktu mulai. */
    private val printingSince = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /** Berapa lama lagi harus menunggu sebelum printer boleh diambil dari akun [other] (0 = boleh sekarang). */
    private fun waitFor(other: Int): Long {
        val now = SystemClock.elapsedRealtime()
        // A1: selama struk masih dicetak (mulai terlihat, selesai belum), printer dikunci — paling lama MAX_PRINT_MS
        val since = printingSince[other]
        if (since != null) {
            if (now - since < MAX_PRINT_MS) return 2_000L // cek lagi 2 detik lagi
            printingSince.remove(other)
        }
        val last = lastPrintAt[other] ?: return 0L
        val done = lastPrintDoneAt[other] ?: 0L
        // Sudah ada tanda selesai setelah log cetak terakhir → cukup tunggu kertas selesai keluar
        val need = if (done >= last) AFTER_DONE_MS else QUIET_MS
        return (last + need - now).coerceAtLeast(0L)
    }

    /** Waktu terakhir aplikasi merchant di tiap akun melakukan sesuatu yang berhubungan dengan printer. */
    private val lastActivityAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    private fun otherOf(user: Int): Int? {
        val profile = PrinterSwitch.profileUser(this) ?: return null
        return if (user == 0) profile else 0
    }

    /**
     * Catatan "printer dipegang [user]" hanya dipercaya kalau Dual Merchant sendiri yang melepas printer
     * ke [user] dan sejak itu aplikasi di akun lain tidak melakukan apa pun yang berhubungan dengan printer.
     * Selain itu, printer dilepas lagi (GoFood/Shopee bisa mencetak tanpa log cetak yang dikenali).
     */
    private fun trusted(user: Int): Boolean {
        if (PrinterSwitch.owner(this) != user) return false
        val released = PrinterSwitch.releasedTo[user] ?: return false
        val other = otherOf(user) ?: return false
        // Aplikasi akun lain yang dimulai ulang bisa merebut printer lagi saat menyambung
        if ((restartedOthersAt[other] ?: 0L) > released) return false
        return (lastActivityAt[other] ?: 0L) <= released
    }

    /** akun → kapan aplikasinya terakhir dimulai ulang oleh restartLater. */
    private val restartedOthersAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /**
     * Setelah printer pindah ke [target], aplikasi di akun [other] baru dimulai ulang setelah akun
     * [target] selesai mencetak (tidak ada cetakan selama [QUIET_MS]), paling lama ~45 detik.
     */
    private fun restartLater(target: Int, other: Int, startedAt: Long = SystemClock.elapsedRealtime()) {
        worker.removeCallbacks(restartRunnable)
        restartRunnable = Runnable {
            if (PrinterSwitch.owner(this) != target) return@Runnable // printer sudah pindah lagi
            val now = SystemClock.elapsedRealtime()
            if (waitFor(target) > 0 && now - startedAt < MAX_PRINT_MS + QUIET_MS) {
                restartLater(target, other, startedAt); return@Runnable
            }
            if (PrinterSwitch.restartStale(this, other) > 0) restartedOthersAt[other] = SystemClock.elapsedRealtime()
        }
        worker.postDelayed(restartRunnable, RESTART_OTHERS_DELAY_MS)
    }
    private var restartRunnable = Runnable {}

    /**
     * A3: pesanan terbanyak ada di akun utama → setelah HOME_AFTER_MS tanpa cetakan dari akun mana pun,
     * printer dikembalikan ke akun utama, supaya struk akun utama langsung keluar tanpa perlu dipindah.
     */
    private val goHome: Runnable = object : Runnable {
        override fun run() {
            if (stopped) return
            worker.removeCallbacks(this)
            runCatching {
                val profile = PrinterSwitch.profileUser(this@PrinterSwitchService)
                val ready = Shell.state(this@PrinterSwitchService) == Shell.State.READY
                if (profile != null && ready && pending == null && PrinterSwitch.owner(this@PrinterSwitchService) != 0) {
                    val now = SystemClock.elapsedRealtime()
                    val lastAny = maxOf(
                        lastPrintAt[0] ?: 0L, lastPrintAt[profile] ?: 0L,
                        PrinterSwitch.releasedTo.values.maxOrNull() ?: 0L, startedAtMs
                    )
                    if (now - lastAny >= HOME_AFTER_MS && waitFor(0) == 0L && waitFor(profile) == 0L) {
                        request(0, "pulang ke akun utama", null)
                    }
                }
            }.onFailure { Log.w(TAG, "printer bersama: pulang gagal: ${it.message}") }
            worker.postDelayed(this, 5_000)
        }
    }
    private val startedAtMs = SystemClock.elapsedRealtime()

    private data class Pending(val user: Int, val reason: String, val restart: String?, val force: Boolean)
    @Volatile private var pending: Pending? = null
    private val runPending = Runnable { pending?.let { pending = null; request(it.user, it.reason, it.restart, it.force) } }

    private fun post(user: Int, reason: String, restart: String? = null, printing: Boolean = false) {
        val profile = PrinterSwitch.profileUser(this) ?: return
        if (user != 0 && user != profile) return
        var force = false
        if (restart == null) {
            if (PrinterSwitch.owner(this) == user) {
                // Dibuka / log printer biasa: cukup catatan. Mencetak: catatan harus bisa dipercaya.
                if (!printing || trusted(user)) return
                val since = SystemClock.elapsedRealtime() - (PrinterSwitch.releasedTo[user] ?: 0L)
                if (since < 3_000) return // baru saja dilepas
                force = true
            }
        } else {
            val now = SystemClock.elapsedRealtime()
            val key = "$user:$restart"
            if (now - (lastRestart[key] ?: 0L) < 20_000) return // jangan mulai ulang berkali-kali karena log beruntun
            lastRestart[key] = now
        }
        val why = if (force) "$reason, pastikan printer lepas" else reason
        worker.post { request(user, why, restart, force) }
    }

    /** Aturan 1: printer tidak direbut selama akun lain masih/baru mencetak. Jalan di thread worker. */
    private fun request(user: Int, reason: String, restart: String?, force: Boolean = false) {
        val owner = PrinterSwitch.owner(this)
        val other = otherOf(user) ?: return
        if (owner != user || force) {
            val wait = waitFor(other)
            if (wait > 0) {
                pending = Pending(user, reason, restart, force)
                worker.removeCallbacks(runPending)
                worker.postDelayed(runPending, wait + 200)
                Log.i(TAG, "printer bersama: ${PrinterSwitch.userLabel(other)} masih mencetak, pindah ditunda")
                return
            }
        }
        val ok = PrinterSwitch.handover(this, user, reason, force = force, restartHere = restart)
        if (ok) restartLater(user, other)
        if (ok && restart != null) alert(
            this, 1,
            "Struk ${appName(restart)} ${PrinterSwitch.userLabel(user)} sempat gagal",
            "Sudah dipulihkan. Buka pesanannya lalu tekan \"Coba lagi\"."
        )
    }

    private fun appName(pkg: String) =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }
            .getOrDefault(pkg.substringAfterLast('.'))

    private fun startForegroundCompat() {
        val n = buildNotification(this)
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, n)
    }

    override fun onDestroy() {
        stopped = true
        runCatching { rikka.shizuku.Shizuku.removeBinderReceivedListener(binderListener) }
        worker.removeCallbacksAndMessages(null)
        runCatching { proc?.destroy() }
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "DualMerchant"
        private const val CH = "printer_switch"
        private const val ID = 4400
        const val ACTION_TO_MAIN = "id.alamin.dualmerchant.PRINTER_TO_MAIN"
        const val ACTION_TO_PROFILE = "id.alamin.dualmerchant.PRINTER_TO_PROFILE"
        /** Penanda di log saat Dual Merchant akan mencetak tes (dari akun mana pun). */
        const val PRINT_MARK = "DM_PRINT_REQUEST"
        /** Aturan 1: jeda aman setelah cetakan terakhir sebelum printer boleh dipindah. */
        private const val QUIET_MS = 20_000L
        /** Jeda setelah tanda "selesai mencetak" supaya kertas selesai keluar sebelum printer diambil. */
        private const val AFTER_DONE_MS = 5_000L
        /** A1: batas lama satu cetakan kalau tanda selesai tidak pernah muncul. */
        private const val MAX_PRINT_MS = 60_000L
        /** A3: printer pulang ke akun utama setelah tidak ada cetakan selama ini. */
        private const val HOME_AFTER_MS = 120_000L
        /** Aturan 2: abaikan log aplikasi yang baru dimulai ulang. */
        private const val IGNORE_AFTER_RESTART_MS = 20_000L
        /** Jeda sebelum aplikasi akun lain dimulai ulang setelah printer pindah. */
        private const val RESTART_OTHERS_DELAY_MS = 10_000L
        private const val CH_ALERT = "printer_alert"

        /** Notifikasi penting (bunyi) untuk kasir. */
        fun alert(ctx: Context, id: Int, title: String, text: String) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Peringatan printer", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            runCatching {
                nm.notify(4500 + id, Notification.Builder(ctx, CH_ALERT)
                    .setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(open).setAutoCancel(true).build())
            }
        }

        /** Pola log cetak sungguhan (bukan sekadar menyambung ke printer saat aplikasi dibuka). */
        private val PRINT_STRONG = Regex(
            """enterPrinterBuffer|commitPrinterBuffer|printText|printOriginalText|printBitmap|printColumnsString|sendRAWData|cutPaper""",
            RegexOption.IGNORE_CASE
        )

        /** Tanda aplikasi selesai mencetak (Grab: GrabPosPlugin.onPrintResult). */
        private val PRINT_DONE = Regex("""onPrintResult""", RegexOption.IGNORE_CASE)

        /** Log yang kemungkinan berhubungan dengan cetak (GoFood/Shopee belum diketahui pola pastinya). */
        private val ACTIVITY = Regex("""print|struk|receipt""", RegexOption.IGNORE_CASE)
        private val NOT_ACTIVITY = Regex("""fingerprint|printStackTrace|blueprint""", RegexOption.IGNORE_CASE)

        /** Pola log aplikasi yang sedang mencetak (Grab: "enterPrinterBuffer"). */
        private val PRINT = Regex(
            """enterPrinterBuffer|commitPrinterBuffer|printerInit|printText|printOriginalText|printBitmap|printColumnsString|sendRAWData|cutPaper|InnerPrinter|SunmiPrinter|IWoyouService""",
            RegexOption.IGNORE_CASE
        )

        /** Pola log sambungan printer yang putus. */
        private val DEAD = Regex(
            """printerService is null|DeadObjectException.*(print|woyou)|woyou.*DeadObject""",
            RegexOption.IGNORE_CASE
        )

        /** Dipanggil saat aplikasi dibuka & setelah restart (hanya di akun utama). */
        fun start(ctx: Context) {
            if (ProfileSetup.isProfileOwner(ctx) || !PrinterSwitch.isEnabled(ctx)) return
            if (PrinterSwitch.profileUser(ctx) == null) return
            runCatching { ctx.startForegroundService(Intent(ctx, PrinterSwitchService::class.java)) }
                .onFailure { Log.w(TAG, "printer bersama tidak bisa dimulai: ${it.message}") }
        }

        fun command(ctx: Context, action: String) {
            runCatching { ctx.startForegroundService(Intent(ctx, PrinterSwitchService::class.java).setAction(action)) }
        }

        private fun buildNotification(ctx: Context): Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Printer bersama", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val ready = Shell.state(ctx) == Shell.State.READY
            val owner = PrinterSwitch.owner(ctx)
            val title = if (ready) "Printer bersama aktif" else "Printer bersama: Shizuku belum aktif"
            val text = when {
                !ready -> "Struk akun kedua bisa tertahan. Jalankan Shizuku lalu buka Dual Merchant."
                owner < 0 -> "Printer pindah otomatis ke akun yang mencetak"
                else -> "Printer sekarang di ${PrinterSwitch.userLabel(owner)}"
            }
            fun action(label: String, act: String, code: Int) = Notification.Action.Builder(
                null, label,
                PendingIntent.getForegroundService(
                    ctx, code, Intent(ctx, PrinterSwitchService::class.java).setAction(act),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            ).build()
            val b = Notification.Builder(ctx, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
            if (ready) {
                b.addAction(action("Printer → utama", ACTION_TO_MAIN, 1))
                b.addAction(action("Printer → kedua", ACTION_TO_PROFILE, 2))
            }
            return b.build()
        }

        fun refreshNotification(ctx: Context) {
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID, buildNotification(ctx)) }
        }
    }
}
