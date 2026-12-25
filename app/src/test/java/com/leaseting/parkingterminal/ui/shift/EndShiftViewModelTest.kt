package com.leaseting.parkingterminal.ui.shift

import com.leaseting.parkingterminal.ui.FakeGate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal

/**
 * Submitting the count. It cannot be taken back, so nothing reaches the API
 * until the guard has confirmed the figures.
 */
class EndShiftViewModelTest {

    @get:Rule
    val gate = FakeGate()

    @Test
    fun `asks before submitting, with the counted cash and its variance`() = runTest {
        val viewModel = countedShift("1830")

        viewModel.onSubmit()

        val asking = viewModel.uiState.value
        assertTrue(asking.isConfirming)
        assertEquals(BigDecimal("1830"), asking.declaredCash)
        assertEquals(BigDecimal("-20.00"), asking.variance)
        assertFalse(asking.isSubmitting)
        assertEquals(REQUESTS_BEFORE_SUBMIT, gate.requestCount)
    }

    @Test
    fun `submits once confirmed`() = runTest {
        val viewModel = countedShift("1830")
        gate.respond(DECLARED_JSON)

        viewModel.onSubmit()
        viewModel.onSubmitConfirmed()

        val declared = viewModel.uiState.first { it.declared != null }
        assertFalse(declared.isConfirming)
        assertTrue(gate.takeRequest().path.orEmpty().endsWith("/shifts/shift-1/declare"))
    }

    @Test
    fun `sends nothing when the guard goes back to the count`() = runTest {
        val viewModel = countedShift("1830")

        viewModel.onSubmit()
        viewModel.onSubmitCancelled()
        // A second tap on a dialog that is already closing.
        viewModel.onSubmitConfirmed()

        assertFalse(viewModel.uiState.value.isConfirming)
        assertEquals("1830", viewModel.uiState.value.declaredInput)
        assertEquals(REQUESTS_BEFORE_SUBMIT, gate.requestCount)
    }

    @Test
    fun `has nothing to confirm without a count`() = runTest {
        val viewModel = countedShift("")

        viewModel.onSubmit()

        assertFalse(viewModel.uiState.value.isConfirming)
    }

    /** A loaded shift expecting 1,850.00 in the drawer, with [counted] typed in. */
    private suspend fun countedShift(counted: String): EndShiftViewModel {
        gate.open()
        gate.respond(SUMMARY_JSON)
        val viewModel = EndShiftViewModel(gate.repository)
        viewModel.uiState.first { !it.isLoading }
        gate.takeRequest()
        viewModel.onDeclaredChange(counted)
        return viewModel
    }

    private companion object {
        /** The shift, then its summary. */
        const val REQUESTS_BEFORE_SUBMIT = 2

        const val SUMMARY_JSON = """
            {
              "shiftId": "shift-1",
              "entryCount": 24,
              "paidExitCount": 19,
              "expectedCash": "1850.00"
            }
        """

        const val DECLARED_JSON = """
            {
              "id": "shift-1",
              "status": "DECLARED",
              "openedAt": "2026-11-30T00:00:00.000Z",
              "terminalId": "term-1",
              "terminalName": "Basement Gate",
              "propertyId": "prop-1",
              "propertyName": "Chugasco",
              "expectedCash": "1850.00",
              "declaredCash": "1830.00"
            }
        """
    }
}
