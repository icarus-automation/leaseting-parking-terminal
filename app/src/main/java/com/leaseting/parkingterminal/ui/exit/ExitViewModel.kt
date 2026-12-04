package com.leaseting.parkingterminal.ui.exit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.leaseting.parkingterminal.domain.auth.AuthRepository
import com.leaseting.parkingterminal.domain.auth.SessionState
import com.leaseting.parkingterminal.domain.parking.ExitPayment
import com.leaseting.parkingterminal.domain.parking.FeeQuote
import com.leaseting.parkingterminal.domain.parking.ParkingFailure
import com.leaseting.parkingterminal.domain.parking.ParkingRepository
import com.leaseting.parkingterminal.domain.parking.ParkingResult
import com.leaseting.parkingterminal.domain.parking.ParkingSession
import com.leaseting.parkingterminal.domain.parking.PaymentDestination
import com.leaseting.parkingterminal.domain.parking.PaymentMethod
import com.leaseting.parkingterminal.domain.parking.RateQuote
import com.leaseting.parkingterminal.domain.parking.ShiftState
import com.leaseting.parkingterminal.domain.parking.filterReferenceLast4
import com.leaseting.parkingterminal.domain.parking.referenceEndsWith
import com.leaseting.parkingterminal.domain.parking.referenceLast4OrNull
import com.leaseting.parkingterminal.domain.printing.ExitReceipt
import com.leaseting.parkingterminal.domain.printing.StubPrinter
import com.leaseting.parkingterminal.ui.appContainer
import com.leaseting.parkingterminal.ui.format.formatAmount
import com.leaseting.parkingterminal.ui.format.formatDuration
import com.leaseting.parkingterminal.ui.format.formatTime
import com.leaseting.parkingterminal.ui.print.PrintState
import com.leaseting.parkingterminal.ui.print.toPrintState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant

data class ExitUiState(
    val isLoadingQuote: Boolean = true,
    val quote: FeeQuote? = null,
    /** A quoted plan the guard switched to. Null: the best rate. */
    val selectedPlanId: String? = null,
    /** Where the payer sent the money. Null: cash. */
    val destinationId: String? = null,
    /** The property's payment destinations. Null until they have been read. */
    val destinations: List<PaymentDestination>? = null,
    /** They could not be read. Cash still works. */
    val destinationsFailed: Boolean = false,
    val cashInput: String = "",
    val referenceLast4Input: String = "",
    val referenceInput: String = "",
    val isCollecting: Boolean = false,
    /** Set once the API has taken the money. The screen switches to the receipt. */
    val paid: ParkingSession? = null,
    val printState: PrintState = PrintState.Idle,
    val failure: ParkingResult.Failure? = null,
) {
    /** A pass covers the stay, so there is no cash step. The API's call, not the guard's. */
    val isPassExit: Boolean
        get() = quote?.isCoveredByPass == true

    /**
     * The plan the guard switched to, while the quote still lists it. Null at the
     * best rate, including when the guard taps the best plan by hand.
     */
    val switchedPlan: RateQuote?
        get() {
            val current = quote ?: return null
            val planId = selectedPlanId?.takeIf { it != current.bestRate?.ratePlanId } ?: return null
            return current.quotes.firstOrNull { it.ratePlanId == planId }
        }

    /** The plans the guard can switch to, cheapest first. */
    val otherQuotes: List<RateQuote>
        get() = quote?.let { current ->
            current.quotes.filter { it.ratePlanId != current.bestRate?.ratePlanId }
        }.orEmpty()

    val chargedPlanName: String
        get() = switchedPlan?.ratePlanName ?: quote?.ratePlanName.orEmpty()

    /** What is owed under the plan being charged. Every figure here is the API's. */
    val feeDue: BigDecimal?
        get() = switchedPlan?.feeAmount ?: quote?.feeAmount

    /**
     * Non-cash needs something to collect and somewhere to send it. A free exit has
     * nothing to send, and the API records it as cash.
     */
    val canPayNonCash: Boolean
        get() = !isPassExit && (feeDue?.signum() ?: 0) > 0 && !destinations.isNullOrEmpty()

    val isNonCash: Boolean
        get() = destinationId != null && canPayNonCash

    /** Null until the box holds exactly 4 letters or digits. */
    val referenceLast4: String?
        get() = referenceLast4OrNull(referenceLast4Input)

    /** A full reference that does not end in the last 4. The API would refuse it. */
    val isReferenceMismatch: Boolean
        get() {
            val last4 = referenceLast4 ?: return false
            return referenceInput.isNotBlank() && !referenceEndsWith(referenceInput, last4)
        }

    /**
     * Null while the cash box holds something that is not a number. A non-cash
     * payer sends exactly the fee: there is no change to give from a transfer.
     */
    val tendered: BigDecimal?
        get() = when {
            isPassExit -> BigDecimal.ZERO
            isNonCash -> feeDue
            else -> cashInput.trim().takeIf { it.isNotEmpty() }?.toBigDecimalOrNull()
        }

    /**
     * Shown before the money is taken, and only as a preview: the API works out
     * the real change from the fee it prices at the moment of collection.
     */
    val change: BigDecimal?
        get() {
            if (isNonCash) return null
            val fee = feeDue ?: return null
            val cash = tendered ?: return null
            return if (cash >= fee) cash - fee else null
        }

    val isShortTender: Boolean
        get() {
            val fee = feeDue ?: return false
            val cash = tendered ?: return false
            return !isNonCash && cash < fee
        }

    val canCollect: Boolean
        get() {
            if (isCollecting || paid != null || quote == null) return false
            if (isNonCash) return referenceLast4 != null && !isReferenceMismatch
            return tendered != null && !isShortTender
        }

    /** What collecting sends. Null until [canCollect]. */
    val payment: ExitPayment?
        get() {
            if (!canCollect) return null
            val amount = tendered ?: return null
            val destination = destinationId
            val last4 = referenceLast4
            if (!isNonCash || destination == null || last4 == null) return ExitPayment.Cash(amount)
            return ExitPayment.NonCash(
                amount = amount,
                destinationId = destination,
                referenceLast4 = last4,
                reference = referenceInput.trim().takeIf { it.isNotEmpty() },
            )
        }
}

/**
 * Pricing a stay, taking the payment, and printing the receipt.
 *
 * Every fee on screen is the API's: the best rate, and what each other live plan
 * would charge. The guard may switch to one of those, and the collection posts the
 * payment against it rather than a figure of its own. That is what makes the exit
 * immutable: there is no field a guard can put a different number in, and no
 * waive. A fee that is genuinely wrong is an admin void in the web client.
 */
class ExitViewModel(
    private val sessionId: String,
    private val parkingRepository: ParkingRepository,
    private val authRepository: AuthRepository,
    private val stubPrinter: StubPrinter,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ExitUiState())
    val uiState: StateFlow<ExitUiState> = _uiState.asStateFlow()

    private var destinationsJob: Job? = null

    init {
        loadQuote()
    }

    fun loadQuote() {
        _uiState.update { it.copy(isLoadingQuote = true, failure = null) }
        fetchQuote()
    }

    private fun fetchQuote() {
        viewModelScope.launch {
            when (val result = parkingRepository.previewFee(sessionId)) {
                is ParkingResult.Success -> {
                    _uiState.update { it.requoted(result.value) }
                    loadDestinationsIfPayable()
                }

                is ParkingResult.Failure ->
                    _uiState.update { it.copy(isLoadingQuote = false, failure = result) }
            }
        }
    }

    /** Also the retry. Asked once there is a fee to send somewhere. */
    fun loadDestinations() {
        if (destinationsJob?.isActive == true) return
        _uiState.update { it.copy(destinationsFailed = false) }
        destinationsJob = viewModelScope.launch {
            when (val result = parkingRepository.paymentDestinations()) {
                is ParkingResult.Success ->
                    _uiState.update { it.copy(destinations = result.value) }

                is ParkingResult.Failure ->
                    _uiState.update { it.copy(destinationsFailed = true) }
            }
        }
    }

    private fun loadDestinationsIfPayable() {
        val state = _uiState.value
        val isPayable = !state.isPassExit && (state.feeDue?.signum() ?: 0) > 0
        if (isPayable && state.destinations == null) loadDestinations()
    }

    fun onCashChange(cash: String) {
        _uiState.update { it.copy(cashInput = cash.filter { char -> char.isDigit() || char == '.' }) }
    }

    /** The note the driver handed over, straight onto the field. */
    fun onCashPreset(amount: BigDecimal) {
        _uiState.update { it.copy(cashInput = amount.toPlainString()) }
    }

    /** Null goes back to the best rate. */
    fun onPlanSelected(ratePlanId: String?) {
        _uiState.update { state ->
            state.copy(selectedPlanId = ratePlanId).withExactCashKept(previous = state)
        }
        loadDestinationsIfPayable()
    }

    /** Null is cash. */
    fun onPaymentSelected(destinationId: String?) {
        _uiState.update { it.copy(destinationId = destinationId) }
    }

    fun onReferenceLast4Change(value: String) {
        _uiState.update { it.copy(referenceLast4Input = filterReferenceLast4(value)) }
    }

    fun onReferenceChange(value: String) {
        _uiState.update { it.copy(referenceInput = value.take(REFERENCE_MAX_LENGTH)) }
    }

    fun onCollect() {
        val state = _uiState.value
        val payment = state.payment ?: return

        _uiState.update { it.copy(isCollecting = true, failure = null) }
        viewModelScope.launch {
            val result = parkingRepository.payExit(
                sessionId = sessionId,
                payment = payment,
                ratePlanId = state.switchedPlan?.ratePlanId,
            )
            when (result) {
                is ParkingResult.Success -> {
                    _uiState.update { it.copy(isCollecting = false, paid = result.value) }
                    printReceipt()
                }

                is ParkingResult.Failure -> {
                    _uiState.update { it.copy(isCollecting = false, failure = result) }
                    // The commonest rejection is the stay crossing into another
                    // billing increment while the guard counted or the payer sent,
                    // so the quote is read again and the new figure shown, with
                    // what the guard entered kept. A pass exit has no form to keep:
                    // a pass that stopped covering the stay brings the fee flow back.
                    if (result.reason == ParkingFailure.Rejected) {
                        if (state.isPassExit) _uiState.update { it.copy(isLoadingQuote = true) }
                        fetchQuote()
                    }
                }
            }
        }
    }

    /** Also the reprint. Built from the paid stay, so it always matches the record. */
    fun printReceipt() {
        val paid = _uiState.value.paid ?: return
        val quote = _uiState.value.quote
        val shift = (parkingRepository.shiftState.value as? ShiftState.Open)?.shift ?: return
        val signedIn = (authRepository.sessionState.value as? SessionState.SignedIn)?.attendant

        _uiState.update { it.copy(printState = PrintState.Printing) }
        viewModelScope.launch {
            val result = stubPrinter.printExitReceipt(
                ExitReceipt(
                    ticketCode = paid.ticketCode,
                    plateNumber = paid.plateNumber,
                    vehicleTypeName = paid.vehicleTypeName,
                    propertyName = shift.propertyName,
                    terminalName = shift.terminalName,
                    entryAt = formatTime(paid.entryAt),
                    exitAt = formatTime(paid.exitAt ?: Instant.now()),
                    stayLabel = formatDuration(quote?.stayMinutes ?: 0),
                    ratePlanName = paid.ratePlanName.orEmpty(),
                    feeAmount = formatAmount(paid.feeAmount ?: BigDecimal.ZERO),
                    amountTendered = formatAmount(paid.amountTendered ?: BigDecimal.ZERO),
                    changeGiven = formatAmount(paid.changeGiven ?: BigDecimal.ZERO),
                    // Whoever the API recorded as collecting, which is the line
                    // that has to match the books. It is the signed-in guard in
                    // every ordinary case, and that is the only fallback.
                    attendantName = paid.exitAttendantName
                        ?: signedIn?.name.orEmpty(),
                    isMonthlyPass = paid.isCoveredByPass,
                    paidTo = paid.paymentDestinationName
                        .takeIf { paid.paymentMethod == PaymentMethod.ONLINE },
                    referenceLast4 = paid.paymentReferenceLast4,
                ),
            )
            _uiState.update { it.copy(printState = result.toPrintState()) }
        }
    }

    fun onFailureShown() {
        _uiState.update { it.copy(failure = null) }
    }

    companion object {
        /** The API keeps a full reference up to this long. */
        private const val REFERENCE_MAX_LENGTH = 64

        fun factory(sessionId: String) = viewModelFactory {
            initializer {
                val container = appContainer()
                ExitViewModel(
                    sessionId = sessionId,
                    parkingRepository = container.parkingRepository,
                    authRepository = container.authRepository,
                    stubPrinter = container.stubPrinter,
                )
            }
        }
    }
}

/**
 * A new quote on screen. The guard's choices stay while the quote still allows
 * them: the switched plan while it is still quoted, and what was typed.
 */
internal fun ExitUiState.requoted(next: FeeQuote): ExitUiState {
    val keptPlanId = selectedPlanId?.takeIf { planId -> next.quotes.any { it.ratePlanId == planId } }
    val updated = copy(isLoadingQuote = false, quote = next, selectedPlanId = keptPlanId)
    // The first quote fills the cash box: exact money is the common case, and a
    // free exit inside grace becomes one tap.
    if (quote == null) return updated.copy(cashInput = updated.feeDue?.toPlainString().orEmpty())
    return updated.withExactCashKept(previous = this)
}

/**
 * The cash box follows the fee while it still holds the previous exact fee, so a
 * switch or a requote does not leave stale exact money behind. Anything the
 * guard typed is theirs and stays.
 */
private fun ExitUiState.withExactCashKept(previous: ExitUiState): ExitUiState {
    val heldExactFee = previous.cashInput == previous.feeDue?.toPlainString()
    return if (heldExactFee) copy(cashInput = feeDue?.toPlainString().orEmpty()) else this
}
