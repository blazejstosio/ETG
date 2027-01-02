package org.etg.migration.data.adb

import android.os.IBinder
import android.os.Process
import kotlinx.serialization.encodeToString
import org.etg.migration.data.archive.EtgJson
import org.etg.migration.data.shizuku.SavedWifi
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess

object WifiDump {
    const val PREFIX = "ETG_WIFI:"

    @JvmStatic
    fun main(args: Array<String>) {
        val code = try {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "wifi") as IBinder
            println(PREFIX + EtgJson.encodeToString(SavedWifi.read(binder, Process.myUid(), "adb")))
            0
        } catch (t: Throwable) {
            val cause = (t as? InvocationTargetException)?.targetException ?: t
            System.err.println(cause.message ?: cause.javaClass.simpleName)
            1
        }
        exitProcess(code)
    }
}
