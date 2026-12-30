package dev.vexa.vpn.core

import dev.vexa.vpn.core.ErrorReport
import dev.vexa.vpn.platform.InAppLog

object AppLog {
    const val VERBOSE = android.util.Log.VERBOSE
    const val DEBUG = android.util.Log.DEBUG
    const val INFO = android.util.Log.INFO
    const val WARN = android.util.Log.WARN
    const val ERROR = android.util.Log.ERROR

    private val pid = android.os.Process.myPid()

    fun d(tag: String, msg: String, tr: Throwable? = null): Int = emit(DEBUG, tag, msg, tr)
    fun i(tag: String, msg: String, tr: Throwable? = null): Int = emit(INFO, tag, msg, tr)
    fun w(tag: String, msg: String, tr: Throwable? = null): Int = emit(WARN, tag, msg, tr)
    fun w(tag: String, tr: Throwable?): Int = emit(WARN, tag, tr?.toString().orEmpty(), tr)
    fun e(tag: String, msg: String, tr: Throwable? = null): Int = emit(ERROR, tag, msg, tr)
    fun println(priority: Int, tag: String, msg: String): Int = emit(priority, tag, msg, null)

    private fun emit(priority: Int, tag: String, msg: String, tr: Throwable?): Int {
        // Scrub BEFORE Logcat: raw core lines can carry hosts, IPs
        // and credentials; the in-app log scrub alone does not
        // protect Android's log. Throwables are not passed to
        // Logcat either (their messages are unscrubbed); the
        // scrubbed message above is what both logs get.
        @Suppress("NAME_SHADOWING")
        val msg = ErrorReport.redact(msg)
        val tr: Throwable? = null
        val written = when (priority) {
            VERBOSE -> android.util.Log.v(tag, msg, tr)
            DEBUG -> android.util.Log.d(tag, msg, tr)
            INFO -> android.util.Log.i(tag, msg, tr)
            WARN -> android.util.Log.w(tag, msg, tr)
            else -> android.util.Log.e(tag, msg, tr)
        }
        val level = when (priority) {
            VERBOSE -> 'V'; DEBUG -> 'D'; INFO -> 'I'; WARN -> 'W'; else -> 'E'
        }
        InAppLog.write(level, tag, msg, tr, pid)
        return written
    }
}
