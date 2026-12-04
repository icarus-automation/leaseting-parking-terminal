package com.leaseting.parkingterminal.ui.find

import com.leaseting.parkingterminal.ui.FakeGate
import com.leaseting.parkingterminal.ui.FakeGate.Companion.sessionJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * When the in-park list is asked for. Time here is the test scheduler's, so a
 * debounce shows up as time that passed before the answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FindVehicleViewModelTest {

    @get:Rule
    val gate = FakeGate()

    @Test
    fun `asks for the vehicles in the park the moment the screen opens`() = runTest {
        gate.open()
        gate.respond("[${sessionJson()}]")

        val viewModel = FindVehicleViewModel(gate.repository)

        val loaded = viewModel.uiState.first { !it.isLoading }
        assertEquals(1, loaded.sessions.size)
        // An empty box has nothing to debounce.
        assertEquals(0L, currentTime)
        assertTrue(gate.takeRequest().path.orEmpty().contains("terminalId=term-1"))
    }

    @Test
    fun `searches a typed plate once the guard stops typing`() = runTest {
        gate.open()
        gate.respond("[]")
        val viewModel = FindVehicleViewModel(gate.repository)
        viewModel.uiState.first { !it.isLoading }
        gate.takeRequest()

        gate.respond("[${sessionJson()}]")
        val typingStarted = currentTime
        viewModel.onPlateQueryChange("A")
        viewModel.onPlateQueryChange("AB")
        viewModel.onPlateQueryChange("ABC")

        val searched = viewModel.uiState.first { it.sessions.isNotEmpty() }
        assertEquals(1, searched.sessions.size)
        assertEquals(SEARCH_DEBOUNCE_MS, currentTime - typingStarted)
        // One request for the whole plate, not one per keystroke.
        assertTrue(gate.takeRequest().path.orEmpty().contains("plate=ABC"))
        assertEquals(REQUESTS_BEFORE_TYPING + 1, gate.requestCount)
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 300L

        /** The shift, then the whole list. */
        const val REQUESTS_BEFORE_TYPING = 2
    }
}
