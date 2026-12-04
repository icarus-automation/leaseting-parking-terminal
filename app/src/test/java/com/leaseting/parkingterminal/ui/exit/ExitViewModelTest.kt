package com.leaseting.parkingterminal.ui.exit

import com.leaseting.parkingterminal.ui.FakeGate
import com.leaseting.parkingterminal.ui.FakeGate.Companion.PASS_ID
import com.leaseting.parkingterminal.ui.FakeGate.Companion.quoted
import com.leaseting.parkingterminal.ui.FakeGate.Companion.sessionJson
import com.leaseting.parkingterminal.ui.print.PrintState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal

/**
 * Collecting against the API's quote.
 *
 * An exit takes no cash only when the API says both things: the stay is on a
 * pass, and it costs nothing. Either one alone is the normal fee flow. Otherwise
 * the guard charges the best rate or a plan the API quoted beside it, and takes
 * cash or a payment sent to one of the property's destinations.
 */
class ExitViewModelTest {

    @get:Rule
    val gate = FakeGate()

    @Test
    fun `a pass stay with no fee closes with no cash`() = runTest {
        val viewModel = viewModel(quote(fee = "0.00", passId = PASS_ID))

        assertTrue(viewModel.uiState.value.isPassExit)
        assertTrue(viewModel.uiState.value.canCollect)

        gate.respond(sessionJson(passId = PASS_ID, status = "PAID", fee = "0.00"))
        viewModel.onCollect()

        val closed = viewModel.uiState.first { it.printState == PrintState.Sent }
        assertTrue(closed.paid!!.isCoveredByPass)
        val exit = gate.takeRequest()
        assertEquals("/api/v1/parking/sessions/sess-1/exit", exit.path)
        assertEquals("""{"shiftId":"shift-1","amountTendered":"0"}""", exit.body.readUtf8())
        assertTrue(gate.printer.receipts.single().isMonthlyPass)
    }

    @Test
    fun `a pass stay the API charges for is collected as usual`() = runTest {
        val viewModel = viewModel(quote(fee = "150.00", passId = PASS_ID), destinations = NO_DESTINATIONS)

        assertFalse(viewModel.uiState.value.isPassExit)

        viewModel.onCashChange("100")
        assertFalse(viewModel.uiState.value.canCollect)
    }

    @Test
    fun `a free exit without a pass is not a pass exit`() = runTest {
        val viewModel = viewModel(quote(fee = "0.00", passId = null))

        assertFalse(viewModel.uiState.value.isPassExit)
        assertTrue(viewModel.uiState.value.canCollect)
    }

    @Test
    fun `a pass that stopped covering the stay brings the fee flow back`() = runTest {
        val viewModel = viewModel(quote(fee = "0.00", passId = PASS_ID))

        gate.refuse(400, "Cash tendered is less than the 150.00 fee")
        gate.respond(quote(fee = "150.00", passId = PASS_ID))
        gate.respond(NO_DESTINATIONS)
        viewModel.onCollect()

        val repriced = viewModel.uiState.first { !it.isPassExit && !it.isLoadingQuote }
        assertEquals("150.00", repriced.cashInput)
        assertEquals("Cash tendered is less than the 150.00 fee", repriced.failure!!.message)
    }

    @Test
    fun `staying on the best rate sends no plan, the body every API accepts`() = runTest {
        val viewModel = viewModel(BEST_RATE_QUOTE, destinations = NO_DESTINATIONS)

        assertEquals("Daily", viewModel.uiState.value.chargedPlanName)
        assertEquals("1200.00", viewModel.uiState.value.cashInput)

        gate.respond(paidJson(plan = "Daily", fee = "1200.00"))
        viewModel.onCollect()

        viewModel.uiState.first { it.printState == PrintState.Sent }
        assertEquals("""{"shiftId":"shift-1","amountTendered":"1200.00"}""", gate.takeRequest().body.readUtf8())
        assertEquals("Daily", gate.printer.receipts.single().ratePlanName)
    }

    @Test
    fun `switching plans charges the chosen plan and sends it`() = runTest {
        val viewModel = viewModel(BEST_RATE_QUOTE, destinations = NO_DESTINATIONS)

        viewModel.onPlanSelected("plan-hourly")

        val switched = viewModel.uiState.value
        assertEquals("Hourly", switched.chargedPlanName)
        assertEquals(BigDecimal("3500.00"), switched.feeDue)
        // The exact-money preset follows the plan; it was never typed.
        assertEquals("3500.00", switched.cashInput)

        gate.respond(paidJson(plan = "Hourly", fee = "3500.00"))
        viewModel.onCollect()

        viewModel.uiState.first { it.printState == PrintState.Sent }
        assertEquals(
            """{"shiftId":"shift-1","amountTendered":"3500.00","ratePlanId":"plan-hourly"}""",
            gate.takeRequest().body.readUtf8(),
        )
        val receipt = gate.printer.receipts.single()
        assertEquals("Hourly", receipt.ratePlanName)
        assertNull(receipt.paidTo)
    }

    @Test
    fun `cash the guard typed stays when the plan changes`() = runTest {
        val viewModel = viewModel(BEST_RATE_QUOTE, destinations = NO_DESTINATIONS)

        viewModel.onCashChange("5000")
        viewModel.onPlanSelected("plan-hourly")

        assertEquals("5000", viewModel.uiState.value.cashInput)
        assertEquals(BigDecimal("1500.00"), viewModel.uiState.value.change)
    }

    @Test
    fun `a non-cash exit sends the destination and the last 4, and prints them`() = runTest {
        val viewModel = viewModel(BEST_RATE_QUOTE, destinations = GCASH)

        viewModel.onPaymentSelected("dest-1")
        assertFalse(viewModel.uiState.value.canCollect)
        viewModel.onReferenceLast4Change("k9-x2z")
        assertEquals("K9X2", viewModel.uiState.value.referenceLast4Input)
        assertTrue(viewModel.uiState.value.canCollect)

        gate.respond(paidJson(plan = "Daily", fee = "1200.00", nonCash = true))
        viewModel.onCollect()

        viewModel.uiState.first { it.printState == PrintState.Sent }
        assertEquals(
            """{"shiftId":"shift-1","amountTendered":"1200.00","method":"ONLINE",""" +
                """"destinationId":"dest-1","referenceLast4":"K9X2"}""",
            gate.takeRequest().body.readUtf8(),
        )
        val receipt = gate.printer.receipts.single()
        assertEquals("GCash 0917", receipt.paidTo)
        assertEquals("K9X2", receipt.referenceLast4)
    }

    @Test
    fun `a non-cash amount the API no longer matches is quoted again, keeping the reference`() = runTest {
        val viewModel = viewModel(BEST_RATE_QUOTE, destinations = GCASH)
        viewModel.onPaymentSelected("dest-1")
        viewModel.onReferenceLast4Change("K9X2")
        val refusal = "The fee is now 1600.00, not the 1200.00 entered. Check the amount received and try again."

        gate.refuse(400, refusal)
        gate.respond(BEST_RATE_QUOTE.replace("1200.00", "1600.00"))
        viewModel.onCollect()

        val requoted = viewModel.uiState.first { it.feeDue == BigDecimal("1600.00") }
        assertTrue(requoted.isNonCash)
        assertEquals("K9X2", requoted.referenceLast4)
        assertFalse(requoted.isLoadingQuote)
        assertEquals(refusal, requoted.failure!!.message)
        assertEquals("/api/v1/parking/sessions/sess-1/exit", gate.takeRequest().path)
        assertEquals("/api/v1/parking/sessions/sess-1/fee-preview", gate.takeRequest().path)
    }

    @Test
    fun `cash still works when the destinations cannot be read`() = runTest {
        gate.open()
        gate.respond(BEST_RATE_QUOTE)
        gate.refuse(500, "Internal server error")
        val viewModel = newViewModel()

        val state = viewModel.uiState.first { it.destinationsFailed }
        assertFalse(state.canPayNonCash)
        assertTrue(state.canCollect)
    }

    private suspend fun viewModel(quote: String, destinations: String? = null): ExitViewModel {
        gate.open()
        gate.respond(quote)
        destinations?.let { gate.respond(it) }
        val viewModel = newViewModel()
        viewModel.uiState.first { it.quote != null }
        gate.takeRequest()
        if (destinations != null) {
            viewModel.uiState.first { it.destinations != null }
            assertEquals("/api/v1/parking/shifts/shift-1/payment-destinations", gate.takeRequest().path)
        }
        return viewModel
    }

    private fun newViewModel() = ExitViewModel(
        sessionId = "sess-1",
        parkingRepository = gate.repository,
        authRepository = gate.signedIn(),
        stubPrinter = gate.printer,
    )

    private fun paidJson(plan: String, fee: String, nonCash: Boolean = false) = """
        {
          "id": "sess-1",
          "ticketCode": "A3KD9MPQ",
          "plateNumber": "ABC 1234",
          "status": "PAID",
          "entryAt": "2026-11-27T00:00:00.000Z",
          "exitAt": "2026-11-29T22:00:00.000Z",
          "terminalName": "Basement Gate",
          "vehicleTypeName": "Car",
          "ratePlanName": "$plan",
          "feeAmount": "$fee",
          "amountTendered": "$fee",
          "changeGiven": "0.00",
          "entryAttendantDisplayName": "Ana Reyes",
          "exitAttendantDisplayName": "Ana Reyes",
          "paymentMethod": "${if (nonCash) "ONLINE" else "CASH"}",
          "paymentDestinationName": ${(if (nonCash) "GCash 0917" else null).quoted()},
          "paymentReferenceLast4": ${(if (nonCash) "K9X2" else null).quoted()}
        }
    """

    private fun quote(fee: String, passId: String?) = """
        {
          "sessionId": "sess-1",
          "ticketCode": "A3KD9MPQ",
          "plateNumber": "ABC 1234",
          "vehicleTypeName": "Car",
          "entryAt": "2026-11-30T01:20:00.000Z",
          "quotedAt": "2026-11-30T09:45:00.000Z",
          "stayMinutes": 505,
          "billedMinutes": 0,
          "graceMinutes": 0,
          "ratePlanName": null,
          "feeAmount": "$fee",
          "passId": ${passId.quoted()}
        }
    """

    private companion object {
        const val NO_DESTINATIONS = "[]"

        const val GCASH = """[{"id":"dest-1","displayName":"GCash 0917","type":"EWALLET","providerName":"GCash"}]"""

        /** A 70-hour stay: Daily is the best rate, and two dearer plans are quoted. */
        const val BEST_RATE_QUOTE = """
            {
              "sessionId": "sess-1",
              "ticketCode": "A3KD9MPQ",
              "plateNumber": "ABC 1234",
              "vehicleTypeName": "Car",
              "entryAt": "2026-11-27T00:00:00.000Z",
              "quotedAt": "2026-11-29T22:00:00.000Z",
              "stayMinutes": 4200,
              "billedMinutes": 4320,
              "graceMinutes": 0,
              "ratePlanId": "plan-daily",
              "ratePlanName": "Daily",
              "feeAmount": "1200.00",
              "bestRate": { "ratePlanId": "plan-daily", "ratePlanName": "Daily", "feeAmount": "1200.00" },
              "quotes": [
                { "ratePlanId": "plan-daily", "ratePlanName": "Daily", "feeAmount": "1200.00" },
                { "ratePlanId": "plan-weekly", "ratePlanName": "Every 7 days", "feeAmount": "2000.00" },
                { "ratePlanId": "plan-hourly", "ratePlanName": "Hourly", "feeAmount": "3500.00" }
              ],
              "ratePlanOverridden": false,
              "passId": null
            }
        """
    }
}
