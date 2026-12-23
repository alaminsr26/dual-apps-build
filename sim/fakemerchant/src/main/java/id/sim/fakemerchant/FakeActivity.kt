package id.sim.fakemerchant

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class FakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            text = getString(R.string.app_name) + " (tiruan untuk simulasi)"
            textSize = 22f
            setPadding(48, 96, 48, 48)
        })
    }
}
