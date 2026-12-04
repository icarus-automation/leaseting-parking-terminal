package com.leaseting.parkingterminal.ui.shift

import com.leaseting.parkingterminal.domain.parking.ParkingRepository
import com.leaseting.parkingterminal.domain.parking.ParkingResult
import com.leaseting.parkingterminal.domain.parking.ParkingShift
import com.leaseting.parkingterminal.ui.FakeGate
import com.leaseting.parkingterminal.ui.FakeGate.Companion.CATALOG_JSON
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * What the terminal asks for the moment a guard's session appears, at sign-in
 * or on a cold start with a stored one.
 */
class ShiftHostViewModelTest {

    @get:Rule
    val gate = FakeGate()

    @Test
    fun `reads the catalog while the shift is still being checked`() = runTest {
        gate.open()
        val repository = ShiftCheckInFlight(gate.repository)
        // A catalog already in memory, which the new session reads again anyway.
        gate.respond(CATALOG_JSON)
        repository.loadCatalog()
        gate.takeRequest()
        val viewModel = ShiftHostViewModel(repository)

        gate.respond(CATALOG_JSON)
        viewModel.refresh()

        // The shift question is still open, and the catalog has been asked for.
        assertEquals("/api/v1/parking/catalog", gate.takeRequest().path)
        assertFalse(viewModel.hasCheckedShift.value)

        repository.answerShift()
        assertTrue(viewModel.hasCheckedShift.value)
    }

    /** The real gate, with a shift check that waits to be answered. */
    private class ShiftCheckInFlight(
        delegate: ParkingRepository,
    ) : ParkingRepository by delegate {
        private val answer = CompletableDeferred<Unit>()

        override suspend fun refreshShift(): ParkingResult<ParkingShift?> {
            answer.await()
            return ParkingResult.Success(null)
        }

        fun answerShift() {
            answer.complete(Unit)
        }
    }
}
