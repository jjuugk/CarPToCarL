package io.github.shaonialife.carptocar.input

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager

internal class SteeringPhoneButtons {
    enum class Action { ANSWER, HANG_UP }

    private var pressed = 0

    fun onReport(report: ByteArray): Action? {
        if (report.size != 2) return null
        val current = report[0].toInt() and 0x03
        val newlyPressed = current and pressed.inv()
        pressed = current
        return when (newlyPressed) {
            0x01 -> Action.ANSWER
            0x02 -> Action.HANG_UP
            else -> null
        }
    }

    companion object {
        // MBUX Phone application: Hook Switch, Drop, Phone Mute, then padding.
        private val descriptor = byteArrayOf(
            0x05, 0x0B, 0x09, 0x01, 0xA1.toByte(), 0x01, 0x05, 0x0B, 0x09, 0x20,
            0x09, 0x26, 0x09, 0x2F, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01,
            0x95.toByte(), 0x03, 0x81.toByte(), 0x02, 0x75, 0x0D,
            0x95.toByte(), 0x01, 0x81.toByte(), 0x01, 0xC0.toByte(),
        )

        fun supports(reportDescriptor: ByteArray): Boolean = reportDescriptor.contentEquals(descriptor)

        @Suppress("DEPRECATION") // The app is not the default dialer. Telecom still provides these APIs.
        fun dispatch(context: Context, action: Action, log: (String) -> Unit) {
            if (context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
                log("PHONE-HID: ${action.name} 未执行，请在设置授权车机电话按键")
                return
            }
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return
            runCatching {
                when (action) {
                    Action.ANSWER -> {
                        telecom.acceptRingingCall()
                        log("PHONE-HID: 已请求接听来电")
                    }
                    Action.HANG_UP -> log("PHONE-HID: 挂断结果=${telecom.endCall()}")
                }
            }.onFailure { log("PHONE-HID: ${action.name} 失败（${it.javaClass.simpleName}）") }
        }
    }
}
