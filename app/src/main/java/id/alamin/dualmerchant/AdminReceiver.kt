package id.alamin.dualmerchant

import android.app.Activity
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle

class AdminReceiver : DeviceAdminReceiver() {
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        ProfileSetup.rememberFromProvisioning(context, intent)
        ProfileSetup.initialize(context)
    }

    companion object {
        fun component(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)
    }
}

/** Android 10+: memberi tahu sistem bahwa yang dibuat adalah Work Profile. */
class ProvisioningModeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = Intent().putExtra(
            DevicePolicyManager.EXTRA_PROVISIONING_MODE,
            DevicePolicyManager.PROVISIONING_MODE_MANAGED_PROFILE
        )
        setResult(RESULT_OK, result)
        finish()
    }
}

/** Android 12+: wajib ada. Setup akun kedua langsung dijalankan di sini. */
class PolicyComplianceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ProfileSetup.rememberFromProvisioning(this, intent)
        ProfileSetup.initialize(this)
        setResult(RESULT_OK)
        finish()
    }
}

class ProvisioningSuccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ProfileSetup.rememberFromProvisioning(this, intent)
        ProfileSetup.initialize(this)
        finish()
    }
}
