package dev.cluvex.zedsecure.data.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecureBackupTest {
    private val payload = """{"zedsecureBackup":1,"profiles":[{"password":"hunter2-secret"}]}"""

    @Test
    fun roundTripWithPassword() {
        val sealed = SecureBackup.seal(payload, "correct horse battery")
        assertTrue(SecureBackup.isEncryptedContainer(sealed))
        // No plaintext secret leaks into the file bytes.
        assertFalse(sealed.decodeToString().contains("hunter2-secret"))
        assertEquals(payload, SecureBackup.open(sealed, "correct horse battery"))
    }

    @Test
    fun wrongPasswordFailsSafely() {
        val sealed = SecureBackup.seal(payload, "correct horse battery")
        val e = assertFailsWith<SecureBackup.SecureBackupException> {
            SecureBackup.open(sealed, "wrong password here")
        }
        assertEquals(SecureBackup.Failure.WrongPassword, e.failure)
    }

    @Test
    fun corruptFileFailsSafely() {
        val sealed = SecureBackup.seal(payload, "correct horse battery")
        val corrupt = sealed.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
        assertFailsWith<SecureBackup.SecureBackupException> {
            SecureBackup.open(corrupt, "correct horse battery")
        }
    }

    @Test
    fun plaintextIsNotAnEncryptedBackup() {
        assertFalse(SecureBackup.isEncryptedContainer(payload.encodeToByteArray()))
        val e = assertFailsWith<SecureBackup.SecureBackupException> {
            SecureBackup.open(payload.encodeToByteArray(), "correct horse battery")
        }
        assertEquals(SecureBackup.Failure.NotEncryptedBackup, e.failure)
    }

    @Test
    fun shortOrEmptyPasswordCannotExport() {
        assertFalse(SecureBackup.isPasswordAcceptable(""))
        assertFalse(SecureBackup.isPasswordAcceptable("short"))
        val e = assertFailsWith<SecureBackup.SecureBackupException> {
            SecureBackup.seal(payload, "short")
        }
        assertEquals(SecureBackup.Failure.PasswordTooShort, e.failure)
    }
}
