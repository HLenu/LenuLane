package net.steampp.wattkit.authenticator

import org.junit.Assert.*
import org.junit.Test

class SteamTotpSliceTest {

    @Test
    fun generateSteamGuardCodeForSliceProducesValidDeterministicFiveCharCode() {
        val secret = "CNcj+i4xMTIyMzM0NDU1Njc3ODg5OTAw"
        val validChars = "23456789BCDFGHJKMNPQRTVWXY".toSet()

        val slice = 55_000_000L
        val codeA1 = SteamTotp.generateSteamGuardCodeForSlice(secret, slice)
        val codeA2 = SteamTotp.generateSteamGuardCodeForSlice(secret, slice)
        val codeNext = SteamTotp.generateSteamGuardCodeForSlice(secret, slice + 1L)

        assertEquals(5, codeA1.length)
        assertEquals(codeA1, codeA2)
        assertTrue(codeA1.all { it in validChars })
        assertEquals(5, codeNext.length)
        assertTrue(codeNext.all { it in validChars })
        assertNotEquals(codeA1, codeNext)
    }

    @Test
    fun invalidSecretReturnsError() {
        assertEquals("ERROR", SteamTotp.generateSteamGuardCodeForSlice("!!!invalid!!!", 100L))
    }
}
