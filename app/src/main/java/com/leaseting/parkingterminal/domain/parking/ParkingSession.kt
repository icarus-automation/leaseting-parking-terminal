package com.leaseting.parkingterminal.domain.parking

import java.math.BigDecimal
import java.time.Instant

/**
 * One vehicle's stay, from the printed stub to the collected exit.
 *
 * The money fields are filled in by the API at exit and are read-only here. A
 * paid stay is never edited from the handheld: a correction is an admin void in
 * the web client.
 */
data class ParkingSession(
    val id: String,
    val ticketCode: String,
    val plateNumber: String,
    val status: ParkingSessionStatus,
    val entryAt: Instant,
    val exitAt: Instant?,
    val terminalName: String,
    val vehicleTypeName: String,
    val ratePlanName: String?,
    val feeAmount: BigDecimal?,
    val amountTendered: BigDecimal?,
    val changeGiven: BigDecimal?,
    /** Who booked the vehicle in, as a person. Printed on the stub. */
    val entryAttendantName: String?,
    /** Who took the money. Printed on the receipt. Null until paid. */
    val exitAttendantName: String?,
    /** The monthly pass this stay is linked to. Null on an ordinary paid stay. */
    val passId: String? = null,
    /** Cash until the stay is paid, and on every stay paid before non-cash exits. */
    val paymentMethod: PaymentMethod = PaymentMethod.CASH,
    /** Where a non-cash exit was paid. Null on cash. */
    val paymentDestinationName: String? = null,
    /** The last 4 of the payer's reference. Null on cash. */
    val paymentReferenceLast4: String? = null,
) {
    /** Closed on a pass with nothing collected. */
    val isCoveredByPass: Boolean
        get() = passId != null && feeAmount?.signum() == 0
}

enum class ParkingSessionStatus {
    OPEN,
    PAID,
    VOID,

    /** A status this build does not know. Never treated as still in the park. */
    UNKNOWN,
}

/**
 * What a stay costs as of [quotedAt], priced by the API against the
 * organization's current rate board.
 *
 * [ratePlanName] and [feeAmount] are the best rate: the cheapest of the
 * organization's live plans for this stay. [quotes] is every live plan that
 * prices it, cheapest first, and is what the guard may switch to.
 *
 * The terminal does not compute this and does not cache it. An admin repricing
 * a plan in the web client changes the next quote, which is the behaviour a
 * guard at a barrier needs: what the screen says is what the API will collect.
 */
data class FeeQuote(
    val sessionId: String,
    val ticketCode: String,
    val plateNumber: String,
    val vehicleTypeName: String,
    val entryAt: Instant,
    val quotedAt: Instant,
    val stayMinutes: Int,
    val billedMinutes: Int,
    val graceMinutes: Int,
    val ratePlanName: String,
    val feeAmount: BigDecimal,
    /** Set on a pass stay, whatever the API prices it at. */
    val passId: String? = null,
    /** The plan [feeAmount] is priced on. Null on a covered pass stay. */
    val ratePlanId: String? = null,
    /** Null on a covered pass stay, and from an API that predates best rate. */
    val bestRate: RateQuote? = null,
    /** Cheapest first. Empty on a covered pass stay, and from an API that predates best rate. */
    val quotes: List<RateQuote> = emptyList(),
) {
    /** A pass stay the API prices at nothing. A free exit inside grace is not one. */
    val isCoveredByPass: Boolean
        get() = passId != null && feeAmount.signum() == 0
}

/** What one live rate plan charges for a stay, priced by the API. */
data class RateQuote(
    val ratePlanId: String,
    val ratePlanName: String,
    val feeAmount: BigDecimal,
)
