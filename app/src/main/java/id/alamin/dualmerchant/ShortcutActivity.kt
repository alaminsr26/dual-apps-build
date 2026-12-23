package id.alamin.dualmerchant

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Bundle
import android.widget.Toast

/**
 * Dibuka dari ikon pintas di layar utama: langsung membuka aplikasi versi akun kedua.
 * (Ikon pintas harus membuka aplikasi pembuatnya, jadi Dual Merchant menjadi perantara tanpa tampilan.)
 */
class ShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra(EXTRA_PKG)
        if (pkg != null) open(this, pkg)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val EXTRA_PKG = "pkg"

        /** Buka aplikasi versi akun kedua. Kalau akun kedua mati, Android menawarkan menyalakannya. */
        fun open(ctx: Context, pkg: String): Boolean {
            val h = Profiles.find(ctx)
            if (h == null) {
                Toast.makeText(ctx, "Akun kedua belum dibuat", Toast.LENGTH_SHORT).show()
                return false
            }
            val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
            val act = runCatching { la.getActivityList(pkg, h).firstOrNull() }.getOrNull()
            if (act == null) {
                Toast.makeText(ctx, "Aplikasi belum ada di akun kedua. Buka Dual Merchant → Gandakan.", Toast.LENGTH_LONG).show()
                return false
            }
            return runCatching { la.startMainActivity(act.componentName, h, null, null); true }
                .onFailure { Toast.makeText(ctx, "Gagal membuka: ${it.message}", Toast.LENGTH_SHORT).show() }
                .getOrDefault(false)
        }

        /** Pasang ikon pintas "Nama 2" (dengan logo koper) di layar utama. */
        fun pin(ctx: Context, pkg: String, label: String): Boolean {
            val sm = ctx.getSystemService(ShortcutManager::class.java)
            if (sm == null || !sm.isRequestPinShortcutSupported) {
                Toast.makeText(ctx, "Launcher ini tidak mendukung ikon pintas. Buka lewat tab Kerja di daftar aplikasi.", Toast.LENGTH_LONG).show()
                return false
            }
            val h = Profiles.find(ctx) ?: return false
            val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
            val act = runCatching { la.getActivityList(pkg, h).firstOrNull() }.getOrNull() ?: return false
            val drawable = runCatching { act.getBadgedIcon(0) }.getOrNull()
            val icon = drawable?.let {
                val size = 192
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                it.setBounds(0, 0, size, size)
                it.draw(c)
                Icon.createWithBitmap(bmp)
            } ?: Icon.createWithResource(ctx, R.mipmap.ic_launcher)

            val intent = Intent(ctx, ShortcutActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(EXTRA_PKG, pkg)
            val info = ShortcutInfo.Builder(ctx, "dm_$pkg")
                .setShortLabel("$label 2")
                .setLongLabel("$label (akun kedua)")
                .setIcon(icon)
                .setIntent(intent)
                .build()
            return runCatching { sm.requestPinShortcut(info, null) }
                .onFailure { Toast.makeText(ctx, "Gagal membuat ikon: ${it.message}", Toast.LENGTH_SHORT).show() }
                .getOrDefault(false)
        }
    }
}
