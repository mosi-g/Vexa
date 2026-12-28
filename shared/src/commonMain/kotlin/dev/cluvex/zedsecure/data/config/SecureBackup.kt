package dev.cluvex.zedsecure.data.config

import dev.cluvex.zedsecure.crypto.ZsxCrypto
import dev.cluvex.zedsecure.crypto.ZsxSealRequest
import dev.cluvex.zedsecure.crypto.ZsxWrongPasswordException

/**
 * Password-encrypted backup/export container.
 *
 * A backup holds server keys, subscription URLs and account secrets, so
 * it must never leave the device in plaintext. The payload (the JSON
 * produced by [AppBackup] or SettingsBackup) is sealed with the existing
 * .zsx crypto (Argon2id key derivation + AES-256-GCM) and a password is
 * mandatory: there is deliberately no unencrypted export path here.
 *
 * Restore is validate-first: [open] only decrypts and returns the
 * payload string; callers must parse/validate it (AppBackup.read /
 * SettingsBackup.read) before applying anything, so a wrong password or
 * a corrupt file changes nothing on the device.
 */
object SecureBackup {
    const val FILE_NAME = "zedsecure-backup.zsx"
    const val SETTINGS_FILE_NAME = "zedsecure-settings.zsx"
    const val MIN_PASSWORD_LENGTH = 8

    enum class Failure { PasswordTooShort, PasswordRequired, WrongPassword, Corrupt, NotEncryptedBackup }

    class SecureBackupException(val failure: Failure) : Exception(failure.name)

    private val MAGIC = "ZSX1".encodeToByteArray()

    /** True when [bytes] look like a .zsx container at all. */
    fun isEncryptedContainer(bytes: ByteArray): Boolean =
        bytes.size > MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    fun isPasswordAcceptable(password: String): Boolean = password.length >= MIN_PASSWORD_LENGTH

    /**
     * Seal [payload] under [password]. Throws [SecureBackupException]
     * with [Failure.PasswordTooShort] instead of ever writing a
     * plaintext or weakly protected file.
     */
    fun seal(payload: String, password: String): ByteArray {
        if (!isPasswordAcceptable(password)) {
            throw SecureBackupException(Failure.PasswordTooShort)
        }
        return ZsxCrypto.seal(
            ZsxSealRequest(
                configPayload = payload,
                nameEn = "Vexa backup",
                nameFa = "پشتیبان وکزا",
                note = "",
                expiresAt = null,
                password = password,
            ),
        )
    }

    /**
     * Decrypt a backup made by [seal]. An unencrypted .zsx (mode 0,
     * obfuscation only) is refused: a backup must be password
     * protected. Throws [SecureBackupException]; on any failure the
     * caller must leave current data untouched.
     */
    fun open(bytes: ByteArray, password: String): String {
        if (!isEncryptedContainer(bytes)) {
            throw SecureBackupException(Failure.NotEncryptedBackup)
        }
        val meta = try {
            ZsxCrypto.peek(bytes)
        } catch (e: Exception) {
            throw SecureBackupException(Failure.Corrupt)
        }
        if (!meta.passwordProtected) {
            throw SecureBackupException(Failure.NotEncryptedBackup)
        }
        if (password.isEmpty()) {
            throw SecureBackupException(Failure.PasswordRequired)
        }
        return try {
            ZsxCrypto.open(bytes, password)
        } catch (e: ZsxWrongPasswordException) {
            throw SecureBackupException(Failure.WrongPassword)
        } catch (e: Exception) {
            throw SecureBackupException(Failure.Corrupt)
        }
    }
}
