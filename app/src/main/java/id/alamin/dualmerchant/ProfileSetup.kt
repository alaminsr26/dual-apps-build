package id.alamin.dualmerchant

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import android.util.Log
import java.io.File

/**
 * Semua yang dijalankan DI DALAM akun kedua (Work Profile), tempat aplikasi ini
 * menjadi "profile owner" dan boleh mengatur izin tanpa bertanya.
 */
object ProfileSetup {
    private const val TAG = "DualMerchant"
    private const val PREFS = "dm_profile"

    const val EXTRA_KEY_PKGS = "dm_pkgs"
    private const val EXTRA_SRC_PREFIX = "dm_src_"

    /** Layanan yang dibutuhkan aplikasi merchant agar notifikasi masuk & tidak crash. */
    private val requiredSystemApps = listOf(
        "com.google.android.gms",        // Google Play Services (notifikasi push / FCM)
        "com.google.android.gsf",
        "com.android.vending",
        "com.google.android.webview",
        "com.android.webview",
        "com.google.android.tts",
        "com.android.providers.media",
        "com.android.providers.downloads"
    )

    private val sunmiPrefixes = listOf("com.sunmi", "woyou.", "com.woyou")

    /**
     * Layanan Sunmi yang dipakai aplikasi merchant untuk mencetak struk. Diaktifkan berdasarkan nama
     * karena Android 13+ menyembunyikan paket yang belum ada di akun kedua.
     */
    val sunmiServices = listOf(
        "woyou.aidlservice.jiuiv5",        // layanan printer Sunmi V3 (PrinterX) — terdeteksi di perangkat pengguna
        "com.sunmi.printer.firmware",      // firmware printer Sunmi V3
        "woyou.aidlservice.jiqiservice",   // layanan printer bawaan model lama (InnerPrinter)
        "com.sunmi.extprinterservice",     // printer eksternal / dapur
        "com.sunmi.printerx",
        "com.sunmi.scanner",
        "com.sunmi.cashbox",
        "com.sunmi.hcservice"
    )

    private fun dpm(ctx: Context) =
        ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    private fun admin(ctx: Context) = AdminReceiver.component(ctx)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isProfileOwner(ctx: Context): Boolean =
        runCatching { dpm(ctx).isProfileOwnerApp(ctx.packageName) }.getOrDefault(false)

    // ---------------- data dari akun utama ----------------

    /** Dibuat di akun utama: daftar aplikasi merchant + lokasi file APK-nya. */
    fun buildAdminExtras(ctx: Context): PersistableBundle {
        val b = PersistableBundle()
        val pm = ctx.packageManager
        val pkgs = (Merchants.installedInParent(ctx).map { it.pkg } + Merchants.knownPackages).distinct()
        val present = mutableListOf<String>()
        for (p in pkgs) {
            val ai = runCatching { pm.getApplicationInfo(p, 0) }.getOrNull() ?: continue
            val files = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            b.putStringArray(EXTRA_SRC_PREFIX + p, files.toTypedArray())
            present += p
        }
        b.putStringArray(EXTRA_KEY_PKGS, present.toTypedArray())
        return b
    }

    /** Dipanggil di akun kedua dengan intent pembuatan akun kedua. */
    fun rememberFromProvisioning(ctx: Context, intent: Intent?) {
        val bundle: PersistableBundle = runCatching {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra<PersistableBundle>(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE)
        }.getOrNull() ?: return
        val pkgs = bundle.getStringArray(EXTRA_KEY_PKGS) ?: return
        val e = prefs(ctx).edit()
        // Lokasi APK terbaru dari akun utama selalu menimpa yang lama
        e.putStringSet("pkgs", ((prefs(ctx).getStringSet("pkgs", emptySet()) ?: emptySet()) + pkgs).toSet())
        for (p in pkgs) {
            bundle.getStringArray(EXTRA_SRC_PREFIX + p)?.let { e.putString(EXTRA_SRC_PREFIX + p, it.joinToString("\n")) }
        }
        e.apply()
        Log.i(TAG, "data dari akun utama diterima: ${pkgs.toList()}")
    }

    // ---- Lokasi APK terbaru dikirim lewat clipboard (dibagi antar akun oleh Android) ----

    private const val CLIP_PREFIX = "DUALMERCHANT1|"

    /** Akun utama: isi data "paket=file1;file2" untuk semua aplikasi merchant yang terpasang. */
    fun buildPathPayload(ctx: Context): String {
        val pm = ctx.packageManager
        val parts = (Merchants.installedInParent(ctx).map { it.pkg } + Merchants.knownPackages).distinct().mapNotNull { p ->
            val ai = runCatching { pm.getApplicationInfo(p, 0) }.getOrNull() ?: return@mapNotNull null
            val files = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            p + "=" + files.joinToString(";")
        }
        val sunmi = findSunmiPackages(ctx)
        // Penyedia layanan printer: kalau bukan aplikasi sistem, akun kedua menggandakannya seperti aplikasi biasa
        val printers = findPrinterPackages(ctx)
        val printerParts = printers.mapNotNull { p ->
            val ai = runCatching { pm.getApplicationInfo(p, 0) }.getOrNull() ?: return@mapNotNull null
            val files = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            "#" + p + "=" + files.joinToString(";")
        }
        return CLIP_PREFIX + (parts + printerParts + ("@SUNMI=" + sunmi.joinToString(";"))).joinToString("|")
    }

    /** Akun utama: paket sistem Sunmi yang benar-benar ada di perangkat ini (termasuk penyedia layanan printer). */
    /**
     * Akun utama: semua paket printer Sunmi di perangkat ini, termasuk layanan PrinterX (Sunmi V3 dst.).
     * Dikenali dari layanan printer lama (IWoyouService) atau dari paket Sunmi yang punya layanan
     * berisi kata "print" di namanya.
     */
    fun findPrinterPackages(ctx: Context): List<String> {
        val pm = ctx.packageManager
        val legacy = runCatching {
            pm.queryIntentServices(Intent(Printer.SERVICE_ACTION), 0).map { it.serviceInfo.packageName }
        }.getOrDefault(emptyList())
        @Suppress("DEPRECATION")
        val byService = runCatching { pm.getInstalledPackages(PackageManager.GET_SERVICES) }.getOrDefault(emptyList())
            .filter { pi ->
                sunmiPrefixes.any { pi.packageName.startsWith(it) } &&
                    (pi.packageName.contains("print", ignoreCase = true) ||
                        pi.services?.any { it.name.contains("print", ignoreCase = true) } == true)
            }
            .map { it.packageName }
        val all = (legacy + byService).distinct()
        Log.i(TAG, "paket printer Sunmi di akun utama: $all")
        return all
    }

    fun findSunmiPackages(ctx: Context): List<String> {
        val pm = ctx.packageManager
        val byService = runCatching {
            pm.queryIntentServices(Intent(Printer.SERVICE_ACTION), 0).map { it.serviceInfo.packageName }
        }.getOrDefault(emptyList())
        @Suppress("DEPRECATION")
        val byName = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && sunmiPrefixes.any { pre -> it.packageName.startsWith(pre) } }
            .map { it.packageName }
        return (byService + byName).distinct()
    }

    /** Akun kedua: simpan data dari clipboard bila ada. true kalau ada data baru. */
    fun rememberFromPayload(ctx: Context, text: CharSequence?): Boolean {
        val s = text?.toString() ?: return false
        if (!s.startsWith(CLIP_PREFIX)) return false
        val e = prefs(ctx).edit()
        val pkgs = mutableSetOf<String>()
        val printerPkgs = mutableSetOf<String>()
        for (part in s.removePrefix(CLIP_PREFIX).split("|")) {
            if (part.startsWith("@SUNMI=")) {
                val list = part.removePrefix("@SUNMI=").split(";").filter { it.isNotBlank() }
                e.putStringSet("sunmi_pkgs", list.toSet())
                Log.i(TAG, "paket Sunmi dari akun utama: $list")
                continue
            }
            val isPrinter = part.startsWith("#")
            val body = part.removePrefix("#")
            val i = body.indexOf('=')
            if (i <= 0) continue
            val p = body.substring(0, i)
            if (isPrinter) {
                val files = body.substring(i + 1).split(";").filter { it.isNotBlank() }
                if (files.isNotEmpty()) {
                    e.putString(EXTRA_SRC_PREFIX + p, files.joinToString("\n"))
                    printerPkgs += p
                }
                continue
            }
            val files = part.substring(i + 1).split(";").filter { it.isNotBlank() }
            if (files.isEmpty()) continue
            pkgs += p
            e.putString(EXTRA_SRC_PREFIX + p, files.joinToString("\n"))
        }
        e.putStringSet("pkgs", ((prefs(ctx).getStringSet("pkgs", emptySet()) ?: emptySet()) + pkgs).toSet())
        if (printerPkgs.isNotEmpty()) e.putStringSet("printer_pkgs", printerPkgs)
        e.commit()
        Log.i(TAG, "lokasi APK terbaru diterima: $pkgs")
        if (isProfileOwner(ctx)) enableSunmiNow(ctx)
        return pkgs.isNotEmpty()
    }

    /** Aplikasi yang sudah ada di akun kedua: catat lokasi APK-nya yang sekarang (berubah tiap update). */
    private fun refreshOwnPaths(ctx: Context) {
        val e = prefs(ctx).edit()
        for (p in knownPkgs(ctx)) {
            val ai = runCatching { ctx.packageManager.getApplicationInfo(p, 0) }.getOrNull() ?: continue
            val files = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            e.putString(EXTRA_SRC_PREFIX + p, files.joinToString("\n"))
        }
        e.apply()
    }

    private fun knownPkgs(ctx: Context): Set<String> =
        (prefs(ctx).getStringSet("pkgs", emptySet()) ?: emptySet()) + Merchants.knownPackages

    /** Lokasi file APK suatu aplikasi akun utama yang bisa dibaca dari akun kedua. */
    fun sourcePaths(ctx: Context, pkg: String): List<String> {
        // 1) Kalau Android masih mengizinkan melihatnya langsung
        val direct = runCatching {
            @Suppress("DEPRECATION")
            val ai = ctx.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
            listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
        }.getOrDefault(emptyList())
        if (direct.isNotEmpty() && direct.all { File(it).canRead() }) return direct
        // 2) Dari data yang dikirim saat akun kedua dibuat
        val stored = prefs(ctx).getString(EXTRA_SRC_PREFIX + pkg, null)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()
        if (stored.isNotEmpty() && stored.all { File(it).canRead() }) return stored
        if (stored.isNotEmpty()) Log.w(TAG, "APK $pkg tidak bisa dibaca: $stored")
        return emptyList()
    }

    // ---------------- setup ----------------

    /** Setup akun kedua. Aman dipanggil berulang kali. */
    fun initialize(ctx: Context) {
        val owner = isProfileOwner(ctx)
        Log.i(TAG, "initialize: user=${android.os.Process.myUserHandle()} profileOwner=$owner")
        if (!owner) return
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        val pm = ctx.packageManager

        safe("profile name") { dpm.setProfileName(admin, "Akun Kedua") }
        safe("profile enabled") { dpm.setProfileEnabled(admin) }
        // Semua izin yang diminta aplikasi di akun kedua langsung diberikan.
        safe("auto grant") { dpm.setPermissionPolicy(admin, DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT) }
        // Android memasang blokir "instal dari sumber tidak dikenal" di setiap akun kedua baru,
        // padahal itu jalan untuk menggandakan aplikasi. Cabut.
        safe("allow install") { dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) }
        if (Build.VERSION.SDK_INT >= 29) {
            safe("allow install global") {
                dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
            }
        }
        safe("allow install apps") { dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_INSTALL_APPS) }
        // Clipboard antar akun dipakai untuk menerima lokasi APK terbaru dari akun utama
        safe("allow clipboard") { dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE) }
        // Sebagian aplikasi merchant mencetak lewat Bluetooth "InnerPrinter"
        safe("allow bt sharing") { dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_BLUETOOTH_SHARING) }
        safe("allow bt") { dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_BLUETOOTH) }
        // MainActivity tetap aktif di akun kedua: akun utama memakainya untuk mengirim perintah.
        safe("keep launcher") {
            pm.setComponentEnabledSetting(
                ComponentName(ctx, MainActivity::class.java),
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP
            )
        }
        grantNotifications(ctx, ctx.packageName)
        if (Build.VERSION.SDK_INT >= 30) {
            safe("cross profile packages") { dpm.setCrossProfilePackages(admin, setOf(ctx.packageName)) }
        }
        enableSystemServices(ctx)
        refreshOwnPaths(ctx)
        knownPkgs(ctx).filter { isInstalledHere(ctx, it) }.forEach { applyAppPolicies(ctx, it) }
        unmute(ctx)
        Notifier.ensureChannels(ctx)
        Watchdog.schedule(ctx)
        Log.i(TAG, "initialize selesai: di akun kedua=${merchantsHere(ctx)}, belum=${pendingClones(ctx)}")
    }

    /** Aplikasi merchant yang ada di akun utama tapi belum ada di akun kedua, dan APK-nya terbaca. */
    fun pendingClones(ctx: Context): List<String> {
        val printers = prefs(ctx).getStringSet("printer_pkgs", emptySet()) ?: emptySet()
        return (knownPkgs(ctx) + printers).filter { !isInstalledHere(ctx, it) && sourcePaths(ctx, it).isNotEmpty() }
    }

    /** Layanan printer yang belum ada di akun kedua tapi bisa digandakan (ketuk Instal). */
    fun printerNeedsClone(ctx: Context): Boolean {
        val printers = prefs(ctx).getStringSet("printer_pkgs", emptySet()) ?: emptySet()
        return printers.any { !isInstalledHere(ctx, it) }
    }

    /** Gandakan semua yang belum (satu konfirmasi "Instal" per aplikasi). */
    fun cloneAll(ctx: Context): Int {
        val pending = pendingClones(ctx)
        Installer.start(ctx, pending)
        return pending.size
    }

    fun afterCloned(ctx: Context, pkg: String) = applyAppPolicies(ctx, pkg)

    /** Hapus akun kedua ini (hanya bisa dilakukan pemilik akun kedua, yaitu Dual Merchant). */
    fun removeProfile(ctx: Context) {
        Log.i(TAG, "hapus akun kedua")
        safe("wipe profile") { dpm(ctx).wipeData(0) }
    }

    fun clonedCount(ctx: Context): Int = merchantsHere(ctx).size

    fun merchantsInstalledHere(ctx: Context): List<String> = merchantsHere(ctx)

    /** Dipanggil berkala & setelah restart: pasang ulang izin. */
    fun maintain(ctx: Context) {
        if (!isProfileOwner(ctx)) return
        // Versi lama mematikan Dual Merchant di akun kedua; nyalakan lagi agar akun utama bisa menjangkaunya.
        safe("enable launcher") {
            ctx.packageManager.setComponentEnabledSetting(
                ComponentName(ctx, MainActivity::class.java),
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP
            )
        }
        safe("allow install") { dpm(ctx).clearUserRestriction(admin(ctx), android.os.UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) }
        safe("allow clipboard") { dpm(ctx).clearUserRestriction(admin(ctx), android.os.UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE) }
        safe("auto grant") {
            dpm(ctx).setPermissionPolicy(admin(ctx), DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT)
        }
        grantNotifications(ctx, ctx.packageName)
        merchantsHere(ctx).forEach { applyAppPolicies(ctx, it) }
        enableSystemServices(ctx)
        refreshOwnPaths(ctx)
        unmute(ctx)
    }

    private fun applyAppPolicies(ctx: Context, pkg: String) {
        safe("unhide $pkg") { dpm(ctx).setApplicationHidden(admin(ctx), pkg, false) }
        grantNotifications(ctx, pkg)
    }

    private fun grantNotifications(ctx: Context, pkg: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            safe("notif $pkg") {
                dpm(ctx).setPermissionGrantState(
                    admin(ctx), pkg, Manifest.permission.POST_NOTIFICATIONS,
                    DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                )
            }
        }
        grantPrinterPermissions(ctx, pkg)
    }

    /** Izin yang dibutuhkan untuk mencetak lewat printer Bluetooth (InnerPrinter) di akun kedua. */
    private val printerPermissions: List<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }

    /** Berikan izin Bluetooth/"Perangkat di sekitar"/lokasi. Mengembalikan ringkasan hasil per izin. */
    fun grantPrinterPermissions(ctx: Context, pkg: String): String {
        if (!isProfileOwner(ctx)) return ""
        val res = printerPermissions.map { perm ->
            val ok = runCatching {
                dpm(ctx).setPermissionGrantState(admin(ctx), pkg, perm, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
            }.getOrDefault(false)
            perm.substringAfterLast('.') + (if (ok) " ✓" else " ✗")
        }
        Log.i(TAG, "izin printer $pkg: $res")
        return res.joinToString(", ")
    }

    private fun unmute(ctx: Context) {
        safe("unmute") { dpm(ctx).setMasterVolumeMuted(admin(ctx), false) }
    }

    /**
     * Aktifkan layanan Sunmi (printer dll.) di akun kedua. Mengembalikan pesan error Android
     * yang pertama untuk layanan printer, atau null kalau berhasil/sudah aktif.
     */
    fun enableSunmiNow(ctx: Context): String? {
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        val stored = prefs(ctx).getStringSet("sunmi_pkgs", emptySet()) ?: emptySet()
        var printerError: String? = null
        val printers = prefs(ctx).getStringSet("printer_pkgs", emptySet()) ?: emptySet()
        for (pkg in (printers + stored + sunmiServices).distinct()) {
            if (isInstalledHere(ctx, pkg)) continue
            try {
                dpm.enableSystemApp(admin, pkg)
                Log.i(TAG, "layanan Sunmi diaktifkan: $pkg -> ${isInstalledHere(ctx, pkg)}")
            } catch (t: Throwable) {
                Log.w(TAG, "gagal mengaktifkan $pkg: ${t.message}")
                if (pkg.startsWith("woyou") && printerError == null) printerError = t.message ?: t.javaClass.simpleName
            }
        }
        return printerError
    }

    /** Mengaktifkan layanan Google & Sunmi (printer, suara) di akun kedua. */
    fun enableSystemServices(ctx: Context) {
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        for (pkg in requiredSystemApps) {
            if (!isInstalledHere(ctx, pkg)) safe("enable $pkg") { dpm.enableSystemApp(admin, pkg) }
        }
        enableSunmiNow(ctx)
        for (app in allPackages(ctx)) {
            val sys = app.flags and ApplicationInfo.FLAG_SYSTEM != 0
            if (sys && sunmiPrefixes.any { app.packageName.startsWith(it) } && !isInstalledHere(ctx, app.packageName)) {
                safe("enable ${app.packageName}") { dpm.enableSystemApp(admin, app.packageName) }
            }
        }
    }

    // ---------------- helper ----------------

    @Suppress("DEPRECATION")
    private fun allPackages(ctx: Context): List<ApplicationInfo> =
        runCatching {
            ctx.packageManager.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }.getOrDefault(emptyList())

    private fun merchantsHere(ctx: Context): List<String> = knownPkgs(ctx).filter { isInstalledHere(ctx, it) }

    fun isInstalledHere(ctx: Context, pkg: String): Boolean = try {
        val info = ctx.packageManager.getApplicationInfo(pkg, 0)
        info.flags and ApplicationInfo.FLAG_INSTALLED != 0
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private inline fun safe(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.w(TAG, "gagal: $what: ${t.message}")
        }
    }
}
