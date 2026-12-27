package dev.cluvex.zedsecure.core

import android.content.Context
import dev.cluvex.zedsecure.core.AppLog as Log
import dev.cluvex.zedsecure.domain.config.ResidentialProfile
import java.io.File

/**
 * Residential VPN engine front, modelled on Geph/Lantern: the
 * Residential SDK (Zeus Development, MIT) exposes a local SOCKS5
 * forwarder and the TUN bridges onto it once readiness proves
 * traffic. Bandwidth sharing is the price of the free service and
 * must only run with the explicit consent stored in
 * ConfigRepository (default off, withdrawable in the account sheet).
 *
 * The official SDK core (libsdk_ffi.so, Zeus Development, MIT per
 * the licence file in the official APK) is bundled for arm64-v8a
 * and armeabi-v7a. Static inspection of its UniFFI API shows it is
 * only the bandwidth-sharing side (setApproved/termsShown/status/
 * device state): it has no exit-country selection and no local
 * SOCKS5 forwarder. The VPN client side (LocalForwarder isolate
 * speaking wss://thrum.residentialvpn.io) lives in the official
 * app's Dart layer, not in this core, and its protocol is not
 * documented. So [start] still fails clearly instead of pretending
 * to connect, and the sharing core is deliberately not started on
 * its own: sharing without the exit service would make the phone
 * an exit node for nothing. Do not replace this with a clean-room
 * Thrum client: the operator's terms forbid reverse engineering
 * the protocol. Real connection needs the operator's client
 * library/protocol (hi@shifter.io).
 */
class ResidentialController(context: Context) {
    private val appContext = context.applicationContext

    enum class Failure { Missing, NoConsent, Exited, Timeout }

    @Volatile
    var failure: Failure? = null
        private set

    @Volatile
    var failureText: String = ""
        private set

    @Volatile
    private var running = false

    val isRunning: Boolean get() = running

    /**
     * Starts the SDK for [profile]'s exit country on loopback
     * [socksPort]/[httpPort] (near LocalPorts.RESIDENTIAL).
     * [consent] is the stored bandwidth-sharing consent; without it
     * the SDK must never start.
     */
    fun start(
        profile: ResidentialProfile,
        socksPort: Int,
        httpPort: Int,
        consent: Boolean,
    ): Boolean {
        if (!consent) {
            failure = Failure.NoConsent
            failureText = "bandwidth-sharing consent not given"
            return false
        }
        if (!isSupported(appContext)) {
            failure = Failure.Missing
            failureText = "Residential SDK core is not bundled for this ABI/Android version"
            Log.i(TAG, "cannot start: $failureText")
            return false
        }
        // The bundled core is only the bandwidth-sharing side; the
        // VPN forwarder is not in it. Fail honestly, do not start
        // sharing alone and do not fake a tunnel.
        failure = Failure.Missing
        failureText = "Residential core bundled is sharing-only; " +
            "the VPN forwarder is in the official app, not the SDK"
        Log.i(
            TAG,
            "SDK present for exit ${profile.label} on $socksPort/$httpPort " +
                "but bindings are not integrated yet",
        )
        return false
    }

    /** Traffic proof, like the other engine fronts. */
    fun awaitReady(socksPort: Int): Boolean =
        running && TunnelReadiness.verify(socksPort)

    fun failureMessage(): String = when (failure) {
        Failure.Missing -> "Residential VPN forwarder is not available in this build (bundled core is sharing-only)"
        Failure.NoConsent -> "Residential bandwidth-sharing consent not given"
        Failure.Timeout -> "Residential did not connect in time"
        Failure.Exited, null ->
            if (failureText.isNotBlank()) "Residential stopped: ${failureText.take(200)}"
            else "Residential stopped"
    }

    fun stop() {
        running = false
    }

    companion object {
        private const val TAG = "Residential"

        /**
         * True only when the SDK native core ships for this ABI and
         * the device meets the SDK Android layer's minSdk 29 (this
         * app is minSdk 24, so older phones get a clear message).
         */
        fun isSupported(context: Context): Boolean =
            android.os.Build.VERSION.SDK_INT >= 29 &&
                File(context.applicationInfo.nativeLibraryDir, "libsdk_ffi.so").exists()
    }
}
