package io.github.shaonialife.carptocar.aap.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class UsbAccessoryPermissionException : Exception("USB accessory permission denied or timed out")

/** 用户主动重连时重新申请 USB 权限；等待期间不能阻塞主线程。 */
object AapUsbPermission {
    private const val ACTION_PERMISSION = "io.github.shaonialife.carptocar.aap.USB_RETRY_PERM"

    @Synchronized
    fun ensureGranted(
        context: Context,
        usb: UsbManager,
        accessory: UsbAccessory,
    ): Boolean {
        if (usb.hasPermission(accessory)) return true
        val app = context.applicationContext
        val done = CountDownLatch(1)
        val granted = AtomicBoolean(false)
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context?,
                    intent: Intent?,
                ) {
                    if (intent?.action != ACTION_PERMISSION) return
                    granted.set(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                    done.countDown()
                }
            }
        app.registerReceiver(receiver, IntentFilter(ACTION_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
        try {
            val callback =
                PendingIntent.getBroadcast(
                    app,
                    0,
                    Intent(ACTION_PERMISSION).setPackage(app.packageName),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
                )
            usb.requestPermission(accessory, callback)
            done.await(30, TimeUnit.SECONDS)
            return granted.get() || usb.hasPermission(accessory)
        } finally {
            app.unregisterReceiver(receiver)
        }
    }
}
