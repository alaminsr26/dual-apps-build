package id.alamin.dualmerchant

object Const {
    /** Intent dari akun utama yang diteruskan Android ke akun kedua. */
    const val ACTION_CMD = "id.alamin.dualmerchant.PROFILE_CMD"
    const val ACTION_UNPAUSE = "id.alamin.dualmerchant.UNPAUSE"

    const val EXTRA_CMD = "cmd"
    const val EXTRA_PKG = "pkg"
    const val EXTRA_PKGS = "pkgs"

    const val CMD_CLONE = "clone"
    const val CMD_OPEN = "open"
    const val CMD_STATUS = "status"
    const val CMD_APP_SETTINGS = "app_settings"
    const val CMD_TEST_SOUND = "test_sound"
    const val CMD_FIX_ALL = "fix_all"
    const val CMD_PING = "ping"

    // Kunci hasil status dari akun kedua
    const val KEY_CLONES = "clones"
    const val KEY_NOTIF_OK = "notif_ok"
    const val KEY_BATTERY_OK = "battery_ok"
    const val KEY_SUNMI_ENABLED = "sunmi_enabled"
    const val KEY_SUNMI_TOTAL = "sunmi_total"
}
