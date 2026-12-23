package id.alamin.dualmerchant

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import id.alamin.dualmerchant.Ui.dp

/**
 * Layar di AKUN KEDUA yang memandu penggandaan langkah demi langkah dan tetap terbuka
 * selama proses, supaya konfirmasi "Instal" Android selalu bisa muncul.
 */
class CloneActivity : Activity() {

    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var action: android.widget.Button
    private var queueStarted = false
    private var askedPermission = false
    private var clipChecked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(Ui.BG); isFillViewport = true }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(32), dp(16), dp(24))
        }
        root.addView(Ui.text(this, "AKUN KEDUA", 12f, Ui.MUTED, bold = true))
        root.addView(Ui.text(this, "Menggandakan aplikasi", 26f, Ui.INK, bold = true).apply { setPadding(0, dp(2), 0, dp(16)) })
        val card = Ui.card(this)
        title = Ui.text(this, "", 17f, Ui.INK, bold = true)
        body = Ui.text(this, "", 14f, Ui.MUTED).apply { setPadding(0, dp(6), 0, dp(12)) }
        action = Ui.button(this, "", Ui.Kind.PRIMARY) {}
        card.addView(title); card.addView(body); card.addView(action)
        root.addView(card)
        scroll.addView(root)
        setContentView(scroll)

        Installer.listener = object : Installer.Listener {
            override fun onConfirm(confirm: Intent) = runOnUiThread {
                runCatching { startActivity(confirm) }
            }
            override fun onProgress() = runOnUiThread { update() }
            override fun onFinished() = runOnUiThread { update() }
        }
    }

    override fun onResume() {
        super.onResume()
        // Cadangan kalau layar tidak pernah mendapat fokus (clipboard tidak bisa dibaca)
        window.decorView.postDelayed({ if (!clipChecked && !hasWindowFocus()) { clipChecked = true; update() } }, 3000)
        update()
    }

    /** Clipboard hanya boleh dibaca saat layar fokus (Android 10+). */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !clipChecked) readClip(0)
    }

    /** Baca data dari akun utama; data bisa datang beberapa detik setelah layar ini terbuka. */
    private fun readClip(attempt: Int) {
        if (clipChecked) return
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        val text = runCatching { cm?.primaryClip?.getItemAt(0)?.text }.getOrNull()
        val got = ProfileSetup.rememberFromPayload(this, text)
        if (got || attempt >= 8 || !hasWindowFocus()) {
            clipChecked = true
            update()
        } else {
            window.decorView.postDelayed({ readClip(attempt + 1) }, 1000)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Installer.listener = null
    }

    private fun update() {
        if (!clipChecked) {
            title.text = "Menyiapkan…"
            body.text = "Membaca daftar aplikasi dari akun utama."
            action.visibility = View.GONE
            return
        }
        val pending = ProfileSetup.pendingClones(this)
        val done = ProfileSetup.clonedCount(this)
        if (pending.isEmpty()) {
            title.text = "Selesai"
            body.text = "$done aplikasi sudah ada di akun kedua. Kembali ke Dual Merchant…"
            action.visibility = View.GONE
            if (queueStarted) {
                Toast.makeText(this, "Berhasil digandakan ke akun kedua", Toast.LENGTH_SHORT).show()
                window.decorView.postDelayed({ finish() }, 1200)
            } else {
                finish() // tidak ada yang perlu digandakan (mis. hanya menyiapkan printer)
            }
            return
        }
        action.visibility = View.VISIBLE
        if (!packageManager.canRequestPackageInstalls()) {
            title.text = "Langkah 1 dari 2"
            body.text = "Aktifkan \"Izinkan dari sumber ini\" untuk Dual Merchant, lalu tekan Kembali."
            action.text = "Buka izin"
            action.setOnClickListener { openPermission() }
            if (!askedPermission) { askedPermission = true; openPermission() }
            return
        }
        title.text = "Langkah 2 dari 2"
        body.text = "Ketuk Instal untuk tiap aplikasi yang muncul (${pending.size} lagi)."
        action.text = "Lanjutkan"
        action.setOnClickListener { queueStarted = false; startQueue() }
        // Mulai otomatis sekali; kalau pengguna membatalkan, tunggu sampai ia ketuk Lanjutkan
        if (!queueStarted) startQueue()
    }

    private fun startQueue() {
        if (queueStarted && Installer.isBusy(this)) return
        queueStarted = true
        ProfileSetup.cloneAll(this)
    }

    private fun openPermission() {
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)) }
        }
    }
}
