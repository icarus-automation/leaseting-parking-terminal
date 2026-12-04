package com.leaseting.parkingterminal.ui.exit

import com.leaseting.parkingterminal.domain.parking.ExitPayment
import com.leaseting.parkingterminal.domain.parking.FeeQuote
import com.leaseting.parkingterminal.domain.parking.PaymentDestination
import com.leaseting.parkingterminal.domain.parking.RateQuote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

/**
 * The arithmetic a guard watches while counting change.
 *
 * None of this decides what is collected — the API prices the stay and rejects
 * a short tender — but it is what the person at the barrier acts on, so it is
 * pinned.
 */
class ExitUiStateTest {

    private val quote = FeeQuote(
        sessionId = "sess-1",
        ticketCode = "A3KD9MPQ",
        plateNumber = "ABC 1234",
        vehicleTypeName = "Car",
        entryAt = Instant.parse("2026-09-07T02:00:00Z"),
        quotedAt = Instant.parse("2026-09-07T04:30:00Z"),
        stayMinutes = 150,
        billedMinutes = 135,
        graceMinutes = 15,
        ratePlanName = "Hourly",
        feeAmount = BigDecimal("150.00"),
    )

    /** A 70-hour stay: Daily is the best rate, and two dearer plans are quoted. */
    private val board = quote.copy(
        ratePlanName = "Daily",
        feeAmount = BigDecimal("1200.00"),
        ratePlanId = "plan-daily",
        bestRate = RateQuote("plan-daily", "Daily", BigDecimal("1200.00")),
        quotes = listOf(
            RateQuote("plan-daily", "Daily", BigDecimal("1200.00")),
            RateQuote("plan-weekly", "Every 7 days", BigDecimal("2000.00")),
            RateQuote("plan-hourly", "Hourly", BigDecimal("3500.00")),
        ),
    )

    private val gcash = PaymentDestination("dest-1", "GCash 0917", "GCash")

    private val nonCash = ExitUiState(
        isLoadingQuote = false,
        quote = board,
        destinations = listOf(gcash),
        destinationId = "dest-1",
    )

    @Test
    fun `works out the change on the note handed over`() {
        val state = ExitUiState(isLoadingQuote = false, quote = quote, cashInput = "200")

        assertEquals(BigDecimal("50.00"), state.change)
        assertFalse(state.isShortTender)
        assertTrue(state.canCollect)
    }

    @Test
    fun `blocks a collection that would come up short`() {
        val state = ExitUiState(isLoadingQuote = false, quote = quote, cashInput = "100")

        assertTrue(state.isShortTender)
        assertNull(state.change)
        assertFalse(state.canCollect)
    }

    @Test
    fun `treats exact money as collectable with no change`() {
        val state = ExitUiState(isLoadingQuote = false, quote = quote, cashInput = "150.00")

        assertEquals(BigDecimal("0.00"), state.change)
        assertTrue(state.canCollect)
    }

    @Test
    fun `lets a stay inside grace go out for nothing`() {
        val free = quote.copy(feeAmount = BigDecimal.ZERO, stayMinutes = 10, billedMinutes = 0)
        val state = ExitUiState(isLoadingQuote = false, quote = free, cashInput = "0")

        assertFalse(state.isShortTender)
        assertTrue(state.canCollect)
    }

    @Test
    fun `waits while the cash box holds something that is not a number`() {
        val state = ExitUiState(isLoadingQuote = false, quote = quote, cashInput = ".")

        assertNull(state.tendered)
        assertFalse(state.canCollect)
        // Not short either: nothing has been entered to compare against.
        assertFalse(state.isShortTender)
    }

    @Test
    fun `cannot collect twice on one stay`() {
        val state = ExitUiState(
            isLoadingQuote = false,
            quote = quote,
            cashInput = "200",
            paid = null,
        )
        assertTrue(state.canCollect)

        val collected = state.copy(
            paid = com.leaseting.parkingterminal.domain.parking.ParkingSession(
                id = "sess-1",
                ticketCode = "A3KD9MPQ",
                plateNumber = "ABC 1234",
                status = com.leaseting.parkingterminal.domain.parking.ParkingSessionStatus.PAID,
                entryAt = quote.entryAt,
                exitAt = quote.quotedAt,
                terminalName = "Basement",
                vehicleTypeName = "Car",
                ratePlanName = "Hourly",
                feeAmount = BigDecimal("150.00"),
                amountTendered = BigDecimal("200.00"),
                changeGiven = BigDecimal("50.00"),
                entryAttendantName = "Ana Reyes",
                exitAttendantName = "Rico Delgado",
            ),
        )
        assertFalse(collected.canCollect)
    }

    @Test
    fun `charges a switched plan at its own quote`() {
        val state = ExitUiState(isLoadingQuote = false, quote = board, selectedPlanId = "plan-hourly", cashInput = "3500")

        assertEquals("Hourly", state.chargedPlanName)
        assertEquals(BigDecimal("3500.00"), state.feeDue)
        assertEquals("plan-hourly", state.switchedPlan?.ratePlanId)
        assertEquals(listOf("Every 7 days", "Hourly"), state.otherQuotes.map { it.ratePlanName })
        assertTrue(state.canCollect)
    }

    @Test
    fun `holds a cash tender to the switched plan's fee`() {
        val state = ExitUiState(isLoadingQuote = false, quote = board, selectedPlanId = "plan-hourly", cashInput = "1200")

        assertTrue(state.isShortTender)
        assertFalse(state.canCollect)
    }

    @Test
    fun `reads the best plan picked by hand as no switch`() {
        val state = ExitUiState(isLoadingQuote = false, quote = board, selectedPlanId = "plan-daily", cashInput = "1200")

        assertNull(state.switchedPlan)
        assertEquals("Daily", state.chargedPlanName)
    }

    @Test
    fun `drops a switch to a plan the quote no longer lists`() {
        val state = ExitUiState(isLoadingQuote = false, quote = board, selectedPlanId = "plan-archived", cashInput = "1200")

        assertNull(state.switchedPlan)
        assertEquals(BigDecimal("1200.00"), state.feeDue)
    }

    @Test
    fun `takes a non-cash payment at the fee, once the last 4 is whole`() {
        assertTrue(nonCash.isNonCash)
        assertFalse(nonCash.copy(referenceLast4Input = "K9X").canCollect)

        val whole = nonCash.copy(referenceLast4Input = "K9X2")

        assertTrue(whole.canCollect)
        assertNull(whole.change)
        assertFalse(whole.isShortTender)
        assertEquals(ExitPayment.NonCash(BigDecimal("1200.00"), "dest-1", "K9X2", null), whole.payment)
    }

    @Test
    fun `holds a full reference to the last 4`() {
        val mismatch = nonCash.copy(referenceLast4Input = "K9X2", referenceInput = "1029-3847-K9X1")

        assertTrue(mismatch.isReferenceMismatch)
        assertFalse(mismatch.canCollect)

        val matching = mismatch.copy(referenceInput = " 1029 3847 k9x2 ")

        assertFalse(matching.isReferenceMismatch)
        assertEquals("1029 3847 k9x2", (matching.payment as ExitPayment.NonCash).reference)
    }

    @Test
    fun `offers no non-cash payment on a free exit or with nowhere to send it`() {
        val free = nonCash.copy(quote = quote.copy(feeAmount = BigDecimal.ZERO), cashInput = "0")

        assertFalse(free.canPayNonCash)
        assertFalse(free.isNonCash)
        assertEquals(ExitPayment.Cash(BigDecimal("0")), free.payment)

        val nowhere = ExitUiState(isLoadingQuote = false, quote = board, destinations = emptyList(), cashInput = "1200")

        assertFalse(nowhere.canPayNonCash)
        assertEquals(ExitPayment.Cash(BigDecimal("1200")), nowhere.payment)
    }
}
