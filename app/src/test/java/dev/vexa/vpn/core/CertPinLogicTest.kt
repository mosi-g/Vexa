package dev.vexa.vpn.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CertPinLogicTest {
    private val pin = "a".repeat(64)
    private val other = "b".repeat(64)

    @Test
    fun emptyPinsStayInert() {
        assertEquals(emptySet<String>(), CertPinLogic.parsePins(""))
        assertEquals(emptySet<String>(), CertPinLogic.parsePins(null))
        assertFalse(CertPinLogic.isMismatch(emptySet(), other, isDebugBuild = false))
    }

    @Test
    fun parsesColonsCaseAndLists() {
        val colon = pin.chunked(2).joinToString(":").uppercase()
        assertEquals(setOf(pin, other), CertPinLogic.parsePins("$colon,$other"))
        // Malformed entries are dropped, not repaired.
        assertEquals(setOf(pin), CertPinLogic.parsePins("not-a-pin,$pin,xyz"))
    }

    @Test
    fun buildTimePinSetMustBePresentAndWellFormed() {
        // Mirrors the release-packaging gate in app/build.gradle.kts.
        assertFalse(CertPinLogic.isValidPinSet(null))
        assertFalse(CertPinLogic.isValidPinSet(""))
        assertFalse(CertPinLogic.isValidPinSet("  "))
        assertFalse(CertPinLogic.isValidPinSet("not-a-pin"))
        assertFalse(CertPinLogic.isValidPinSet("$pin,junk"))
        assertFalse(CertPinLogic.isValidPinSet("a".repeat(63)))
        assertTrue(CertPinLogic.isValidPinSet(pin))
        assertTrue(CertPinLogic.isValidPinSet(pin.chunked(2).joinToString(":").uppercase()))
        assertTrue(CertPinLogic.isValidPinSet("$pin,$other"))
    }

    @Test
    fun mismatchOnlyForReleaseWithPin() {
        assertTrue(CertPinLogic.isMismatch(setOf(pin), other, isDebugBuild = false))
        assertFalse(CertPinLogic.isMismatch(setOf(pin), pin, isDebugBuild = false))
        assertFalse(CertPinLogic.isMismatch(setOf(pin), other, isDebugBuild = true))
        assertFalse(CertPinLogic.isMismatch(setOf(pin), null, isDebugBuild = false))
    }
}
