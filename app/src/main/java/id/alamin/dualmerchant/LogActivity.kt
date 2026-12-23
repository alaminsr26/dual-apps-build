package id.alamin.dualmerchant

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import id.alamin.dualmerchant.Ui.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Layar log tes printer: menampilkan hasil tiap jalur printer dan tetap terbuka sampai ditutup. */
class LogActivity : Activity() {
    private lateinit var log: TextView
    private val lines = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val who = intent.getStringExtra(EXTRA_WHO) ?: "akun ini"
        val scroll = ScrollView(this).apply { setBackgroundColor(Ui.BG); isFillViewport = true }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(32), dp(16), dp(24))
        }
        root.addView(Ui.text(this, who.uppercase(), 12f, Ui.MUTED, bold = true))
        root.addView(Ui.text(this, "Log tes printer", 26f, Ui.INK, bold = true).apply { setPadding(0, dp(2), 0, dp(12)) })
        val card = Ui.card(this)
        log = Ui.text(this, "", 14f, Ui.INK).apply { setTextIsSelectable(true) }
        card.addView(log)
        root.addView(card)
        val row = Ui.row(this)
        row.addView(Ui.button(this, "Salin log", Ui.Kind.OUTLINE) { copy() }.apply { layoutParams = Ui.weight1().apply { marginEnd = dp(8) } })
        row.addView(Ui.button(this, "Tutup", Ui.Kind.PRIMARY) { finish() }.apply { layoutParams = Ui.weight1() })
        root.addView(row)
        scroll.addView(root)
        setContentView(scroll)

        val time = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("id", "ID")).format(Date())
        add("Waktu: $time")
        add("Perangkat: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        add("Akun: $who")
        add("Paket printer terdeteksi: " + ProfileSetup.findPrinterPackages(this).ifEmpty { listOf("tidak ada") }.joinToString(", "))
        if (ProfileSetup.isProfileOwner(this)) {
            add("Izin Bluetooth Dual Merchant: " + ProfileSetup.grantPrinterPermissions(this, packageName))
            for (p in Merchants.knownPackages) {
                if (ProfileSetup.isInstalledHere(this, p)) add("Izin Bluetooth $p: " + ProfileSetup.grantPrinterPermissions(this, p))
            }
        }
        add("Menguji printer lewat layanan printer Sunmi, tunggu beberapa detik…")
        Printer.test(this, who) { add(it) }
    }

    private fun add(line: String) {
        lines += line
        log.text = lines.joinToString("\n")
    }

    private fun copy() {
        val cm = getSystemService(ClipboardManager::class.java)
        runCatching { cm?.setPrimaryClip(ClipData.newPlainText("Log printer", lines.joinToString("\n"))) }
        Toast.makeText(this, "Log disalin", Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_WHO = "who"
    }
}
