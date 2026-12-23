package id.alamin.dualmerchant

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Perintah setara adb (uid "shell") lewat Shizuku, langsung dari Sunmi tanpa PC.
 * Shizuku dijalankan sekali lewat Wireless debugging setiap Sunmi dinyalakan ulang.
 */
object Shell {
    private const val TAG = "DualMerchant"
    const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    const val REQ_PERMISSION = 4711

    enum class State { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, READY }

    fun isInstalled(ctx: Context): Boolean =
        runCatching { ctx.packageManager.getPackageInfo(SHIZUKU_PKG, 0); true }.getOrDefault(false)

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun state(ctx: Context): State = when {
        isRunning() && hasPermission() -> State.READY
        isRunning() -> State.NO_PERMISSION
        isInstalled(ctx) -> State.NOT_RUNNING
        else -> State.NOT_INSTALLED
    }

    fun requestPermission() {
        runCatching { Shizuku.requestPermission(REQ_PERMISSION) }
            .onFailure { Log.w(TAG, "minta izin Shizuku gagal: ${it.message}") }
    }

    /** Shizuku 13 menyembunyikan newProcess; tetap dipakai lewat refleksi (cara umum). */
    private val newProcess by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        ).apply { isAccessible = true }
    }

    /** Mulai proses sebagai uid shell. Pemanggil wajib menutupnya. */
    fun start(vararg cmd: String): Process =
        newProcess.invoke(null, arrayOf(*cmd), null, null) as Process

    /** Jalankan satu perintah shell, kembalikan stdout+stderr. */
    fun run(cmd: String): String {
        if (!isRunning() || !hasPermission()) return "ERR: Shizuku belum siap"
        return try {
            val p = start("sh", "-c", "$cmd 2>&1")
            val out = p.inputStream.bufferedReader().readText()
            val done = runCatching { p.waitFor(); true }.getOrDefault(false)
            if (!done) runCatching { p.destroy() }
            Log.i(TAG, "shell: $cmd → ${out.trim().take(200)}")
            out
        } catch (e: Throwable) {
            Log.w(TAG, "shell gagal: $cmd: ${e.message}")
            "ERR: ${e.message}"
        }
    }
}
