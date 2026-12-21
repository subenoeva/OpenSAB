package com.opensab.app.source.garage

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Whether this phone lets the app reach devices on the local network right now. */
fun interface LocalNetworkAccess {
    fun isAllowed(): Boolean
}

/** Android 17 gates LAN traffic behind a runtime permission; earlier versions have no such gate. */
class AndroidLocalNetworkAccess(private val context: Context) : LocalNetworkAccess {

    override fun isAllowed(): Boolean = Build.VERSION.SDK_INT < ANDROID_17 ||
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val ANDROID_17 = 37
    }
}
