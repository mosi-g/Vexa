package dev.vexa.vpn.core

import android.content.Context
import dev.vexa.vpn.R
import dev.vexa.vpn.core.store.CoreIds
import dev.vexa.vpn.core.store.CoreLauncher
import dev.vexa.vpn.core.store.CoreStore
import dev.vexa.vpn.core.AppLog as Log
import java.io.File

class AetherController(context: Context) {
    // Application context only, never the service/activity one.
    private val context: Context = context.applicationContext
    val directory: File = File(context.filesDir, "aether").apply { mkdirs() }
    val configPath: String = File(directory, "aether.toml").absolutePath

    private val process = AetherProcess(
        binary = binary(context),
        launcher = { builder -> CoreLauncher.start(builder) },
        workDir = directory,
        environment = mapOf("TMPDIR" to context.cacheDir.absolutePath),
        onLine = { level, text ->
            when (level) {
                'E' -> Log.e(TAG, text)
                'W' -> Log.w(TAG, text)
                'D' -> Log.d(TAG, text)
                else -> Log.i(TAG, text)
            }
        },
    )

    val isRunning: Boolean get() = process.isRunning

    fun start(arguments: List<String>): Boolean = process.start(arguments)

    fun awaitReady(port: Int, budgetMs: Long): Boolean = process.awaitReady(port, budgetMs)

    fun stop() = process.stop()

    fun failureMessage(): String = when (process.failure) {
        AetherProcess.Failure.Missing -> context.getString(R.string.aether_missing)
        AetherProcess.Failure.NoEchKey -> context.getString(R.string.aether_no_ech_key)
        AetherProcess.Failure.Timeout -> context.getString(R.string.aether_timeout)
        AetherProcess.Failure.Fatal -> context.getString(R.string.aether_failed_reason, process.failureText.take(200))
        AetherProcess.Failure.Exited, null -> context.getString(R.string.aether_stopped)
    }

    companion object {
        private const val TAG = "Aether"

        /** Store entry, or a non-existent placeholder path when the
         * core is not installed (fail closed, never direct). */
        fun binary(context: Context): File {
            CoreStore.ensure(context)
            return CoreStore.entryFile(CoreIds.AETHER)
                ?: File(CoreStore.rootOrNull(), "items/${CoreIds.AETHER}/current/libaether.so")
        }

        fun isSupported(context: Context): Boolean = binary(context).let { it.isFile && it.canExecute() }
    }
}
