package io.github.shaonialife.cardeck.bt

import android.bluetooth.BluetoothSocketException
import android.os.Build
import java.io.IOException

/** Trace the platform result without copying free-form exception text into exports. */
internal fun describeRfcommFailure(error: IOException): String {
    val code =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && error is BluetoothSocketException) {
            error.errorCode.toString()
        } else {
            "unavailable"
        }
    val detail =
        if (error.message?.contains("socket might closed or timeout", ignoreCase = true) == true) {
            "read_closed_or_timeout"
        } else {
            "unspecified"
        }
    return "exception=${error.javaClass.simpleName} androidCode=$code detail=$detail"
}
