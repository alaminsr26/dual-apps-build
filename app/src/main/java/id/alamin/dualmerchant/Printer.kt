package id.alamin.dualmerchant

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.sunmi.peripheral.printer.InnerPrinterCallback
import com.sunmi.peripheral.printer.InnerPrinterManager
import com.sunmi.peripheral.printer.InnerResultCallback
import com.sunmi.peripheral.printer.SunmiPrinterService
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Tes printer bawaan Sunmi yang MENCARI SENDIRI cara mencetak yang berfungsi di perangkat ini:
 *  1. Layanan printer lama Sunmi (woyou / AIDL)
 *  2. Layanan printer baru Sunmi (PrinterX)
 *  3. Printer Bluetooth bawaan "InnerPrinter" (ESC/POS, tanpa SDK)
 * Cara yang berhasil diingat dan dicoba lebih dulu berikutnya.
 */
object Printer {
    private const val TAG = "DualMerchant"
    const val SERVICE_ACTION = "woyou.aidlservice.jiuiv5.IWoyouService"
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private val main = Handler(Looper.getMainLooper())

    private enum class Method(val label: String) { AIDL("layanan printer Sunmi"), PRINTERX("PrinterX Sunmi"), BLUETOOTH("Bluetooth InnerPrinter") }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("dm_printer", Context.MODE_PRIVATE)

    /** Cara yang terakhir berhasil di akun ini (untuk ditampilkan). */
    fun lastMethod(ctx: Context): String? = prefs(ctx).getString("method_label", null)

    fun needsBluetoothPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= 31 &&
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED

    fun test(context: Context, who: String, onLine: ((String) -> Unit)? = null) {
        val ctx = context.applicationContext
        toast(ctx, "Printer $who: mencari cara mencetak…")
        Thread {
            if (ProfileSetup.isProfileOwner(ctx)) runCatching { ProfileSetup.enableSunmiNow(ctx) }
            // Aturan 3: tes hanya lewat layanan printer Sunmi (jalur yang dipakai Grab/GoFood/Shopee).
            // Jalur Bluetooth/PrinterX menulis lewat akun lain dan bisa membuat struk tercampur.
            // Printer dipindah dulu ke akun ini oleh Printer bersama (lewat penanda di log).
            Log.i(TAG, PrinterSwitchService.PRINT_MARK + " $who")
            if (!ProfileSetup.isProfileOwner(ctx) && Shell.state(ctx) == Shell.State.READY) {
                runCatching { PrinterSwitch.handover(ctx, 0, "tes printer") }
            } else {
                // Tidak perlu menunggu: struk tes masuk antrean akun ini dan langsung keluar
                // begitu Printer bersama melepas printer dari akun lain.
                onLine?.let { f -> main.post { f("Struk tes keluar begitu printer pindah ke akun ini…") } }
                Thread.sleep(1_000)
            }
            val order = listOf(Method.AIDL)
            val notes = mutableListOf<String>()
            val ok = mutableListOf<Method>()
            for (m in order) {
                val text = receipt(who, m.label)
                val err = runCatching {
                    when (m) {
                        Method.AIDL -> viaAidl(ctx, text)
                        Method.PRINTERX -> viaPrinterX(ctx, text)
                        Method.BLUETOOTH -> viaBluetooth(ctx, text)
                    }
                }.getOrElse { it.message ?: it.javaClass.simpleName }
                if (err == null) {
                    ok += m
                    notes += "✓ ${m.label}"
                    onLine?.let { f -> main.post { f("✓ ${m.label}: berhasil") } }
                    Log.i(TAG, "printer $who berhasil lewat ${m.label}")
                } else {
                    notes += "✗ ${m.label}: $err"
                    onLine?.let { f -> main.post { f("✗ ${m.label}: $err") } }
                    Log.w(TAG, "printer $who lewat ${m.label} gagal: $err")
                }
                Thread.sleep(1500)
            }
            if (ok.isNotEmpty()) {
                prefs(ctx).edit().putString("method", ok.first().name)
                    .putString("method_label", ok.joinToString(" + ") { it.label }).apply()
            }
            result(ctx, "Printer $who:\n" + notes.joinToString("\n"))
            onLine?.let { f -> main.post { f("— selesai —") } }
        }.start()
    }

    private fun receipt(who: String, path: String): String {
        val time = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("id", "ID")).format(Date())
        return "==== TES PRINTER ====\nDual Merchant\nDicetak dari: $who\nJalur: $path\n$time\n=====================\n"
    }

    /** Hasil tes ditampilkan sebagai notifikasi (tidak cepat hilang seperti toast). */
    private fun result(ctx: Context, text: String) {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java) ?: run { toast(ctx, text); return }
        nm.createNotificationChannel(android.app.NotificationChannel("printer_test", "Hasil tes printer", android.app.NotificationManager.IMPORTANCE_HIGH))
        val n = android.app.Notification.Builder(ctx, "printer_test")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(text.lineSequence().first())
            .setContentText(text.lineSequence().drop(1).joinToString("  "))
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(if (ProfileSetup.isProfileOwner(ctx)) 7702 else 7701, n) }
        toast(ctx, text)
    }

    // ---------- 1. Layanan lama (AIDL woyou) ----------
    private fun viaAidl(ctx: Context, text: String): String? {
        val found = runCatching { ctx.packageManager.queryIntentServices(Intent(SERVICE_ACTION), 0).isNotEmpty() }.getOrDefault(false)
        if (!found) {
            return if (ProfileSetup.isProfileOwner(ctx) && ProfileSetup.printerNeedsClone(ctx))
                "layanan printer belum dipasang di akun ini (ketuk Instal saat diminta)"
            else "tidak ada di akun ini"
        }
        val latch = CountDownLatch(1)
        var service: SunmiPrinterService? = null
        val cb = object : InnerPrinterCallback() {
            override fun onConnected(s: SunmiPrinterService) { service = s; latch.countDown() }
            override fun onDisconnected() {}
        }
        val bound = InnerPrinterManager.getInstance().bindService(ctx, cb)
        if (!bound) return "tidak bisa disambungkan"
        try {
            if (!latch.await(6, TimeUnit.SECONDS)) return "tidak merespons"
            val s = service ?: return "tidak merespons"
            val state = runCatching { s.updatePrinterState() }.getOrDefault(-1)
            // Status 1 = normal. Status 0/tidak dikenal: tetap dicoba mencetak (sebagian firmware melapor 0)
            if (state in listOf(2, 3, 4, 5, 6, 7, 505)) return stateText(state)
            val r = object : InnerResultCallback() {
                override fun onRunResult(isSuccess: Boolean) {}
                override fun onReturnString(result: String?) {}
                override fun onRaiseException(code: Int, msg: String?) {}
                override fun onPrintResult(code: Int, msg: String?) {}
            }
            s.printerInit(r)
            s.setAlignment(1, r)
            s.printText(text, r)
            s.lineWrap(3, r)
            return null
        } finally {
            main.postDelayed({ runCatching { InnerPrinterManager.getInstance().unBindService(ctx, cb) } }, 5000)
        }
    }

    // ---------- 2. Layanan baru (PrinterX), dipanggil secara dinamis ----------
    private fun viaPrinterX(ctx: Context, text: String): String? {
        val sdkClass = runCatching { Class.forName("com.sunmi.printerx.PrinterSdk") }.getOrNull()
            ?: return "SDK PrinterX tidak tersedia"
        val sdk = sdkClass.getMethod("getInstance").invoke(null)
        val getPrinter = sdkClass.methods.firstOrNull { it.name == "getPrinter" && it.parameterTypes.size == 2 }
            ?: return "fungsi getPrinter tidak ada"
        val listenerType = getPrinter.parameterTypes[1]
        val latch = CountDownLatch(1)
        var printer: Any? = null
        val listener = Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType)) { proxy, m, args ->
            when (m.name) {
                "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                "equals" -> return@newProxyInstance (proxy === args?.getOrNull(0))
                "toString" -> return@newProxyInstance "DualMerchantPrinterListener"
            }
            if (m.name == "onDefPrinter" && args?.isNotEmpty() == true && args[0] != null) {
                printer = args[0]; latch.countDown()
            }
            if (m.name == "onPrinters" && printer == null) {
                val list = args?.getOrNull(0) as? List<*>
                list?.firstOrNull()?.let { printer = it; latch.countDown() }
            }
            null
        }
        getPrinter.invoke(sdk, ctx, listener)
        if (!latch.await(6, TimeUnit.SECONDS)) {
            return if (ProfileSetup.isProfileOwner(ctx) && ProfileSetup.printerNeedsClone(ctx))
                "layanan PrinterX belum dipasang di akun ini (ketuk Instal saat diminta)"
            else "printer tidak ditemukan"
        }
        val p = printer ?: return "printer tidak ditemukan"
        val line = p.javaClass.methods.firstOrNull { it.name == "lineApi" }?.invoke(p) ?: return "lineApi tidak ada"
        fun style(cls: Class<*>): Any? = runCatching { cls.getMethod("getStyle").invoke(null) }.getOrNull()
        line.javaClass.methods.firstOrNull { it.name == "initLine" && it.parameterTypes.size == 1 }
            ?.let { m -> runCatching { m.invoke(line, style(m.parameterTypes[0])) } }
        val printText = line.javaClass.methods.firstOrNull {
            it.name == "printText" && it.parameterTypes.isNotEmpty() && it.parameterTypes[0] == String::class.java
        } ?: return "printText tidak ada"
        val args = printText.parameterTypes.mapIndexed { i, t -> if (i == 0) text else style(t) }.toTypedArray()
        printText.invoke(line, *args)
        line.javaClass.methods.firstOrNull { it.name == "autoOut" && it.parameterTypes.isEmpty() }?.invoke(line)
        return null
    }

    // ---------- 3. Bluetooth InnerPrinter (ESC/POS) ----------
    @SuppressLint("MissingPermission")
    private fun viaBluetooth(ctx: Context, text: String): String? {
        if (needsBluetoothPermission(ctx)) return "izin Bluetooth belum diberikan"
        val bm = ctx.getSystemService(BluetoothManager::class.java) ?: return "Bluetooth tidak ada"
        val adapter = bm.adapter ?: return "Bluetooth tidak ada"
        if (!adapter.isEnabled) return "Bluetooth mati, nyalakan dulu"
        val dev = adapter.bondedDevices.firstOrNull {
            it.address == "00:11:22:33:44:55" || (it.name ?: "").contains("InnerPrinter", ignoreCase = true)
        } ?: return "perangkat InnerPrinter tidak ditemukan di daftar Bluetooth"
        val sock = dev.createInsecureRfcommSocketToServiceRecord(SPP)
        try {
            runCatching { adapter.cancelDiscovery() } // butuh BLUETOOTH_SCAN; tidak wajib
            sock.connect()
            val out = sock.outputStream
            out.write(byteArrayOf(0x1B, 0x40))            // ESC @  : reset
            out.write(byteArrayOf(0x1B, 0x61, 0x01))      // ESC a 1: rata tengah
            out.write(text.toByteArray(Charsets.UTF_8))
            out.write(byteArrayOf(0x1B, 0x64, 0x03))      // ESC d 3: maju 3 baris
            out.flush()
            Thread.sleep(800)
        } finally {
            runCatching { sock.close() }
        }
        return null
    }

    private fun stateText(state: Int): String = when (state) {
        2 -> "printer sedang disiapkan"
        3 -> "printer tidak merespons"
        4 -> "kertas habis"
        5 -> "printer terlalu panas"
        6 -> "tutup printer terbuka"
        7 -> "pemotong kertas bermasalah"
        505 -> "tidak ada printer"
        else -> "status tidak dikenal ($state)"
    }

    private fun toast(ctx: Context, s: String) = main.post { Toast.makeText(ctx, s, Toast.LENGTH_LONG).show() }
}
