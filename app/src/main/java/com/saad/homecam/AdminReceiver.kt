package com.saad.homecam

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

/** While this is active as a device administrator, Android will not let HomeCam be uninstalled. */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence? {
        return "Turning this off lets HomeCam be uninstalled and stops your security camera."
    }
}
