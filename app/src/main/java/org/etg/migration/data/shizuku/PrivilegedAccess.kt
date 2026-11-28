package org.etg.migration.data.shizuku

import android.content.Context

object PrivilegedAccess {
    enum class Via { SHIZUKU, ROOT, NONE }

    fun via(context: Context): Via = when {
        ShizukuBridge.status(context) == ShizukuBridge.Status.READY -> Via.SHIZUKU
        RootBridge.status(context) == RootBridge.Status.GRANTED -> Via.ROOT
        else -> Via.NONE
    }

    fun isAvailable(context: Context): Boolean = via(context) != Via.NONE

    fun exec(context: Context, vararg cmd: String): String = when (via(context)) {
        Via.SHIZUKU -> ShizukuBridge.exec(*cmd)
        Via.ROOT -> RootBridge.exec(*cmd)
        Via.NONE -> error("No Shizuku or root access")
    }

    fun readSettings(context: Context, keys: List<Pair<String, String>>): Map<Pair<String, String>, String> =
        when (via(context)) {
            Via.SHIZUKU -> ShizukuBridge.readSettings(keys)
            Via.ROOT -> RootBridge.readSettings(keys)
            Via.NONE -> emptyMap()
        }

    fun putSetting(context: Context, namespace: String, key: String, value: String): Boolean = when (via(context)) {
        Via.SHIZUKU -> ShizukuBridge.putSetting(namespace, key, value)
        Via.ROOT -> RootBridge.putSetting(namespace, key, value)
        Via.NONE -> false
    }
}
