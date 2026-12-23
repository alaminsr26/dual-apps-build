package id.alamin.dualmerchant

import android.content.Context
import android.content.Intent

/**
 * Mengenali aplikasi merchant lewat package name dan nama aplikasi,
 * jadi tetap jalan walau Grab/Gojek/Shopee ganti nama (mis. GoBiz → GoFood Merchant).
 */
object Merchants {
    data class App(val pkg: String, val label: String)

    /** Nama paket asli di Play Store: GrabMerchant, GoFood Merchant (dulu GoBiz), Shopee Partner. */
    val knownPackages = setOf("com.grab.merchant", "com.gojek.resto", "com.shopeepay.merchant.id")

    // Dibandingkan tanpa spasi, huruf kecil
    private val labelKeywords = listOf(
        "grabmerchant",
        "gofoodmerchant", "gofood", "gobiz",
        "shopeepartner", "shopeefoodpartner", "shopeefood"
    )

    private val packageKeywords = listOf("gobiz", "gofood", "grab.merchant", "shopee.partner", "shopeepartner")

    fun isMerchant(pkg: String, label: String): Boolean {
        if (pkg in knownPackages) return true
        val p = pkg.lowercase()
        if (packageKeywords.any { p.contains(it) }) return true
        val l = label.lowercase().replace(" ", "").replace("-", "")
        return labelKeywords.any { l.contains(it) }
    }

    /** Urutan tampil: Grab, GoFood, Shopee, lainnya. */
    fun order(app: App): Int {
        val s = (app.pkg + app.label).lowercase()
        return when {
            s.contains("grab") -> 0
            s.contains("gofood") || s.contains("gobiz") || s.contains("gojek") -> 1
            s.contains("shopee") -> 2
            else -> 3
        }
    }

    /** Aplikasi merchant yang terpasang di akun utama. */
    fun installedInParent(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { App(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .filter { it.pkg != ctx.packageName && isMerchant(it.pkg, it.label) }
            .distinctBy { it.pkg }
            .sortedWith(compareBy({ order(it) }, { it.label }))
    }
}
