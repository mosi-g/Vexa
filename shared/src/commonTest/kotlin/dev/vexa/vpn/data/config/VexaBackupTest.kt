package dev.vexa.vpn.data.config

import dev.vexa.vpn.crypto.ZsxCrypto
import dev.vexa.vpn.crypto.ZsxSealRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VexaBackupTest {
    private val payload = """{"vexaModularBackup":1,"profiles":[{"password":"hunter2-secret"}]}"""

    /** A backup as older builds wrote it: a bare legacy `.zsx` container. */
    private fun legacyZsx(password: String?): ByteArray = ZsxCrypto.seal(
        ZsxSealRequest(
            configPayload = payload,
            nameEn = "Vexa backup",
            nameFa = "پشتیبان وکزا",
            note = "",
            expiresAt = null,
            password = password,
        ),
    )

    @Test
    fun roundTripWithPassword() {
        val sealed = VexaBackup.seal(payload, "correct horse battery")
        assertTrue(VexaBackup.isContainer(sealed))
        assertTrue(VexaBackup.requiresPassword(sealed))
        // The new format carries its own header, not the legacy one.
        assertEquals("VEXA1", sealed.copyOfRange(0, 5).decodeToString())
        assertTrue(VexaBackup.FILE_NAME.endsWith(".vexa"))
        assertTrue(VexaBackup.SETTINGS_FILE_NAME.endsWith(".vexa"))
        // No plaintext secret leaks into the file bytes.
        assertFalse(sealed.decodeToString().contains("hunter2-secret"))
        assertEquals(payload, VexaBackup.open(sealed, "correct horse battery"))
    }

    @Test
    fun emptyPasswordCannotExport() {
        val e = assertFailsWith<VexaBackup.VexaBackupException> {
            VexaBackup.seal(payload, "")
        }
        assertEquals(VexaBackup.Failure.PasswordRequired, e.failure)
    }

    @Test
    fun shortPasswordCannotExport() {
        assertFalse(VexaBackup.isPasswordAcceptable(""))
        assertFalse(VexaBackup.isPasswordAcceptable("short"))
        val e = assertFailsWith<VexaBackup.VexaBackupException> {
            VexaBackup.seal(payload, "short")
        }
        assertEquals(VexaBackup.Failure.PasswordTooShort, e.failure)
    }

    @Test
    fun newBackupNeedsTwelveButOldEightCharBackupStillRestores() {
        // 11 characters was acceptable under the old minimum; new
        // backups refuse it.
        assertFalse(VexaBackup.isPasswordAcceptable("elevenchars"))
        assertTrue(VexaBackup.isPasswordAcceptable("twelvechars!"))
        // A backup sealed when 8 was the minimum still restores:
        // restore never applies the new-backup minimum.
        val old = "VEXA1".encodeToByteArray() + legacyZsx("eight888")
        assertEquals(payload, VexaBackup.open(old, "eight888"))
    }

    @Test
    fun wrongPasswordFailsSafely() {
        val sealed = VexaBackup.seal(payload, "correct horse battery")
        val e = assertFailsWith<VexaBackup.VexaBackupException> {
            VexaBackup.open(sealed, "wrong password here")
        }
        assertEquals(VexaBackup.Failure.WrongPassword, e.failure)
    }

    @Test
    fun missingPasswordOnRestoreFailsSafely() {
        val sealed = VexaBackup.seal(payload, "correct horse battery")
        val e = assertFailsWith<VexaBackup.VexaBackupException> {
            VexaBackup.open(sealed, "")
        }
        assertEquals(VexaBackup.Failure.PasswordRequired, e.failure)
    }

    @Test
    fun corruptFileFailsSafely() {
        val sealed = VexaBackup.seal(payload, "correct horse battery")
        val corrupt = sealed.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
        assertFailsWith<VexaBackup.VexaBackupException> {
            VexaBackup.open(corrupt, "correct horse battery")
        }
    }

    @Test
    fun plaintextIsNotABackupContainer() {
        assertFalse(VexaBackup.isContainer(payload.encodeToByteArray()))
        val e = assertFailsWith<VexaBackup.VexaBackupException> {
            VexaBackup.open(payload.encodeToByteArray(), "correct horse battery")
        }
        assertEquals(VexaBackup.Failure.NotEncryptedBackup, e.failure)
    }

    @Test
    fun legacyPasswordProtectedZsxStillRestores() {
        val legacy = legacyZsx("correct horse battery")
        assertTrue(VexaBackup.isContainer(legacy))
        assertTrue(VexaBackup.requiresPassword(legacy))
        assertEquals(payload, VexaBackup.open(legacy, "correct horse battery"))
        val e = assertFailsWith<VexaBackup.VexaBackupException> {
            VexaBackup.open(legacy, "wrong password here")
        }
        assertEquals(VexaBackup.Failure.WrongPassword, e.failure)
    }

    @Test
    fun legacyPasswordlessZsxStillRestores() {
        val legacy = legacyZsx(null)
        assertTrue(VexaBackup.isContainer(legacy))
        assertFalse(VexaBackup.requiresPassword(legacy))
        assertEquals(payload, VexaBackup.open(legacy, ""))
    }

    @Test
    fun passwordlessPayloadIsNotAcceptedAsNewBackup() {
        // A passwordless legacy container dressed up with the new
        // header must not pass as a `.vexa` backup.
        val dressed = "VEXA1".encodeToByteArray() + legacyZsx(null)
        val e = assertFailsWith<VexaBackup.VexaBackupException> {
            VexaBackup.open(dressed, "")
        }
        assertEquals(VexaBackup.Failure.NotEncryptedBackup, e.failure)
    }
}
