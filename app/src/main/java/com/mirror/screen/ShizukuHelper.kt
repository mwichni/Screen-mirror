package com.mirror.screen

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import rikka.shizuku.Shizuku

object ShizukuHelper {

    fun isAvailable(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun hasPermission(): Boolean {
        if (!isAvailable()) return false
        return if (Shizuku.isPreV11()) {
            false
        } else {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requestPermission() {
        if (isAvailable() && !hasPermission()) {
            Shizuku.requestPermission(1001)
        }
    }

    /**
     * Uruchamia aplikację na wskazanym displayId przez Shizuku (am start --display <id>).
     */
    fun launchAppOnDisplay(context: Context, packageName: String, displayId: Int): Boolean {
        if (!hasPermission()) return false
        return try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
            val component: ComponentName = launchIntent.component ?: return false
            val cmd = arrayOf(
                "am", "start",
                "--display", displayId.toString(),
                "-n", "${component.packageName}/${component.className}",
                "-f", "0x10000000" // FLAG_ACTIVITY_NEW_TASK
            )
            // Wywołanie nowego procesu przez Shizuku (reflection dla pełnej zgodności z API 13+)
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            val process = method.invoke(null, cmd, null, null) as Process
            process.waitFor() == 0
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Wysyła przycisk Wstecz (KEYCODE_BACK = 4) na wskazany ekran przez Shizuku.
     */
    fun sendBackKeyToDisplay(displayId: Int): Boolean {
        if (!hasPermission()) return false
        return try {
            val cmd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                arrayOf("input", "-d", displayId.toString(), "keyevent", "4")
            } else {
                arrayOf("input", "keyevent", "4")
            }
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            val process = method.invoke(null, cmd, null, null) as Process
            process.waitFor() == 0
        } catch (_: Exception) {
            false
        }
    }
}
