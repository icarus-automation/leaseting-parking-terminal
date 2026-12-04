package com.leaseting.parkingterminal.ui.entry

import com.leaseting.parkingterminal.ui.FakeGate
import com.leaseting.parkingterminal.ui.FakeGate.Companion.CATALOG_JSON
import com.leaseting.parkingterminal.ui.FakeGate.Companion.PASS_ID
import com.leaseting.parkingterminal.ui.FakeGate.Companion.sessionJson
import com.leaseting.parkingterminal.ui.print.PrintState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/**
 * Who goes in on a pass and who goes in paying.
 *
 * The API decides that and these tests fake its answers. What is pinned is that
 * a pass is shown before anything is recorded, that only a valid one reaches the
 * stay, and that typing a plate works whatever a card did.
 */
class EntryViewModelTest {

    @get:Rule
    val gate = FakeGate()

    // --- Typed plates

    @Test
    fun `a valid pass is shown first, then recorded on the pass`() = runTest {
        val viewModel = viewModel()
        gate.respond(plateCheck("valid"))
        viewModel.type("ABC 1234")

        viewModel.onSubmit()

        val found = viewModel.uiState.first { it.pass != null }
        assertTrue(found.pass!!.isValid)
        assertEquals("Maria Santos", found.pass.holderName)
        assertNull(found.recorded)
        assertEquals("/api/v1/parking-passes/plate-check", gate.takeRequest().requestUrl!!.encodedPath)

        gate.respond(sessionJson(passId = PASS_ID))
        viewModel.onSubmit()

        val recorded = viewModel.awaitStub()
        assertEquals(PASS_ID, recorded.recorded!!.passId)
        assertTrue(gate.takeRequest().body.readUtf8().contains("\"passId\":\"$PASS_ID\""))
        assertTrue(gate.printer.stubs.single().isMonthlyPass)
    }

    @Test
    fun `a lapsed pass shows its date and goes in as a paid entry`() = runTest {
        val viewModel = viewModel()
        gate.respond(plateCheck("lapsed", paidUntil = "2026-10-31"))
        viewModel.type("ABC 1234")

        viewModel.onSubmit()

        val found = viewModel.uiState.first { it.pass != null }
        assertFalse(found.pass!!.isValid)
        assertEquals(LocalDate.of(2026, 10, 31), found.pass.paidUntil)
        gate.takeRequest()

        gate.respond(sessionJson())
        viewModel.onSubmit()

        viewModel.awaitStub()
        assertFalse(gate.takeRequest().body.readUtf8().contains("passId"))
        assertFalse(gate.printer.stubs.single().isMonthlyPass)
    }

    @Test
    fun `a plate with no pass is checked and recorded on one press`() = runTest {
        val viewModel = viewModel()
        gate.respond(NO_PASS)
        gate.respond(sessionJson())
        viewModel.type("NEW 5678")

        viewModel.onSubmit()

        viewModel.awaitStub()
        val check = gate.takeRequest().requestUrl!!
        assertEquals("/api/v1/parking-passes/plate-check", check.encodedPath)
        assertEquals("NEW 5678", check.queryParameter("plate"))
        val entry = gate.takeRequest()
        assertEquals("/api/v1/parking/sessions", entry.path)
        assertFalse(entry.body.readUtf8().contains("passId"))
        assertFalse(gate.printer.stubs.single().isMonthlyPass)
    }

    @Test
    fun `a failed check records nothing until the guard says to`() = runTest {
        val viewModel = viewModel()
        gate.refuse(500, "Internal server error")
        viewModel.type("ABC 1234")

        viewModel.onSubmit()

        val failed = viewModel.uiState.first { it.failure != null }
        assertNull(failed.recorded)
        assertTrue(failed.canRecordAsPaid)
        gate.takeRequest()

        gate.respond(sessionJson())
        viewModel.onRecordAsPaid()

        viewModel.awaitStub()
        val entry = gate.takeRequest()
        assertEquals("/api/v1/parking/sessions", entry.path)
        assertFalse(entry.body.readUtf8().contains("passId"))
    }

    @Test
    fun `a pass the API then refuses can still go in as paid`() = runTest {
        val viewModel = viewModel()
        gate.respond(plateCheck("valid"))
        viewModel.type("ABC 1234")
        viewModel.onSubmit()
        viewModel.uiState.first { it.pass != null }
        gate.takeRequest()

        gate.refuse(409, "This pass has lapsed.")
        viewModel.onSubmit()

        val refused = viewModel.uiState.first { it.failure != null }
        assertEquals("This pass has lapsed.", refused.failure!!.message)
        assertTrue(refused.canRecordAsPaid)
        assertNull(refused.recorded)
        gate.takeRequest()

        gate.respond(sessionJson())
        viewModel.onRecordAsPaid()

        viewModel.awaitStub()
        assertFalse(gate.takeRequest().body.readUtf8().contains("passId"))
    }

    // --- Cards

    @Test
    fun `a valid card shows its pass to check, then goes in on confirm`() = runTest {
        val viewModel = viewModel()
        gate.respond(cardCheck("valid"))

        gate.cardReader.tap(CARD_UID)

        val found = viewModel.uiState.first { it.pass != null }
        assertEquals("ABC 1234", found.plateNumber)
        assertEquals("ABC 1234", found.pass!!.plateNumber)
        assertEquals("Maria Santos", found.pass.holderName)
        assertEquals(LocalDate.of(2026, 12, 31), found.pass.paidUntil)
        assertNull(found.recorded)
        assertEquals(CARD_UID, gate.takeRequest().requestUrl!!.queryParameter("cardUid"))

        gate.respond(sessionJson(passId = PASS_ID))
        viewModel.onSubmit()

        viewModel.awaitStub()
        val body = gate.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"passId\":\"$PASS_ID\""))
        assertTrue(body.contains("\"plateNumber\":\"ABC 1234\""))
        assertTrue(gate.printer.stubs.single().isMonthlyPass)
    }

    @Test
    fun `a lapsed card goes in as a paid entry`() = runTest {
        val viewModel = viewModel()
        gate.respond(cardCheck("lapsed"))
        gate.cardReader.tap(CARD_UID)
        assertFalse(viewModel.uiState.first { it.pass != null }.pass!!.isValid)
        gate.takeRequest()

        gate.respond(sessionJson())
        viewModel.onSubmit()

        viewModel.awaitStub()
        assertFalse(gate.takeRequest().body.readUtf8().contains("passId"))
    }

    @Test
    fun `an unknown card says so and leaves the plate to be typed`() = runTest {
        val viewModel = viewModel()
        gate.respond(NO_PASS)

        gate.cardReader.tap(CARD_UID)

        val unknown = viewModel.uiState.first { it.isCardNotLinked }
        assertNull(unknown.pass)
        gate.takeRequest()

        gate.respond(NO_PASS)
        gate.respond(sessionJson())
        viewModel.type("NEW 5678")
        assertFalse(viewModel.uiState.value.isCardNotLinked)
        viewModel.onSubmit()

        assertNotNull(viewModel.awaitStub().recorded)
    }

    @Test
    fun `an unknown card does not leave the last card's plate behind`() = runTest {
        val viewModel = viewModel()
        gate.respond(cardCheck("valid"))
        gate.cardReader.tap(CARD_UID)
        viewModel.uiState.first { it.pass != null }

        gate.respond(NO_PASS)
        gate.cardReader.tap("11223344")

        val unknown = viewModel.uiState.first { it.isCardNotLinked }
        assertEquals("", unknown.plateNumber)
        assertFalse(unknown.canSubmit)
    }

    @Test
    fun `typing over a card's plate drops the pass and checks the new one`() = runTest {
        val viewModel = viewModel()
        gate.respond(cardCheck("valid"))
        gate.cardReader.tap(CARD_UID)
        viewModel.uiState.first { it.pass != null }
        gate.takeRequest()

        viewModel.type("XYZ 9999")
        assertNull(viewModel.uiState.value.pass)

        gate.respond(NO_PASS)
        gate.respond(sessionJson())
        viewModel.onSubmit()

        viewModel.awaitStub()
        assertEquals("XYZ 9999", gate.takeRequest().requestUrl!!.queryParameter("plate"))
        assertFalse(gate.takeRequest().body.readUtf8().contains("passId"))
    }

    // --- Link card

    @Test
    fun `link card is hidden without the permission`() = runTest {
        val viewModel = viewModel(permissions = arrayOf("parking_passes:sell"))
        viewModel.findPassByPlate()

        assertFalse(viewModel.uiState.value.canLinkCard)

        viewModel.onLinkCard()
        assertEquals(CardLinkState.Idle, viewModel.uiState.value.cardLink)
    }

    @Test
    fun `link card shows only on a pass found by plate`() = runTest {
        val viewModel = viewModel(permissions = arrayOf(ADMINISTER))
        assertFalse(viewModel.uiState.value.canLinkCard)

        gate.respond(cardCheck("valid"))
        gate.cardReader.tap(CARD_UID)
        viewModel.uiState.first { it.pass != null }
        assertFalse(viewModel.uiState.value.canLinkCard)

        viewModel.type("ABC 1234")
        viewModel.findPassByPlate()
        assertTrue(viewModel.uiState.value.canLinkCard)
    }

    @Test
    fun `the card tapped after link card goes on the pass`() = runTest {
        val viewModel = viewModel(permissions = arrayOf(ADMINISTER))
        viewModel.findPassByPlate()
        gate.takeRequest()

        viewModel.onLinkCard()
        gate.respond("""{"passId":"$PASS_ID","cardUid":"$CARD_UID"}""")
        gate.cardReader.tap(CARD_UID)

        viewModel.uiState.first { it.cardLink == CardLinkState.Linked }
        val request = gate.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/parking-passes/$PASS_ID/card", request.path)
        assertEquals("""{"cardUid":"$CARD_UID"}""", request.body.readUtf8())
    }

    @Test
    fun `a card the API will not link leaves the pass waiting for another`() = runTest {
        val viewModel = viewModel(permissions = arrayOf(ADMINISTER))
        viewModel.findPassByPlate()

        viewModel.onLinkCard()
        gate.refuse(409, "This card is already on another pass.")
        gate.cardReader.tap(CARD_UID)

        val refused = viewModel.uiState.first { it.failure != null }
        assertEquals("This card is already on another pass.", refused.failure!!.message)
        assertEquals(CardLinkState.AwaitingTap, refused.cardLink)
    }

    @Test
    fun `a card tapped while the stub is showing changes nothing`() = runTest {
        val viewModel = viewModel()
        gate.respond(NO_PASS)
        gate.respond(sessionJson())
        viewModel.type("NEW 5678")
        viewModel.onSubmit()
        viewModel.awaitStub()
        val requests = gate.requestCount

        gate.cardReader.tap(CARD_UID)

        assertFalse(viewModel.uiState.value.isCheckingCard)
        assertEquals(requests, gate.requestCount)
    }

    private suspend fun viewModel(permissions: Array<String> = emptyArray()): EntryViewModel {
        gate.open()
        gate.respond(CATALOG_JSON)
        val viewModel = EntryViewModel(
            parkingRepository = gate.repository,
            authRepository = gate.signedIn(*permissions),
            stubPrinter = gate.printer,
            cardReader = gate.cardReader,
        )
        viewModel.uiState.first { !it.isLoadingVehicleTypes }
        gate.takeRequest()
        return viewModel
    }

    /** Recorded, and its stub handed to the printer. */
    private suspend fun EntryViewModel.awaitStub(): EntryUiState =
        uiState.first { it.recorded != null && it.printState == PrintState.Sent }

    private fun EntryViewModel.type(plate: String) = onPlateChange(plate)

    private suspend fun EntryViewModel.findPassByPlate() {
        gate.respond(plateCheck("valid"))
        type("ABC 1234")
        onSubmit()
        uiState.first { it.pass != null }
    }

    private fun plateCheck(reason: String, paidUntil: String = "2026-12-31") = """
        {
          "plateKey": "ABC1234",
          "reason": "$reason",
          "valid": ${reason == "valid"},
          "passId": "$PASS_ID",
          "holderName": "Maria Santos",
          "paidUntil": "$paidUntil"
        }
    """

    private fun cardCheck(reason: String) = """
        {
          "cardUid": "$CARD_UID",
          "reason": "$reason",
          "valid": ${reason == "valid"},
          "passId": "$PASS_ID",
          "plateDisplay": "ABC 1234",
          "holderName": "Maria Santos",
          "paidUntil": "2026-12-31"
        }
    """

    private companion object {
        const val ADMINISTER = "parking_passes:administer"
        const val CARD_UID = "490FA779"
        const val NO_PASS = """
            {
              "reason": "none",
              "valid": false,
              "passId": null,
              "holderName": null,
              "paidUntil": null
            }
        """
    }
}
