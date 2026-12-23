package id.alamin.dualmerchant

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.CrossProfileApps
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import id.alamin.dualmerchant.Ui.dp

class MainActivity : Activity() {

    private lateinit var root: LinearLayout
    private val handler = Handler(Looper.getMainLooper())

    private val prefs by lazy { getSharedPreferences("dm", Context.MODE_PRIVATE) }
    private val um by lazy { getSystemService(Context.USER_SERVICE) as UserManager }
    private val dpm by lazy { getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager }
    private val la by lazy { getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ProfileSetup.isProfileOwner(this)) {
            runInProfile(intent)
            return
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR

        val scroll = ScrollView(this).apply { setBackgroundColor(Ui.BG); isFillViewport = true }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        scroll.addView(root)
        setContentView(scroll)

        Notifier.ensureChannels(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
        }
        Watchdog.schedule(this)
        PrinterSwitchService.start(this)
        runCatching { rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuListener) }
        handleIntent(intent)
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (ProfileSetup.isProfileOwner(this)) {
            runInProfile(intent)
            return
        }
        handleIntent(intent)
    }

    private val shizukuListener = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { _, _ ->
        handler.post { PrinterSwitchService.start(this); render() }
    }

    override fun onDestroy() {
        runCatching { rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuListener) }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) {
            runCatching { Watchdog.check(this) }
            render()
        }
    }

    private fun handleIntent(i: Intent?) {
        if (i?.action == Const.ACTION_UNPAUSE) unpause()
    }

    // ================= DI AKUN KEDUA =================

    /**
     * Dijalankan saat akun utama membuka Dual Merchant di akun kedua. Kode perintah dibawa
     * lewat "sourceBounds" (satu-satunya data yang boleh dibawa jalur resmi LauncherApps).
     */
    private fun runInProfile(i: Intent?) {
        val cmd = i?.sourceBounds?.left ?: CMD_SETUP
        Log.i(TAG, "akun kedua menerima perintah $cmd")
        ProfileSetup.rememberFromProvisioning(this, i)
        ProfileSetup.initialize(this)
        when (cmd) {
            CMD_TEST_SOUND -> Notifier.test(this, "Akun kedua")
            CMD_PING -> Unit
            CMD_REMOVE -> ProfileSetup.removeProfile(this)
            CMD_PRINT_TEST -> startActivity(Intent(this, LogActivity::class.java).putExtra(LogActivity.EXTRA_WHO, "akun kedua"))
            // Layar pemandu: membaca lokasi APK terbaru, lalu memandu Instal (tutup sendiri kalau tak ada)
            else -> startActivity(Intent(this, CloneActivity::class.java))
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    // ================= DI AKUN UTAMA =================

    private fun profile(): UserHandle? = Profiles.find(this)

    private var profileBroken = false

    /** Kirim perintah ke akun kedua dengan membuka Dual Merchant di sana. */
    private fun profileCommand(cmd: Int): Boolean {
        val h = profile() ?: return false
        val target = ComponentName(this, MainActivity::class.java)
        val bounds = Rect(cmd, 0, cmd + 1, 1)
        val viaLauncher = runCatching { la.startMainActivity(target, h, bounds, null); true }
            .onFailure { Log.w(TAG, "LauncherApps gagal: ${it.message}") }
            .getOrDefault(false)
        if (viaLauncher) return true
        // Cadangan: CrossProfileApps (tanpa kode perintah → akun kedua menjalankan setup)
        val cpa = getSystemService(CrossProfileApps::class.java) ?: return false
        return runCatching {
            if (h in cpa.targetUserProfiles) { cpa.startMainActivity(target, h); true } else false
        }.onFailure { Log.w(TAG, "CrossProfileApps gagal: ${it.message}") }.getOrDefault(false)
    }

    /**
     * Kirim lokasi APK terbaru ke akun kedua lewat clipboard (satu-satunya data yang dibagi
     * Android antar akun), lalu buka layar pemandu di akun kedua. Clipboard dipulihkan setelahnya.
     */
    private fun setupWithPaths(): Boolean {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        val previous = runCatching { cm?.primaryClip }.getOrNull()
        val payload = ProfileSetup.buildPathPayload(this)
        val clip = android.content.ClipData.newPlainText("Dual Merchant", payload)
        // Data internal: sembunyikan isinya dari gelembung pratinjau clipboard Android 13+
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        runCatching { cm?.setPrimaryClip(clip) }
        val ok = profileCommand(CMD_SETUP)
        // Kirim ulang setelah akun kedua siap (akun kedua lama baru membuka izin clipboard saat dibuka)
        for (d in listOf(2000L, 4500L)) handler.postDelayed({ runCatching { cm?.setPrimaryClip(clip) } }, d)
        handler.postDelayed({
            runCatching {
                val now = cm?.primaryClip?.getItemAt(0)?.text?.toString()
                if (now == payload) {
                    if (previous != null) cm?.setPrimaryClip(previous) else cm?.clearPrimaryClip()
                }
            }
        }, 15000)
        return ok
    }

    /** Gandakan semua aplikasi yang belum ada di akun kedua. */
    private fun cloneAll() {
        if (!setupWithPaths()) {
            profileBroken = true
            toast("Akun kedua lama tidak bisa dijangkau. Ketuk Hapus akun kedua, lalu Buat akun kedua.")
            render()
            return
        }
        val started = SystemClock.elapsedRealtime()
        prefs.edit().putLong("clone_started", started).apply()
        for (d in listOf(4000L, 10000L, 20000L, 40000L)) handler.postDelayed({ render() }, d)
        // Kalau setelah 60 detik tetap tidak ada yang tergandakan dan tidak ada layar Instal, akun kedua lama
        handler.postDelayed({
            val h = profile() ?: return@postDelayed
            val merchants = Merchants.installedInParent(this)
            if (merchants.isNotEmpty() && merchants.none { it.pkg in clonedPackages(h) }) profileBroken = true
            render()
        }, 60000)
    }

    /** true kalau Dual Merchant ada di akun kedua (akun kedua dibuat oleh aplikasi ini). */
    private fun ownsProfile(h: UserHandle): Boolean {
        val cpa = getSystemService(CrossProfileApps::class.java)
        if (cpa != null && runCatching { h in cpa.targetUserProfiles }.getOrDefault(false)) return true
        return runCatching { la.getActivityList(packageName, h).isNotEmpty() }.getOrDefault(true)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PROVISION) {
            if (resultCode == RESULT_OK) {
                toast("Akun kedua dibuat. Ketuk Instal untuk tiap aplikasi yang muncul.")
                profileBroken = false
                handler.postDelayed({ cloneAll() }, 3000)
            }
            handler.postDelayed({ render() }, 1500)
        }
    }

    private fun startProvisioning() {
        val action = DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE
        val i = Intent(action)
            .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, AdminReceiver.component(this))
            .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, ProfileSetup.buildAdminExtras(this))
        @Suppress("DEPRECATION")
        i.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED, true)
        val allowed = runCatching { dpm.isProvisioningAllowed(action) }.getOrDefault(false)
        if (!allowed || i.resolveActivity(packageManager) == null) {
            toast("Firmware perangkat ini tidak mengizinkan akun kedua (Work Profile).")
            render()
            return
        }
        try {
            startActivityForResult(i, REQ_PROVISION)
        } catch (e: Exception) {
            toast("Gagal memulai: ${e.message}")
        }
    }

    private fun unpause() {
        val h = profile() ?: return
        try {
            um.requestQuietModeEnabled(false, h)
        } catch (e: SecurityException) {
            // Tanpa izin khusus: membuka aplikasi di akun kedua memunculkan dialog "Nyalakan aplikasi kerja?"
            profileCommand(CMD_PING)
        }
        handler.postDelayed({ Watchdog.check(this); render() }, 1500)
    }

    /** Buka aplikasi merchant versi akun kedua. */
    private fun openInProfile(pkg: String) {
        val h = profile() ?: return
        val act = runCatching { la.getActivityList(pkg, h).firstOrNull() }.getOrNull()
        if (act == null) { toast("Aplikasi belum ada di akun kedua"); return }
        runCatching { la.startMainActivity(act.componentName, h, null, null) }
            .onFailure { toast("Gagal membuka: ${it.message}") }
    }

    /** Buka "Info aplikasi" versi akun kedua (untuk baterai). */
    private fun appDetailsInProfile(pkg: String) {
        val h = profile() ?: return
        val act = runCatching { la.getActivityList(pkg, h).firstOrNull() }.getOrNull() ?: return
        toast("Akun kedua: pilih Baterai → Tanpa batasan")
        runCatching { la.startAppDetailsActivity(act.componentName, h, null, null) }
    }

    // ---------------- data ----------------

    private fun clonedPackages(h: UserHandle): Set<String> =
        runCatching { la.getActivityList(null, h).map { it.componentName.packageName }.toSet() }
            .getOrDefault(emptySet())

    private fun volumeOk(): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getStreamVolume(AudioManager.STREAM_NOTIFICATION) > 0 &&
            am.getStreamVolume(AudioManager.STREAM_RING) > 0
    }

    private fun fixVolume() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        for (s in listOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_RING)) {
            runCatching {
                val max = am.getStreamMaxVolume(s)
                if (am.getStreamVolume(s) < max * 0.6) am.setStreamVolume(s, (max * 0.8).toInt().coerceAtLeast(1), 0)
            }
        }
    }

    // ---------------- tampilan ----------------

    private fun render() {
        if (!::root.isInitialized) return
        root.removeAllViews()

        root.addView(Ui.text(this, "${Build.MANUFACTURER} ${Build.MODEL}".uppercase(), 12f, Ui.MUTED, bold = true))
        root.addView(Ui.text(this, "Dual Merchant", 28f, Ui.INK, bold = true).apply {
            setPadding(0, dp(2), 0, dp(16))
        })

        val h = profile()
        val paused = h != null && Profiles.isPaused(this, h)
        val merchants = Merchants.installedInParent(this)
        val cloned = if (h != null && !paused) clonedPackages(h) else emptySet()
        val foreign = h != null && !paused && !ownsProfile(h)

        if (foreign) {
            renderReplaceCard(
                "Akun kedua lama perlu diganti",
                "Ada akun kedua dari aplikasi dual app sebelumnya. Ketuk Hapus akun kedua (di Pengaturan: tab Kerja → Hapus profil kerja), " +
                    "lalu kembali ke sini dan ketuk Buat akun kedua."
            )
        } else {
            renderStatusCard(h, paused, merchants, cloned)
            if (h != null && !paused && profileBroken && merchants.none { it.pkg in cloned }) {
                renderReplaceCard(
                    "Akun kedua perlu dibuat ulang",
                    "Akun kedua ini dibuat versi lama sehingga tidak bisa menggandakan. Ketuk Hapus akun kedua, " +
                        "lalu ketuk Buat akun kedua."
                )
            }
        }
        if (h != null && !paused && !foreign) {
            renderApps(merchants, cloned)
            renderChecklist(merchants, cloned)
            renderSoundTest()
            renderPrinterSwitch()
            renderPrinterTest()
            root.addView(Ui.button(this, "Hapus akun kedua", Ui.Kind.OUTLINE) { confirmRemove() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
        }

        root.addView(Ui.text(
            this,
            "v${versionName()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            12f, Ui.MUTED
        ).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
    }

    private fun renderReplaceCard(title: String, body: String) {
        val c = Ui.card(this, Ui.AMBER_BG)
        c.addView(Ui.text(this, title, 17f, Ui.AMBER_TEXT, bold = true))
        c.addView(Ui.text(this, body, 14f, Ui.AMBER_TEXT).apply { setPadding(0, dp(6), 0, dp(12)) })
        c.addView(Ui.button(this, "Hapus akun kedua", Ui.Kind.PRIMARY) { confirmRemove() })
        root.addView(c)
    }

    /** Tombol pintas hapus akun kedua, dengan konfirmasi. */
    private fun confirmRemove() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Hapus akun kedua?")
            .setMessage("Grab, GoFood & Shopee versi akun kedua ikut terhapus (perlu login ulang nanti). Aplikasi di akun utama tidak terpengaruh.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ -> removeProfile() }
            .show()
    }

    private fun removeProfile() {
        val h = profile() ?: return
        // Akun kedua milik Dual Merchant: minta ia menghapus dirinya sendiri
        if (ownsProfile(h) && profileCommand(CMD_REMOVE)) {
            toast("Menghapus akun kedua…")
            for (d in listOf(3000L, 6000L)) handler.postDelayed({ profileBroken = false; render() }, d)
            // Kalau Android menolak, lanjutkan lewat Pengaturan
            handler.postDelayed({ if (profile() != null) replaceProfile() else render() }, 9000)
            return
        }
        // Tidak terjangkau (milik aplikasi lain / versi lama): buka Pengaturan
        replaceProfile()
    }

    /** Android 13/14 tidak mengizinkan aplikasi menimpa akun kedua: dihapus sekali lewat Pengaturan. */
    private fun replaceProfile() {
        toast("Pilih tab Kerja → Hapus profil kerja → Hapus. Lalu kembali ke Dual Merchant.")
        runCatching { startActivity(Intent(Settings.ACTION_SYNC_SETTINGS)) }
            .onFailure { runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    private fun renderStatusCard(
        h: UserHandle?, paused: Boolean, merchants: List<Merchants.App>, cloned: Set<String>
    ) {
        val bg = when {
            h == null -> Ui.INK
            paused -> Ui.RED
            else -> Ui.GREEN
        }
        val c = Ui.card(this, bg)
        when {
            h == null -> {
                val allowed = runCatching {
                    dpm.isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)
                }.getOrDefault(false)
                c.addView(Ui.text(this, "Akun kedua belum dibuat", 17f, Ui.WHITE, bold = true))
                if (allowed) {
                    c.addView(Ui.text(this, "Sekali setup: Android membuat akun kedua, lalu ketuk Instal untuk Grab, GoFood & Shopee.", 14f, Ui.WHITE)
                        .apply { setPadding(0, dp(6), 0, dp(12)) })
                    c.addView(Ui.button(this, "Buat akun kedua", Ui.Kind.WHITE_ON_DARK) { startProvisioning() })
                } else {
                    c.addView(Ui.text(this, "Firmware perangkat ini tidak mengizinkan Work Profile, jadi dual app tidak bisa dibuat di sini.", 14f, Ui.WHITE)
                        .apply { setPadding(0, dp(6), 0, 0) })
                }
            }
            paused -> {
                c.addView(Ui.text(this, "Akun kedua mati", 17f, Ui.WHITE, bold = true))
                c.addView(Ui.text(this, "Pesanan di akun kedua tidak akan bunyi.", 14f, Ui.WHITE)
                    .apply { setPadding(0, dp(6), 0, dp(12)) })
                c.addView(Ui.button(this, "Nyalakan", Ui.Kind.WHITE_ON_DARK) { unpause() })
            }
            else -> {
                val n = merchants.count { it.pkg in cloned }
                c.addView(Ui.text(this, "✓  Akun kedua aktif", 17f, Ui.WHITE, bold = true))
                c.addView(Ui.text(this, "$n aplikasi siap menerima pesanan di 2 akun.", 14f, Ui.WHITE)
                    .apply { setPadding(0, dp(6), 0, 0) })
            }
        }
        root.addView(c)
    }

    private fun renderApps(merchants: List<Merchants.App>, cloned: Set<String>) {
        val c = Ui.card(this)
        c.addView(Ui.text(this, "Aplikasi", 15f, Ui.INK, bold = true))
        if (merchants.isEmpty()) {
            c.addView(Ui.text(this, "Belum ada GrabMerchant, GoFood Merchant, atau Shopee Partner. Instal dulu dari Play Store, lalu buka lagi aplikasi ini.", 13f, Ui.MUTED)
                .apply { setPadding(0, dp(8), 0, 0) })
            root.addView(c)
            return
        }
        merchants.forEachIndexed { idx, app ->
            if (idx > 0) c.addView(Ui.divider(this))
            val isCloned = app.pkg in cloned
            val row = Ui.row(this).apply { setPadding(0, dp(12), 0, dp(12)) }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = Ui.weight1() }
            info.addView(Ui.text(this, app.label, 15f, Ui.INK, bold = true))
            val chips = Ui.row(this).apply { setPadding(0, dp(6), 0, 0) }
            chips.addView(Ui.chip(this, "Utama ✓", true))
            chips.addView(Ui.chip(this, if (isCloned) "Kedua ✓" else "Kedua belum", isCloned))
            info.addView(chips)
            if (isCloned) {
                // Pintas ke layar utama: ikon "Nama 2" yang langsung membuka versi akun kedua
                info.addView(Ui.text(this, "＋ Ikon di layar utama", 13f, Ui.GREEN_TEXT, bold = true).apply {
                    setPadding(0, dp(10), dp(8), dp(4))
                    minHeight = dp(44)
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    contentDescription = "Buat ikon ${app.label} 2 di layar utama"
                    setOnClickListener {
                        if (ShortcutActivity.pin(this@MainActivity, app.pkg, app.label)) toast("Pilih Tambahkan / Add untuk memasang ikon ${app.label} 2")
                    }
                })
            }
            row.addView(info)
            row.addView(
                if (isCloned) Ui.button(this, "Buka", Ui.Kind.OUTLINE) { ShortcutActivity.open(this, app.pkg) }
                else Ui.button(this, "Gandakan", Ui.Kind.PRIMARY) { cloneAll() }
            )
            c.addView(row)
        }
        c.addView(Ui.text(this, "Aplikasi asli dari Play Store, tanpa modifikasi. Update di akun utama otomatis ikut ke akun kedua.", 12f, Ui.MUTED)
            .apply { setPadding(0, dp(4), 0, 0) })
        root.addView(c)
    }

    /** waiting != null: belum bisa dicek (mis. aplikasi belum digandakan), tampil netral tanpa tombol. */
    private data class Item(
        val title: String,
        val desc: String,
        val ok: Boolean,
        val waiting: String? = null,
        val fix: (() -> Unit)?
    )

    private fun renderChecklist(merchants: List<Merchants.App>, cloned: Set<String>) {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val clonedMerchants = merchants.filter { it.pkg in cloned }.map { it.pkg }
        val nothingCloned = clonedMerchants.isEmpty()

        val parentBatteryBad = merchants.firstOrNull { !power.isIgnoringBatteryOptimizations(it.pkg) }
        val doneProfileBattery = prefs.getStringSet("battery_profile", emptySet()) ?: emptySet()
        val profileBatteryBad = clonedMerchants.firstOrNull { it !in doneProfileBattery }
        val batteryOk = parentBatteryBad == null && profileBatteryBad == null

        val soundOk = prefs.getBoolean("sound_sync", false)
        val volOk = volumeOk()

        val items = listOf(
            if (nothingCloned) {
                Item("Izin notifikasi", "Otomatis diberikan begitu aplikasi digandakan", false, waiting = "Gandakan dulu", fix = null)
            } else {
                // Akun kedua memakai kebijakan "izin otomatis diberikan" sejak dibuat
                Item("Izin notifikasi", "Grab, GoFood, Shopee di akun kedua · otomatis", true, fix = null)
            },
            Item("Tanpa optimasi baterai", "Agar tidak dimatikan saat layar mati · ketuk sekali per aplikasi", batteryOk) {
                when {
                    parentBatteryBad != null -> {
                        toast("Akun utama: pilih Baterai → Tanpa batasan")
                        runCatching {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${parentBatteryBad.pkg}")))
                        }
                    }
                    profileBatteryBad != null -> {
                        prefs.edit().putStringSet("battery_profile", doneProfileBattery + profileBatteryBad).apply()
                        appDetailsInProfile(profileBatteryBad)
                    }
                }
            },
            Item("Suara sama dengan akun utama", "Aktifkan \"Gunakan suara profil pribadi\" · ketuk sekali", soundOk) {
                prefs.edit().putBoolean("sound_sync", true).apply()
                toast("Cari \"Suara profil kerja\" lalu aktifkan \"Gunakan suara profil pribadi\"")
                runCatching { startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) }
            },
            Item("Volume notifikasi tidak bisu", "Notifikasi & dering · otomatis", volOk) {
                fixVolume(); render()
            },
            run {
                val h = profile()
                val stoppedMain = Health.stoppedHere(this, merchants.map { it.pkg })
                val stoppedProfile = if (h != null) Health.stoppedInProfile(this, h, clonedMerchants) else emptyList()
                val names = (stoppedMain.map { p -> merchants.first { it.pkg == p }.label + " (utama)" } +
                    stoppedProfile.map { p -> merchants.first { it.pkg == p }.label + " (kedua)" })
                Item(
                    "Aplikasi merchant berjalan",
                    if (names.isEmpty()) "Tidak ada yang dihentikan paksa · dicek tiap 15 menit"
                    else "Berhenti: ${names.joinToString(", ")} · buka & pastikan sudah login",
                    names.isEmpty()
                ) {
                    when {
                        stoppedProfile.isNotEmpty() -> ShortcutActivity.open(this, stoppedProfile.first())
                        stoppedMain.isNotEmpty() -> packageManager.getLaunchIntentForPackage(stoppedMain.first())?.let { startActivity(it) }
                    }
                }
            },
            Item("Penjaga otomatis", "Cek tiap 15 menit & setelah restart; ada notifikasi kalau akun kedua mati atau aplikasi berhenti", true, fix = null)
        )

        val counted = items.filter { it.waiting == null }
        val done = counted.count { it.ok }
        val head = Ui.card(this)
        val headRow = Ui.row(this)
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = Ui.weight1() }
        left.addView(Ui.text(this, "Izin & suara: $done dari ${counted.size} beres", 15f, Ui.INK, bold = true))
        left.addView(Ui.text(this, "Agar pesanan selalu bunyi & tidak crash", 12f, Ui.MUTED))
        headRow.addView(left)
        headRow.addView(Ui.button(this, "Perbaiki semua", Ui.Kind.PRIMARY) { fixAll() })
        head.addView(headRow)
        root.addView(head)

        val c = Ui.card(this)
        items.forEachIndexed { idx, item ->
            if (idx > 0) c.addView(Ui.divider(this))
            val row = Ui.row(this).apply { setPadding(0, dp(10), 0, dp(10)) }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = Ui.weight1() }
            info.addView(Ui.text(this, item.title, 14f, Ui.INK, bold = true))
            info.addView(Ui.text(this, item.desc, 12f, Ui.MUTED))
            row.addView(info)
            val fix = item.fix
            if (item.waiting != null) {
                row.addView(Ui.text(this, item.waiting, 12f, Ui.MUTED, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
            } else if (item.ok || fix == null) {
                row.addView(Ui.text(this, "✓ OK", 13f, Ui.GREEN_TEXT, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
            } else {
                row.addView(Ui.button(this, "Atur", Ui.Kind.AMBER) { fix() })
            }
            c.addView(row)
        }
        root.addView(c)
    }

    private fun fixAll() {
        fixVolume()
        val h = profile()
        val merchants = Merchants.installedInParent(this)
        if (h != null && merchants.any { it.pkg !in clonedPackages(h) }) cloneAll() else setupWithPaths()
        toast("Yang otomatis sudah diperbaiki. Sisanya ditandai \"Atur\".")
        handler.postDelayed({ render() }, 3000)
    }

    private fun renderSoundTest() {
        val c = Ui.card(this)
        c.addView(Ui.text(this, "Tes bunyi pesanan", 15f, Ui.INK, bold = true))
        c.addView(Ui.text(this, "Kirim notifikasi uji. Kalau salah satu tidak bunyi, ketuk Perbaiki semua.", 13f, Ui.MUTED)
            .apply { setPadding(0, dp(4), 0, dp(12)) })
        val r = Ui.row(this)
        r.addView(Ui.button(this, "Akun utama", Ui.Kind.OUTLINE) { Notifier.test(this, "Akun utama") }
            .apply { layoutParams = Ui.weight1().apply { marginEnd = dp(8) } })
        r.addView(Ui.button(this, "Akun kedua", Ui.Kind.OUTLINE) {
            if (!profileCommand(CMD_TEST_SOUND)) toast("Akun kedua belum siap")
        }.apply { layoutParams = Ui.weight1() })
        c.addView(r)
        root.addView(c)
    }

    /**
     * Printer bersama: printer bawaan hanya bisa dipakai satu akun pada satu waktu. Dual Merchant
     * memindahkannya otomatis ke akun yang sedang mencetak (perlu Shizuku).
     */
    private fun renderPrinterSwitch() {
        val st = Shell.state(this)
        val on = PrinterSwitch.isEnabled(this)
        val c = Ui.card(this, if (st == Shell.State.READY && on) Ui.WHITE else Ui.AMBER_BG)
        c.addView(Ui.text(this, "Printer untuk 2 akun", 15f, Ui.INK, bold = true))
        val full = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) }
        fun note(s: String) = c.addView(Ui.text(this, s, 13f, Ui.MUTED).apply { setPadding(0, dp(4), 0, dp(4)) })
        when (st) {
            Shell.State.NOT_INSTALLED -> {
                note("Printer bawaan Sunmi hanya bisa dipakai satu akun sekaligus. Supaya struk kedua akun keluar, " +
                    "Dual Merchant memindahkan printer otomatis memakai aplikasi Shizuku (gratis, tanpa root).")
                c.addView(Ui.button(this, "1. Pasang Shizuku dari Play Store", Ui.Kind.PRIMARY) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${Shell.SHIZUKU_PKG}"))) }
                        .onFailure {
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${Shell.SHIZUKU_PKG}"))) }
                        }
                }.apply { layoutParams = full })
            }
            Shell.State.NOT_RUNNING -> {
                note("Shizuku belum berjalan. Buka Shizuku → Mulai lewat \"Wireless debugging\" (sambung Wi-Fi dulu). " +
                    "Perlu diulang setiap Sunmi dinyalakan ulang.")
                c.addView(Ui.button(this, "Buka Shizuku", Ui.Kind.PRIMARY) {
                    packageManager.getLaunchIntentForPackage(Shell.SHIZUKU_PKG)?.let { startActivity(it) }
                }.apply { layoutParams = full })
            }
            Shell.State.NO_PERMISSION -> {
                note("Shizuku berjalan. Izinkan Dual Merchant memakainya.")
                c.addView(Ui.button(this, "Izinkan Dual Merchant", Ui.Kind.PRIMARY) { Shell.requestPermission() }
                    .apply { layoutParams = full })
            }
            Shell.State.READY -> {
                val owner = PrinterSwitch.owner(this)
                c.addView(Ui.text(
                    this,
                    if (on) "✓ Otomatis: printer pindah ke akun yang mencetak, lalu pulang ke akun utama setelah 2 menit sepi" else "Pindah otomatis dimatikan",
                    13f, if (on) Ui.GREEN_TEXT else Ui.AMBER_TEXT, bold = true
                ).apply { setPadding(0, dp(6), 0, dp(2)) })
                note("Printer sekarang: " + (if (owner < 0) "belum diketahui" else PrinterSwitch.userLabel(owner)) +
                    (PrinterSwitch.lastEvent(this)?.let { "\nTerakhir: $it" } ?: ""))
                val r = Ui.row(this)
                r.addView(Ui.button(this, "Printer → utama", Ui.Kind.OUTLINE) {
                    PrinterSwitchService.command(this, PrinterSwitchService.ACTION_TO_MAIN)
                    handler.postDelayed({ render() }, 2500)
                }.apply { layoutParams = Ui.weight1().apply { marginEnd = dp(8) } })
                r.addView(Ui.button(this, "Printer → kedua", Ui.Kind.OUTLINE) {
                    PrinterSwitchService.command(this, PrinterSwitchService.ACTION_TO_PROFILE)
                    handler.postDelayed({ render() }, 2500)
                }.apply { layoutParams = Ui.weight1() })
                c.addView(r.apply { setPadding(0, dp(8), 0, 0) })
                c.addView(Ui.button(
                    this, if (on) "Matikan pindah otomatis" else "Nyalakan pindah otomatis",
                    if (on) Ui.Kind.OUTLINE else Ui.Kind.PRIMARY
                ) {
                    PrinterSwitch.setEnabled(this, !on)
                    render()
                }.apply { layoutParams = full })
            }
        }
        root.addView(c)
    }

    private fun renderPrinterTest() {
        val c = Ui.card(this)
        c.addView(Ui.text(this, "Tes printer struk", 15f, Ui.INK, bold = true))
        c.addView(Ui.text(this, "Cetak struk uji dari tiap akun. Dual Merchant mencari sendiri cara mencetak yang berfungsi.", 13f, Ui.MUTED)
            .apply { setPadding(0, dp(4), 0, dp(4)) })
        c.addView(Ui.text(this, "Cara di akun utama: " + (Printer.lastMethod(this) ?: "belum dites"), 12f, Ui.GREEN_TEXT, bold = true)
            .apply { setPadding(0, 0, 0, dp(2)) })
        val printerPkgs = ProfileSetup.findPrinterPackages(this)
        c.addView(Ui.text(this, "Paket printer terdeteksi: " + (if (printerPkgs.isEmpty()) "tidak ada" else printerPkgs.joinToString(", ")), 11f, Ui.MUTED)
            .apply { setPadding(0, 0, 0, dp(12)) })
        val r = Ui.row(this)
        r.addView(Ui.button(this, "Cetak: utama", Ui.Kind.OUTLINE) {
            if (Printer.needsBluetoothPermission(this)) requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN), 10)
            startActivity(Intent(this, LogActivity::class.java).putExtra(LogActivity.EXTRA_WHO, "akun utama"))
        }
            .apply { layoutParams = Ui.weight1().apply { marginEnd = dp(8) } })
        r.addView(Ui.button(this, "Cetak: kedua", Ui.Kind.OUTLINE) {
            // Kirim dulu nama layanan printer Sunmi yang ada di perangkat ini, lalu cetak dari akun kedua
            if (!setupWithPaths()) { toast("Akun kedua belum siap"); return@button }
            toast("Menyiapkan printer di akun kedua…")
            handler.postDelayed({ if (!profileCommand(CMD_PRINT_TEST)) toast("Akun kedua belum siap") }, 7000)
        }.apply { layoutParams = Ui.weight1() })
        c.addView(r)
        root.addView(c)
    }

    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" }.getOrDefault("?")

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        private const val TAG = "DualMerchant"
        private const val REQ_PROVISION = 1

        // Kode perintah ke akun kedua (dibawa lewat sourceBounds.left)
        const val CMD_SETUP = 0
        const val CMD_TEST_SOUND = 2
        const val CMD_PING = 3
        const val CMD_REMOVE = 4
        const val CMD_PRINT_TEST = 5
    }
}
