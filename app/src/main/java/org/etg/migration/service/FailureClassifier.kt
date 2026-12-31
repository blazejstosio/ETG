package org.etg.migration.service

import android.content.Context
import org.etg.migration.data.archive.SinkBrokenException
import org.etg.migration.data.storage.StorageInspector
import java.io.IOException
import java.util.Locale

fun classifyFailure(context: Context, t: Throwable, toUsb: Boolean): FailureCause {
    val chain = generateSequence(t) { it.cause }.take(8).toList()
    val text = chain.joinToString(" | ") { "${it.javaClass.simpleName}: ${it.message}" }.lowercase(Locale.US)
    if ("enospc" in text || "no space" in text) return FailureCause.NO_SPACE
    if (chain.any { it is SecurityException }) return FailureCause.NO_PERMISSION
    val ioBroken = chain.any { it is IOException }
    if (toUsb && ioBroken) {
        val usbGone = runCatching { StorageInspector.listRemovableUsbVolumes(context).isEmpty() }.getOrDefault(false)
        val usbHints = listOf("enodev", "enxio", "eio", "no such device", "input/output", "broken pipe", "epipe",
            "enoent", "transport endpoint", "not connected", "ebadf", "bad file descriptor")
        if (usbGone || usbHints.any { it in text }) return FailureCause.USB_REMOVED
    }
    if (chain.any { it is SinkBrokenException } || (ioBroken && ("enoent" in text || "not found" in text))) {
        return FailureCause.DESTINATION_GONE
    }
    return FailureCause.UNKNOWN
}
