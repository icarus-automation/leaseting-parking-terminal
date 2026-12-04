package com.leaseting.parkingterminal.ui.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.leaseting.parkingterminal.domain.auth.AuthRepository
import com.leaseting.parkingterminal.domain.auth.SessionState
import com.leaseting.parkingterminal.domain.card.CardReader
import com.leaseting.parkingterminal.domain.parking.ParkingFailure
import com.leaseting.parkingterminal.domain.parking.ParkingPass
import com.leaseting.parkingterminal.domain.parking.ParkingRepository
import com.leaseting.parkingterminal.domain.parking.ParkingResult
import com.leaseting.parkingterminal.domain.parking.ParkingSession
import com.leaseting.parkingterminal.domain.parking.ShiftState
import com.leaseting.parkingterminal.domain.parking.VehicleType
import com.leaseting.parkingterminal.domain.printing.EntryStub
import com.leaseting.parkingterminal.domain.printing.StubPrinter
import com.leaseting.parkingterminal.ui.appContainer
import com.leaseting.parkingterminal.ui.format.formatTime
import com.leaseting.parkingterminal.ui.print.PrintState
import com.leaseting.parkingterminal.ui.print.toPrintState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class EntryUiState(
    val isLoadingVehicleTypes: Boolean = true,
    val vehicleTypes: List<VehicleType> = emptyList(),
    val selectedVehicleTypeId: String? = null,
    val plateNumber: String = "",
    val isSubmitting: Boolean = false,
    val isCardReaderReady: Boolean = false,
    val isCheckingCard: Boolean = false,
    /** The tapped card is on no pass. The guard types the plate instead. */
    val isCardNotLinked: Boolean = false,
    /** The pass behind [plateNumber]. Shown before anything is recorded. */
    val pass: ParkingPass? = null,
    val isPassFromCard: Boolean = false,
    /**
     * The API would not check the plate, or would not take the pass it had just
     * called valid. The guard may record a paid stay rather than hold the lane.
     */
    val canRecordAsPaid: Boolean = false,
    val canAdministerPasses: Boolean = false,
    val cardLink: CardLinkState = CardLinkState.Idle,
    /** Set once the stay exists in leaseting-api. The screen switches to the stub. */
    val recorded: ParkingSession? = null,
    val printState: PrintState = PrintState.Idle,
    val failure: ParkingResult.Failure? = null,
) {
    val canSubmit: Boolean
        get() = !isSubmitting &&
            recorded == null &&
            selectedVehicleTypeId != null &&
            plateNumber.isNotBlank()

    val canLinkCard: Boolean
        get() = canAdministerPasses && pass != null && !isPassFromCard
}

/** Putting a card on the pass a plate found. */
enum class CardLinkState { Idle, AwaitingTap, Linking, Linked }

/** Drops everything a plate or card lookup put on the form. */
private fun EntryUiState.withoutPass() = copy(
    isCheckingCard = false,
    isCardNotLinked = false,
    pass = null,
    isPassFromCard = false,
    canRecordAsPaid = false,
    cardLink = CardLinkState.Idle,
)

/**
 * Recording an arrival, then printing the stub for it.
 *
 * Those are two steps on purpose. The stay is the row in leaseting-api; the
 * stub is paper. A jammed printer must not turn a vehicle away or, worse, let
 * one in with no record, so the entry is recorded first and the print is
 * offered — and re-offered — afterwards.
 *
 * A plate is checked for a monthly pass before the stay is created, and a tapped
 * card is looked up for one. A pass either finds is shown first and recorded on
 * the next press. Whether it is valid is the API's answer, never worked out here.
 */
class EntryViewModel(
    private val parkingRepository: ParkingRepository,
    private val authRepository: AuthRepository,
    private val stubPrinter: StubPrinter,
    cardReader: CardReader,
) : ViewModel() {

    private val _uiState = MutableStateFlow(EntryUiState())
    val uiState: StateFlow<EntryUiState> = _uiState.asStateFlow()

    /** Cancelled by typing: a slow lookup must not overwrite the guard's plate. */
    private var cardLookup: Job? = null

    init {
        val signedIn = (authRepository.sessionState.value as? SessionState.SignedIn)?.attendant
        _uiState.update { it.copy(canAdministerPasses = signedIn?.canAdministerPasses == true) }

        loadVehicleTypes()
        viewModelScope.launch {
            cardReader.isReady.collect { ready ->
                _uiState.update { it.copy(isCardReaderReady = ready) }
            }
        }
        viewModelScope.launch { cardReader.taps.collect(::onCardTapped) }
    }

    fun loadVehicleTypes() {
        _uiState.update { it.copy(isLoadingVehicleTypes = true) }
        viewModelScope.launch {
            when (val result = parkingRepository.loadCatalog()) {
                is ParkingResult.Success -> {
                    val types = result.value.selectableVehicleTypes
                    _uiState.update {
                        it.copy(
                            isLoadingVehicleTypes = false,
                            vehicleTypes = types,
                            selectedVehicleTypeId = it.selectedVehicleTypeId
                                ?: types.defaultSelection()?.id,
                        )
                    }
                }

                is ParkingResult.Failure ->
                    _uiState.update { it.copy(isLoadingVehicleTypes = false, failure = result) }
            }
        }
    }

    fun onVehicleTypeSelected(vehicleTypeId: String) {
        _uiState.update { it.copy(selectedVehicleTypeId = vehicleTypeId, failure = null) }
    }

    fun onPlateChange(plateNumber: String) {
        // Upper-cased as it is typed: it is what the API stores and what the
        // guard will read back off a stub. A pass already found was for the plate
        // as it stood, so it goes.
        cardLookup?.cancel()
        _uiState.update {
            it.withoutPass().copy(plateNumber = plateNumber.uppercase(), failure = null)
        }
    }

    /** Checks the plate, or records the entry once its pass is on screen. */
    fun onSubmit() {
        val state = _uiState.value
        if (!state.canSubmit) return

        when (val pass = state.pass) {
            null -> checkPlate(state.plateNumber)
            // A lapsed pass is shown, and the stay is an ordinary paid one.
            else -> startRecording(passId = pass.id.takeIf { pass.isValid })
        }
    }

    /** The way through when the pass check itself is what failed. */
    fun onRecordAsPaid() {
        val state = _uiState.value
        if (state.canSubmit && state.canRecordAsPaid) startRecording(passId = null)
    }

    private fun checkPlate(plateNumber: String) {
        cardLookup?.cancel()
        _uiState.update { it.withoutPass().copy(isSubmitting = true, failure = null) }
        viewModelScope.launch {
            when (val result = parkingRepository.checkPlate(plateNumber)) {
                is ParkingResult.Success -> when (val pass = result.value) {
                    null -> record(passId = null)
                    else -> _uiState.update { it.copy(isSubmitting = false, pass = pass) }
                }

                is ParkingResult.Failure -> _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        failure = result,
                        canRecordAsPaid = result.reason != ParkingFailure.Unreachable,
                    )
                }
            }
        }
    }

    private fun startRecording(passId: String?) {
        cardLookup?.cancel()
        _uiState.update {
            it.copy(isSubmitting = true, isCheckingCard = false, failure = null)
        }
        viewModelScope.launch { record(passId) }
    }

    private suspend fun record(passId: String?) {
        val state = _uiState.value
        val vehicleTypeId = state.selectedVehicleTypeId ?: return

        when (
            val result = parkingRepository.recordEntry(vehicleTypeId, state.plateNumber, passId)
        ) {
            is ParkingResult.Success -> {
                _uiState.update { it.copy(isSubmitting = false, recorded = result.value) }
                printStub()
            }

            is ParkingResult.Failure -> _uiState.update {
                it.copy(
                    isSubmitting = false,
                    failure = result,
                    canRecordAsPaid = it.canRecordAsPaid ||
                        (passId != null && result.reason != ParkingFailure.Unreachable),
                )
            }
        }
    }

    private fun onCardTapped(cardUid: String) {
        val state = _uiState.value
        val pass = state.pass
        when {
            state.recorded != null || state.isSubmitting -> Unit
            state.cardLink == CardLinkState.Linking -> Unit
            state.cardLink == CardLinkState.AwaitingTap && pass != null -> linkCard(pass, cardUid)
            else -> lookUpCard(cardUid)
        }
    }

    private fun lookUpCard(cardUid: String) {
        cardLookup?.cancel()
        _uiState.update {
            it.withoutPass().copy(
                isCheckingCard = true,
                // The last card's plate must not outlive it. A typed one stays.
                plateNumber = if (it.isPassFromCard) "" else it.plateNumber,
                failure = null,
            )
        }
        cardLookup = viewModelScope.launch {
            when (val result = parkingRepository.checkCard(cardUid)) {
                is ParkingResult.Success -> _uiState.update {
                    when (val pass = result.value) {
                        null -> it.copy(isCheckingCard = false, isCardNotLinked = true)
                        else -> it.copy(
                            isCheckingCard = false,
                            pass = pass,
                            isPassFromCard = true,
                            plateNumber = pass.plateNumber,
                        )
                    }
                }

                is ParkingResult.Failure ->
                    _uiState.update { it.copy(isCheckingCard = false, failure = result) }
            }
        }
    }

    /** The next card tapped goes on the pass instead of being looked up. */
    fun onLinkCard() {
        _uiState.update {
            if (it.canLinkCard) it.copy(cardLink = CardLinkState.AwaitingTap) else it
        }
    }

    fun onCancelLinkCard() {
        _uiState.update { it.copy(cardLink = CardLinkState.Idle) }
    }

    private fun linkCard(pass: ParkingPass, cardUid: String) {
        _uiState.update { it.copy(cardLink = CardLinkState.Linking, failure = null) }
        viewModelScope.launch {
            val result = parkingRepository.linkCard(pass.id, cardUid)
            _uiState.update {
                // The guard may have moved on to another plate by now.
                val isSamePass = it.pass?.id == pass.id
                when (result) {
                    is ParkingResult.Success ->
                        if (isSamePass) it.copy(cardLink = CardLinkState.Linked) else it

                    is ParkingResult.Failure -> it.copy(
                        failure = result,
                        cardLink = if (isSamePass) CardLinkState.AwaitingTap else it.cardLink,
                    )
                }
            }
        }
    }

    /** Also the reprint: the stub is regenerated from the recorded stay each time. */
    fun printStub() {
        val session = _uiState.value.recorded ?: return
        val shift = (parkingRepository.shiftState.value as? ShiftState.Open)?.shift ?: return
        val signedIn = (authRepository.sessionState.value as? SessionState.SignedIn)?.attendant

        _uiState.update { it.copy(printState = PrintState.Printing) }
        viewModelScope.launch {
            val result = stubPrinter.printEntryStub(
                EntryStub(
                    ticketCode = session.ticketCode,
                    plateNumber = session.plateNumber,
                    vehicleTypeName = session.vehicleTypeName,
                    propertyName = shift.propertyName,
                    terminalName = shift.terminalName,
                    entryAt = formatTime(session.entryAt),
                    // The API's own record of who booked it in. The signed-in
                    // attendant is the same person in every ordinary case, and is
                    // only reached for if a build of the API omits the field.
                    attendantName = session.entryAttendantName
                        ?: signedIn?.name.orEmpty(),
                    isMonthlyPass = session.passId != null,
                ),
            )
            _uiState.update { it.copy(printState = result.toPrintState()) }
        }
    }

    /** Clears the form for the vehicle behind this one, keeping the type selected. */
    fun onNextVehicle() {
        _uiState.update {
            it.withoutPass().copy(
                plateNumber = "",
                recorded = null,
                printState = PrintState.Idle,
                failure = null,
            )
        }
    }

    fun onFailureShown() {
        _uiState.update { it.copy(failure = null) }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val container = appContainer()
                EntryViewModel(
                    parkingRepository = container.parkingRepository,
                    authRepository = container.authRepository,
                    stubPrinter = container.stubPrinter,
                    cardReader = container.cardReader,
                )
            }
        }
    }
}

/**
 * The type a guard would otherwise tap first, every time.
 *
 * Nearly everything through the barrier is a car, so the form arrives ready for
 * one and the guard changes it for the exception. The chip stays visibly
 * selected, which is what keeps the default honest: a motorcycle priced as a car
 * is a wrong fee, and the only thing standing between that and the till is the
 * guard seeing which chip is lit.
 *
 * Matched on the name rather than a flag, because the API has no notion of a
 * default and these rows are staff-editable in the web client. An organization
 * that calls it something else gets no preselection rather than the wrong one.
 */
internal fun List<VehicleType>.defaultSelection(): VehicleType? =
    firstOrNull { it.name.trim().equals(DEFAULT_VEHICLE_TYPE_NAME, ignoreCase = true) }
        // One type is not a choice, it is the answer.
        ?: singleOrNull()

private const val DEFAULT_VEHICLE_TYPE_NAME = "Car"
