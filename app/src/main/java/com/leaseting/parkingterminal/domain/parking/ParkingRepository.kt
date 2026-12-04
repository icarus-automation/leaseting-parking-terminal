package com.leaseting.parkingterminal.domain.parking

import kotlinx.coroutines.flow.StateFlow
import java.math.BigDecimal

/**
 * The gate loop, as the screens see it.
 *
 * Phase 2A is online-first on purpose. Every call here goes to leaseting-api
 * and fails visibly when the gate is offline, because the alternative — a
 * handheld that quotes a fee from a cached rate board — is a handheld that
 * collects the wrong money after an admin reprices in the web client. The
 * offline queue in the PRD builds on top of this once the online loop is
 * proven, and it will queue entries rather than fees.
 *
 * The one exception is [loadCatalog], which may answer from a read a few
 * minutes old. Terminal names and vehicle types decide no money and no access.
 *
 * [shiftState] is the one piece of state the screens share: it decides whether
 * the terminal shows a picker or a working gate, and it survives the guard
 * moving between screens.
 */
interface ParkingRepository {
    val shiftState: StateFlow<ShiftState>

    /**
     * Terminals and vehicle types. A read under five minutes old is served
     * from memory, and [refresh] asks the API regardless. Read again whenever a
     * shift starts, and forgotten when the guard signs out.
     */
    suspend fun loadCatalog(refresh: Boolean = false): ParkingResult<ParkingCatalog>

    /**
     * Asks the API whether this attendant already holds a shift, and publishes
     * the answer to [shiftState]. Called on launch: a handheld that restarts
     * mid-shift comes back to the same till.
     */
    suspend fun refreshShift(): ParkingResult<ParkingShift?>

    suspend fun openShift(terminalId: String): ParkingResult<ParkingShift>

    /** The pass on a plate at this shift's property. Null when there is none. */
    suspend fun checkPlate(plateNumber: String): ParkingResult<ParkingPass?>

    /** The pass a tapped card is linked to. Null when it is not linked to one. */
    suspend fun checkCard(cardUid: String): ParkingResult<ParkingPass?>

    /** Puts a card on a pass. The API replaces any card the pass already had. */
    suspend fun linkCard(passId: String, cardUid: String): ParkingResult<Unit>

    /**
     * Records an arrival and mints the stub code that gets printed. [passId]
     * links the stay to a pass the API just called valid, and the API checks it
     * again.
     */
    suspend fun recordEntry(
        vehicleTypeId: String,
        plateNumber: String,
        passId: String? = null,
    ): ParkingResult<ParkingSession>

    /** Vehicles still in the park. [plate] narrows it for a lost-stub lookup. */
    suspend fun openSessions(plate: String? = null): ParkingResult<List<ParkingSession>>

    /** The scan path: a code off the QR, or typed off the stub. */
    suspend fun findByTicketCode(code: String): ParkingResult<ParkingSession>

    /**
     * What this stay costs right now at the best rate, and under every other live
     * plan. Shown to the guard before the drawer opens.
     */
    suspend fun previewFee(sessionId: String): ParkingResult<FeeQuote>

    /** Where this shift's property takes non-cash payments. Empty when it takes none. */
    suspend fun paymentDestinations(): ParkingResult<List<PaymentDestination>>

    /**
     * Records the payment and closes the stay. The fee is not passed: the API
     * prices the stay again at the moment of collection, at the best rate or at
     * [ratePlanId] when the guard switched to another plan it quoted. It rejects a
     * short cash tender and a non-cash amount that no longer matches, so a stale
     * quote on screen cannot undercharge.
     */
    suspend fun payExit(
        sessionId: String,
        payment: ExitPayment,
        ratePlanId: String? = null,
    ): ParkingResult<ParkingSession>

    suspend fun shiftSummary(): ParkingResult<ShiftSummary>

    /** Ends the shift with the guard's own count. One way: a shift never reopens. */
    suspend fun declareShift(declaredCash: BigDecimal, note: String?): ParkingResult<ParkingShift>
}
