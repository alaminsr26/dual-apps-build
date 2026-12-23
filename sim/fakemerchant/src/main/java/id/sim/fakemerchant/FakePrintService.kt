package id.sim.fakemerchant

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.util.Log

/** Layanan printer tiruan: mencatat siapa (akun mana) yang menyambung untuk "mencetak". */
class FakePrintService : Service() {
    override fun onBind(intent: Intent?): IBinder {
        Log.i("SIM_PRINT", "dicetak user=${Process.myUserHandle().hashCode()} dari=${intent?.getStringExtra("from")}")
        return Binder()
    }
}
