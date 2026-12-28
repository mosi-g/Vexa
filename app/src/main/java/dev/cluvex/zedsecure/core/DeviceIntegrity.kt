package dev.cluvex.zedsecure.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.cluvex.zedsecure.ui.platform.IntegrityWarning
import java.io.File
import java.security.MessageDigest

/**
 * Passive root / tamper heuristics for a non-blocking warning.
 *
 * Deliberately passive: no `su` execution (that can pop a root
 * manager prompt and is what Platform.hasRoot does for the DNS
 * scanner), no telemetry, nothing leaves the device, and the
 * result never blocks using the app. Root checks are the usual
 * file-presence and build-tag signals; they can miss a hidden
 * root and can, rarely, flag a custom ROM, which is why this is
 * only ever a warning.
 */
object DeviceIntegrity {

    /**
     * SHA-256 fingerprints (lowercase hex, no colons) of the
     * official Vexa release signing certificate(s).
     *
     * Empty for now: Vexa's own release/Play certificate is not
     * recorded anywhere in this repo yet (see the note on
     * PlayStore.SIGNING_CERT_SHA256, which is the upstream cert
     * and must NOT be used here, or every real Vexa build would
     * warn). While this is empty the signature check stays inert
     * rather than false-alarming; fill it in when the release
     * cert is pinned and mismatch warnings start working.
     */
    private val EXPECTED_SIGNING_CERT_SHA256: Set<String> = emptySet()

    private val ROOT_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/system/su",
        "/system/bin/.ext/.su",
        "/system/usr/we-need-root/su-backup",
        "/system/app/Superuser.apk",
        "/system/app/Magisk/Magisk.apk",
        "/data/adb/magisk",
        "/data/adb/modules",
        "/sbin/.magisk",
        "/cache/magisk.log",
    )

    fun check(context: Context): IntegrityWarning {
        val rooted = looksRooted()
        val signatureMismatch = signatureMismatch(context)
        return when {
            rooted && signatureMismatch -> IntegrityWarning.RootedAndSignatureMismatch
            rooted -> IntegrityWarning.Rooted
            signatureMismatch -> IntegrityWarning.SignatureMismatch
            else -> IntegrityWarning.None
        }
    }

    private fun looksRooted(): Boolean {
        if (Build.TAGS?.contains("test-keys") == true) return true
        return ROOT_PATHS.any { path -> runCatching { File(path).exists() }.getOrDefault(false) }
    }

    private fun signatureMismatch(context: Context): Boolean {
        if (EXPECTED_SIGNING_CERT_SHA256.isEmpty()) return false
        val actual = signingCertSha256(context) ?: return false
        return actual !in EXPECTED_SIGNING_CERT_SHA256
    }

    @Suppress("DEPRECATION")
    private fun signingCertSha256(context: Context): String? = runCatching {
        val pm = context.packageManager
        val cert = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES,
            ).signingInfo
            if (info == null) null
            else if (info.hasMultipleSigners()) info.apkContentsSigners.firstOrNull()
            else info.signingCertificateHistory.lastOrNull()
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                .signatures?.firstOrNull()
        } ?: return@runCatching null
        MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
