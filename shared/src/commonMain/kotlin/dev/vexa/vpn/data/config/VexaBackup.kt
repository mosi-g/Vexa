package dev.vexa.vpn.data.config

import dev.vexa.vpn.crypto.ZsxCrypto
import dev.vexa.vpn.crypto.ZsxSealRequest
import dev.vexa.vpn.crypto.ZsxWrongPasswordException

/**
 * Password-encrypted backup container: the `.vexa` file format.
 *
 * A backup holds server keys, subscription URLs and account secrets,
 * so it must never leave the device in plaintext. The payload (the
 * JSON produced by [AppBackup] or SettingsBackup) is sealed with
 * Argon2id key derivation + AES-256-GCM and a password is mandatory:
 * there is deliberately no unencrypted export path here, and [seal]
 * refuses an empty or short password instead of writing anything.
 *
 * File layout: a `VEXA1` header followed by the sealed payload
 * container (the pre-existing Argon2id/AES-GCM container is reused
 * internally; only the backup layer's name, header and `.vexa`
 * extension are user-visible). Backups written by older builds as
 * `.zsx` files (no `VEXA1` header) are still readable for restore,
 * both password-protected and legacy passwordless ones; new backups
 * are only ever written as password-protected `.vexa`.
 *
 * Restore is validate-first: [open] only decrypts and returns the
 * payload string; callers must parse/validate it (AppBackup.read /
 * SettingsBackup.read) before applying anything, so a wrong password
 * or a corrupt file changes nothing on the device.
 */
object VexaBackup {
    const val EXTENSION = ".vexa"
    const val FILE_NAME = "vexa-backup$EXTENSION"
    const val SETTINGS_FILE_NAME = "vexa-settings$EXTENSION"
    // New backups only: restore accepts any password length, so
    // backups sealed under the old 8-character minimum still open.
    const val MIN_PASSWORD_LENGTH = 12

    enum class Failure { PasswordTooShort, PasswordRequired, WrongPassword, Corrupt, NotEncryptedBackup }

    class VexaBackupException(val failure: Failure) : Exception(failure.name)

    private val MAGIC = "VEXA1".encodeToByteArray()

    /** Header of the legacy `.zsx` backup container, read-only. */
    private val LEGACY_MAGIC = "ZSX1".encodeToByteArray()

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size > prefix.size && prefix.indices.all { this[it] == prefix[it] }

    /** True when [bytes] are a `.vexa` backup or a legacy `.zsx` backup. */
    fun isContainer(bytes: ByteArray): Boolean =
        bytes.startsWith(MAGIC) || bytes.startsWith(LEGACY_MAGIC)

    /**
     * True when restoring [bytes] needs a password. A legacy
     * passwordless `.zsx` backup is the only container that does not;
     * anything unreadable reports true so the caller goes through the
     * password path and [open] surfaces the real failure.
     */
    fun requiresPassword(bytes: ByteArray): Boolean {
        if (!isContainer(bytes)) return false
        val meta = runCatching { ZsxCrypto.peek(payloadBytes(bytes)) }.getOrNull()
            ?: return true
        return meta.passwordProtected
    }

    fun isPasswordAcceptable(password: String): Boolean = password.length >= MIN_PASSWORD_LENGTH

    /**
     * Seal [payload] under [password] as a `.vexa` backup. Throws
     * [VexaBackupException] instead of ever writing a plaintext or
     * weakly protected file: an empty password is
     * [Failure.PasswordRequired], a short one [Failure.PasswordTooShort].
     */
    fun seal(payload: String, password: String): ByteArray {
        if (password.isEmpty()) {
            throw VexaBackupException(Failure.PasswordRequired)
        }
        if (!isPasswordAcceptable(password)) {
            throw VexaBackupException(Failure.PasswordTooShort)
        }
        val sealed = ZsxCrypto.seal(
            ZsxSealRequest(
                configPayload = payload,
                nameEn = "Vexa backup",
                nameFa = "پشتیبان وکزا",
                note = "",
                expiresAt = null,
                password = password,
            ),
        )
        return MAGIC + sealed
    }

    /**
     * Decrypt a `.vexa` backup made by [seal], or a legacy `.zsx`
     * backup (with or without a password) for restore. A `.vexa`
     * file whose payload is not password-protected is refused: new
     * backups must be password protected. Throws
     * [VexaBackupException]; on any failure the caller must leave
     * current data untouched.
     */
    fun open(bytes: ByteArray, password: String): String {
        if (!isContainer(bytes)) {
            throw VexaBackupException(Failure.NotEncryptedBackup)
        }
        val legacy = !bytes.startsWith(MAGIC)
        val container = payloadBytes(bytes)
        val meta = try {
            ZsxCrypto.peek(container)
        } catch (e: Exception) {
            throw VexaBackupException(Failure.Corrupt)
        }
        if (!meta.passwordProtected && !legacy) {
            throw VexaBackupException(Failure.NotEncryptedBackup)
        }
        if (meta.passwordProtected && password.isEmpty()) {
            throw VexaBackupException(Failure.PasswordRequired)
        }
        return try {
            ZsxCrypto.open(container, password.ifEmpty { null })
        } catch (e: ZsxWrongPasswordException) {
            throw VexaBackupException(Failure.WrongPassword)
        } catch (e: Exception) {
            throw VexaBackupException(Failure.Corrupt)
        }
    }

    private fun payloadBytes(bytes: ByteArray): ByteArray =
        if (bytes.startsWith(MAGIC)) bytes.copyOfRange(MAGIC.size, bytes.size) else bytes
}
