package io.github.shaonialife.carptocar.aap

import android.content.Context
import android.util.Log
import io.github.shaonialife.carptocar.util.DebugFileLog

/** AA 的 logcat 与 App 导出共用入口，不依赖界面日志开关或 Activity 生命周期。 */
object AapAppLog {
    @Volatile private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
    }

    fun d(
        tag: String,
        message: String,
    ) {
        write("D", tag, message)
        Log.d(tag, message)
    }

    fun i(
        tag: String,
        message: String,
    ) {
        write("I", tag, message)
        Log.i(tag, message)
    }

    fun w(
        tag: String,
        message: String,
        error: Throwable? = null,
    ) {
        write("W", tag, message, error)
        Log.w(tag, message, error)
    }

    fun e(
        tag: String,
        message: String,
        error: Throwable? = null,
    ) {
        write("E", tag, message, error)
        Log.e(tag, message, error)
    }

    private fun write(
        level: String,
        tag: String,
        message: String,
        error: Throwable? = null,
    ) {
        val context = appContext ?: return
        DebugFileLog.append(context, format(level, tag, message, error))
    }

    internal fun format(
        level: String,
        tag: String,
        message: String,
        error: Throwable? = null,
    ): String =
        buildString {
            append("AA/")
                .append(level)
                .append(" [")
                .append(tag)
                .append("] ")
            append(message)
            if (error != null) {
                append('\n')
                append(error.stackTraceToString())
            }
        }
}
