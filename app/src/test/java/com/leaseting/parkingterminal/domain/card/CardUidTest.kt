package com.leaseting.parkingterminal.domain.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a card is named.
 *
 * The byte order is pinned because the vendor's sample prints both, and a card
 * linked in one order is not found in the other.
 */
class CardUidTest {

    @Test
    fun `writes the uid as uppercase hex, first byte first`() {
        val id = byteArrayOf(0x49, 0x0F, 0xA7.toByte(), 0x79)

        assertEquals("490FA779", id.toCardUid())
    }

    @Test
    fun `takes a 4 byte uid and nothing else as a pass card`() {
        assertTrue(isPassCardUid("490FA779"))
        assertFalse(isPassCardUid("04A1B2C3D4E5F6"))
        assertFalse(isPassCardUid("490fa779"))
        assertFalse(isPassCardUid(""))
    }
}
