package id.sim.fakemerchant

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.util.Log

/** Meniru aplikasi merchant yang memanggil layanan printer Sunmi di akunnya sendiri. */
class PrintTestActivity : Activity() {
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.i("SIM_BIND", "ok user=${Process.myUserHandle().hashCode()} app=$packageName")
            unbindService(this); finish()
        }
        override fun onServiceDisconnected(name: ComponentName?) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = Intent("sim.sunmi.PRINT").setPackage("com.sunmi.printerservice.sim").putExtra("from", packageName)
        val ok = runCatching { bindService(i, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!ok) { Log.i("SIM_BIND", "gagal user=${Process.myUserHandle().hashCode()} app=$packageName"); finish() }
    }
}
