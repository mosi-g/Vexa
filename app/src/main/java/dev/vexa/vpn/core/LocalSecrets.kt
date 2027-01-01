package dev.vexa.vpn.core

import android.content.Context
import android.content.Intent
import dev.vexa.vpn.crypto.SealException
import dev.vexa.vpn.platform.SealedFile
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Device-local secrets (connect-intent token, OpenConnect device
 * seed), sealed with the Android Keystore key (`ks2:`, AAD bound
 * per secret) in `noBackupFilesDir/local-secrets/`.
 *
 * Legacy plaintext SharedPreferences values are migrated on first
 * read: sealed, round-trip verified, written atomically, and only
 * then removed from prefs. A seal/open failure is explicit
 * ([SealException], reported to the UI via SealAlerts) — the secret
 * is never regenerated silently (that would change the device id /
 * invalidate the token without a trace) and never written back in
 * plaintext.
 */
object LocalSecrets {
    private const val PREFS = "vexa_local_secrets"
    private const val KEY_CONNECT = "connect_token"
    private const val KEY_DEVICE = "device_seed"
    private const val EXTRA_CONNECT_TOKEN = "dev.vexa.vpn.extra.CONNECT_TOKEN"

    private val cache = HashMap<String, String>()

    fun connectIntent(ctx: Context): Intent =
        Intent(ctx, dev.vexa.vpn.MainActivity::class.java).apply {
            action = VpnNotifications.ACTION_CONNECT
            putExtra(EXTRA_CONNECT_TOKEN, secret(ctx, KEY_CONNECT))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    fun isConnectRequest(ctx: Context, intent: Intent): Boolean {
        val given = runCatching { intent.getStringExtra(EXTRA_CONNECT_TOKEN) }.getOrNull() ?: return false
        // Fail closed: an unreadable token secret trusts nothing.
        val expected = try {
            secret(ctx, KEY_CONNECT)
        } catch (e: SealException) {
            AppLog.e(TAG, "connect token secret unreadable; refusing connect request", e)
            return false
        }
        return MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())
    }

    fun forget(intent: Intent) {
        runCatching { intent.removeExtra(EXTRA_CONNECT_TOKEN) }
    }

    fun openConnectDeviceId(ctx: Context, server: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(secret(ctx, KEY_DEVICE).toByteArray())
        digest.update(0.toByte())
        digest.update(server.trim().lowercase().toByteArray())
        return digest.digest().joinToString("") { "%02X".format(it) }
    }

    @Synchronized
    private fun secret(ctx: Context, key: String): String {
        cache[key]?.let { return it }
        val app = ctx.applicationContext
        val file = File(app.noBackupFilesDir, "local-secrets/$key.ks2")
        val context = "local-secrets:$key"
        // Throws (reported) when the sealed file exists but cannot
        // be opened; null only when it truly does not exist yet.
        SealedFile.openFile(file, context)?.let { value ->
            cache[key] = value
            return value
        }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val legacy = prefs.getString(key, null)?.takeIf { it.length == 64 }
        val value = legacy ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        // Seal + atomic write + read-back verify happen before the
        // legacy plaintext is removed; on failure this throws and
        // the legacy value stays for the next attempt.
        SealedFile.sealToFile(file, value, context)
        if (legacy != null && !prefs.edit().remove(key).commit()) {
            AppLog.w(TAG, "sealed $key stored but legacy plaintext entry remains; will retry removal")
        }
        cache[key] = value
        return value
    }

    private const val TAG = "LocalSecrets"
}
