package com.leaseting.parkingterminal.data.parking

import com.leaseting.parkingterminal.core.network.ApiEnvelope
import com.leaseting.parkingterminal.core.network.ApiErrorResponse
import com.leaseting.parkingterminal.core.network.NullableApiEnvelope
import com.leaseting.parkingterminal.data.parking.dto.CreateSessionRequest
import com.leaseting.parkingterminal.data.parking.dto.DeclareShiftRequest
import com.leaseting.parkingterminal.data.parking.dto.ExitSessionRequest
import com.leaseting.parkingterminal.data.parking.dto.FeeQuoteDto
import com.leaseting.parkingterminal.data.parking.dto.LinkCardRequest
import com.leaseting.parkingterminal.data.parking.dto.OpenShiftRequest
import com.leaseting.parkingterminal.data.parking.dto.ParkingCatalogResponse
import com.leaseting.parkingterminal.data.parking.dto.ParkingSessionDto
import com.leaseting.parkingterminal.data.parking.dto.ParkingShiftDto
import com.leaseting.parkingterminal.data.parking.dto.PassCheckDto
import com.leaseting.parkingterminal.data.parking.dto.RateQuoteDto
import com.leaseting.parkingterminal.data.parking.dto.ShiftSummaryDto
import com.leaseting.parkingterminal.data.parking.remote.ParkingApi
import com.leaseting.parkingterminal.domain.auth.SessionState
import com.leaseting.parkingterminal.domain.card.isPassCardUid
import com.leaseting.parkingterminal.domain.parking.ExitPayment
import com.leaseting.parkingterminal.domain.parking.FeeQuote
import com.leaseting.parkingterminal.domain.parking.NonCashLine
import com.leaseting.parkingterminal.domain.parking.ParkingCatalog
import com.leaseting.parkingterminal.domain.parking.ParkingFailure
import com.leaseting.parkingterminal.domain.parking.ParkingPass
import com.leaseting.parkingterminal.domain.parking.ParkingRepository
import com.leaseting.parkingterminal.domain.parking.ParkingResult
import com.leaseting.parkingterminal.domain.parking.ParkingSession
import com.leaseting.parkingterminal.domain.parking.ParkingSessionStatus
import com.leaseting.parkingterminal.domain.parking.ParkingShift
import com.leaseting.parkingterminal.domain.parking.ParkingShiftStatus
import com.leaseting.parkingterminal.domain.parking.ParkingTerminal
import com.leaseting.parkingterminal.domain.parking.PaymentDestination
import com.leaseting.parkingterminal.domain.parking.PaymentMethod
import com.leaseting.parkingterminal.domain.parking.RateQuote
import com.leaseting.parkingterminal.domain.parking.ShiftState
import com.leaseting.parkingterminal.domain.parking.ShiftSummary
import com.leaseting.parkingterminal.domain.parking.VehicleType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal
import java.net.HttpURLConnection.HTTP_CONFLICT
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.time.Instant
import java.time.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The gate loop against leaseting-api.
 *
 * Two rules shape this class:
 *
 * 1. No money is computed here. The API prices a stay under every live plan,
 *    the terminal shows those numbers and posts the payment against the one the
 *    guard charges. Staff reprice plans in the web client whenever they like,
 *    and the only way a handheld can be right about a fee is to ask at the
 *    moment it collects.
 * 2. The shift is the one piece of shared state, and it is republished on every
 *    call that could change it, so no screen has to be told twice.
 *
 * The catalog is the one thing kept between calls, for a few minutes at most.
 * Passes, fees and the in-park list are asked for every time.
 */
class DefaultParkingRepository(
    private val parkingApi: ParkingApi,
    private val json: Json,
    private val ioDispatcher: CoroutineDispatcher,
    sessionState: StateFlow<SessionState>,
    private val externalScope: CoroutineScope,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) : ParkingRepository {

    private val _shiftState = MutableStateFlow<ShiftState>(ShiftState.Unknown)
    override val shiftState: StateFlow<ShiftState> = _shiftState.asStateFlow()

    /**
     * The last catalog read, and when. The entry form is opened for every
     * vehicle in, and asking the API for vehicle types each time put a round
     * trip between the guard and the first chip. Staff change these rows
     * between shifts rather than between cars, so a read a few minutes old is
     * as good as a new one.
     */
    @Volatile
    private var cachedCatalog: CachedCatalog? = null

    /** A caller that arrives while the catalog is being read waits for that read. */
    private val catalogLock = Mutex()

    init {
        // A shift belongs to whoever is signed in. Signing out — including the
        // involuntary kind, when the API rejects a revoked token — must not
        // leave the next guard looking at the last one's till, or at the last
        // one's organization's gates.
        sessionState
            .onEach { state ->
                if (state is SessionState.SignedOut) {
                    _shiftState.value = ShiftState.Unknown
                    cachedCatalog = null
                }
            }
            .launchIn(externalScope)
    }

    override suspend fun loadCatalog(refresh: Boolean): ParkingResult<ParkingCatalog> =
        catalogLock.withLock {
            val cached = cachedCatalog
            if (!refresh && cached != null && cached.readAt.elapsedNow() < CATALOG_MAX_AGE) {
                return@withLock ParkingResult.Success(cached.catalog)
            }

            call { parkingApi.catalog().unwrap().toCatalog() }.also { result ->
                if (result is ParkingResult.Success) {
                    cachedCatalog = CachedCatalog(result.value, timeSource.markNow())
                }
            }
        }

    override suspend fun refreshShift(): ParkingResult<ParkingShift?> = call {
        val shift = parkingApi.currentShift().unwrapNullable()?.toShift()
        _shiftState.value = shift.toShiftState()
        shift
    }

    override suspend fun openShift(terminalId: String): ParkingResult<ParkingShift> = call {
        val shift = parkingApi.openShift(OpenShiftRequest(terminalId)).unwrap().toShift()
        _shiftState.value = shift.toShiftState()
        shift
    }.also { result ->
        // A shift starts on the catalog as it stands now, not as the picker
        // last read it. In the background: the gate is already usable.
        if (result is ParkingResult.Success) externalScope.launch { loadCatalog(refresh = true) }
    }

    override suspend fun checkPlate(plateNumber: String): ParkingResult<ParkingPass?> {
        val propertyId = currentShift()?.propertyId ?: return noShift()
        val plate = plateNumber.trim()
        return call { parkingApi.plateCheck(propertyId, plate).unwrap().toPass(plate) }
    }

    override suspend fun checkCard(cardUid: String): ParkingResult<ParkingPass?> {
        val propertyId = currentShift()?.propertyId ?: return noShift()
        // A bank card or a phone. It is on no pass, and needs no round trip to say so.
        if (!isPassCardUid(cardUid)) return ParkingResult.Success(null)
        return call { parkingApi.cardCheck(propertyId, cardUid).unwrap().toPass() }
    }

    override suspend fun linkCard(passId: String, cardUid: String): ParkingResult<Unit> {
        if (!isPassCardUid(cardUid)) {
            return ParkingResult.Failure(ParkingFailure.Rejected, NOT_A_PASS_CARD)
        }
        return call {
            parkingApi.linkCard(passId, LinkCardRequest(cardUid)).unwrap()
            Unit
        }
    }

    override suspend fun recordEntry(
        vehicleTypeId: String,
        plateNumber: String,
        passId: String?,
    ): ParkingResult<ParkingSession> {
        val shiftId = requireOpenShiftId() ?: return noShift()
        return call {
            parkingApi.createSession(
                CreateSessionRequest(
                    shiftId = shiftId,
                    vehicleTypeId = vehicleTypeId,
                    plateNumber = plateNumber.trim(),
                    passId = passId,
                ),
            ).unwrap().toSession()
        }
    }

    /**
     * The in-park list is scoped to the terminal the guard is standing at,
     * because that is the queue in front of them. A plate search is not: a stub
     * lost on a vehicle that entered by another gate still has to be findable,
     * and each row names the terminal it entered at.
     */
    override suspend fun openSessions(plate: String?): ParkingResult<List<ParkingSession>> {
        val search = plate?.trim()?.takeIf { it.isNotEmpty() }
        val terminalId = if (search == null) currentShift()?.terminalId else null

        return call {
            parkingApi.sessions(terminalId = terminalId, plate = search)
                .unwrap()
                .map { it.toSession() }
        }
    }

    override suspend fun findByTicketCode(code: String): ParkingResult<ParkingSession> {
        val normalized = normalizeTicketCode(code)
            ?: return ParkingResult.Failure(ParkingFailure.NotFound, NO_SUCH_STUB)

        return call { parkingApi.sessionByCode(normalized).unwrap().toSession() }
    }

    override suspend fun previewFee(sessionId: String): ParkingResult<FeeQuote> = call {
        parkingApi.feePreview(sessionId).unwrap().toQuote()
    }

    override suspend fun paymentDestinations(): ParkingResult<List<PaymentDestination>> {
        val shiftId = requireOpenShiftId() ?: return noShift()
        return call {
            parkingApi.paymentDestinations(shiftId).unwrap().map {
                PaymentDestination(id = it.id, displayName = it.displayName, providerName = it.providerName)
            }
        }
    }

    override suspend fun payExit(
        sessionId: String,
        payment: ExitPayment,
        ratePlanId: String?,
    ): ParkingResult<ParkingSession> {
        val shiftId = requireOpenShiftId() ?: return noShift()
        return call {
            parkingApi.payExit(sessionId, exitRequest(shiftId, payment, ratePlanId))
                .unwrap()
                .toSession()
        }
    }

    override suspend fun shiftSummary(): ParkingResult<ShiftSummary> {
        val shiftId = requireOpenShiftId() ?: return noShift()
        return call { parkingApi.shiftSummary(shiftId).unwrap().toSummary() }
    }

    override suspend fun declareShift(
        declaredCash: BigDecimal,
        note: String?,
    ): ParkingResult<ParkingShift> {
        val shiftId = requireOpenShiftId() ?: return noShift()
        return call {
            val shift = parkingApi.declareShift(
                shiftId,
                DeclareShiftRequest(
                    declaredCash = declaredCash.toPlainString(),
                    note = note?.trim()?.takeIf { it.isNotEmpty() },
                ),
            ).unwrap().toShift()
            // Declared, so no longer somewhere transactions can be recorded.
            _shiftState.value = ShiftState.None
            shift
        }
    }

    /**
     * Cash sends what it always has, so a cash exit at the best rate is the same
     * body on every API version. The non-cash fields go only with a non-cash payment.
     */
    private fun exitRequest(shiftId: String, payment: ExitPayment, ratePlanId: String?) =
        when (payment) {
            is ExitPayment.Cash -> ExitSessionRequest(
                shiftId = shiftId,
                amountTendered = payment.amountTendered.toPlainString(),
                ratePlanId = ratePlanId,
            )

            is ExitPayment.NonCash -> ExitSessionRequest(
                shiftId = shiftId,
                amountTendered = payment.amount.toPlainString(),
                ratePlanId = ratePlanId,
                method = METHOD_ONLINE,
                destinationId = payment.destinationId,
                referenceLast4 = payment.referenceLast4,
                reference = payment.reference?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

    private fun currentShift(): ParkingShift? = (_shiftState.value as? ShiftState.Open)?.shift

    private fun requireOpenShiftId(): String? = currentShift()?.id

    private fun <T> noShift(): ParkingResult<T> =
        ParkingResult.Failure(ParkingFailure.Conflict, NO_OPEN_SHIFT)

    /**
     * Turns transport and decoding failures into a [ParkingFailure].
     * Cancellation is not an error, so the catches stay narrow and let it
     * propagate.
     */
    private suspend fun <T> call(block: suspend () -> T): ParkingResult<T> =
        withContext(ioDispatcher) {
            try {
                ParkingResult.Success(block())
            } catch (e: ApiRejection) {
                ParkingResult.Failure(e.reason, e.apiMessage)
            } catch (_: IOException) {
                ParkingResult.Failure(ParkingFailure.Unreachable)
            } catch (_: SerializationException) {
                ParkingResult.Failure(ParkingFailure.ServerError)
            }
        }

    /**
     * The envelope's payload, or the API's own rejection turned into something
     * the screens can show. A 4xx body carries a sentence written for the person
     * holding the handheld, so it is read rather than discarded.
     */
    private fun <T> Response<ApiEnvelope<T>>.unwrap(): T {
        if (isSuccessful) {
            val envelope = body() ?: throw ApiRejection(ParkingFailure.ServerError, null)
            return envelope.data
        }
        throw rejection()
    }

    /** The same, for the one route whose payload is legitimately absent. */
    private fun <T> Response<NullableApiEnvelope<T>>.unwrapNullable(): T? {
        if (isSuccessful) {
            val envelope = body() ?: throw ApiRejection(ParkingFailure.ServerError, null)
            return envelope.data
        }
        throw rejection()
    }

    private fun Response<*>.rejection(): ApiRejection {
        val message = errorBody()
            ?.let { runCatching { json.decodeFromString<ApiErrorResponse>(it.string()) }.getOrNull() }
            ?.message
            ?.text
            ?.takeIf { it.isNotBlank() }

        return ApiRejection(reasonFor(code()), message)
    }

    private fun reasonFor(code: Int): ParkingFailure = when (code) {
        HTTP_NOT_FOUND -> ParkingFailure.NotFound
        HTTP_CONFLICT -> ParkingFailure.Conflict
        in CLIENT_ERROR_RANGE -> ParkingFailure.Rejected
        else -> ParkingFailure.ServerError
    }

    private class ApiRejection(
        val reason: ParkingFailure,
        val apiMessage: String?,
    ) : Exception(apiMessage)

    private class CachedCatalog(val catalog: ParkingCatalog, val readAt: TimeMark)

    private fun ParkingCatalogResponse.toCatalog() = ParkingCatalog(
        terminals = terminals.map {
            ParkingTerminal(
                id = it.id,
                name = it.name,
                isActive = it.isActive,
                propertyId = it.propertyId,
                propertyName = it.propertyName,
                propertyIsArchived = it.propertyIsArchived,
            )
        },
        vehicleTypes = vehicleTypes.map {
            VehicleType(id = it.id, name = it.name, isArchived = it.isArchived)
        },
    )

    private fun ParkingShift?.toShiftState(): ShiftState = when {
        this == null -> ShiftState.None
        status == ParkingShiftStatus.OPEN -> ShiftState.Open(this)
        else -> ShiftState.None
    }

    private fun ParkingShiftDto.toShift() = ParkingShift(
        id = id,
        status = parseShiftStatus(status),
        openedAt = openedAt.toInstant(),
        terminalId = terminalId,
        terminalName = terminalName,
        propertyId = propertyId,
        propertyName = propertyName,
        expectedCash = expectedCash?.toAmount(),
        declaredCash = declaredCash?.toAmount(),
    )

    private fun ParkingSessionDto.toSession() = ParkingSession(
        id = id,
        ticketCode = ticketCode,
        plateNumber = plateNumber,
        status = parseSessionStatus(status),
        entryAt = entryAt.toInstant(),
        exitAt = exitAt?.toInstant(),
        terminalName = terminalName,
        vehicleTypeName = vehicleTypeName,
        ratePlanName = ratePlanName,
        feeAmount = feeAmount?.toAmount(),
        amountTendered = amountTendered?.toAmount(),
        changeGiven = changeGiven?.toAmount(),
        entryAttendantName = entryAttendantDisplayName?.takeIf { it.isNotBlank() },
        exitAttendantName = exitAttendantDisplayName?.takeIf { it.isNotBlank() },
        passId = passId,
        paymentMethod = parsePaymentMethod(paymentMethod),
        paymentDestinationName = paymentDestinationName?.takeIf { it.isNotBlank() },
        paymentReferenceLast4 = paymentReferenceLast4?.takeIf { it.isNotBlank() },
    )

    private fun ShiftSummaryDto.toSummary() = ShiftSummary(
        shiftId = shiftId,
        entryCount = entryCount,
        paidExitCount = paidExitCount,
        expectedCash = expectedCash.toAmount() ?: BigDecimal.ZERO,
        nonCashTotal = nonCashTotal?.toAmount() ?: BigDecimal.ZERO,
        nonCash = nonCash.map {
            NonCashLine(
                destinationName = it.destinationName,
                exits = it.exits,
                amount = it.amount.toAmount() ?: BigDecimal.ZERO,
            )
        },
    )

    /**
     * Null for no pass, and for a reason this build does not know: the stay is
     * then an ordinary paid one rather than a free one nobody decided on.
     */
    private fun PassCheckDto.toPass(checkedPlate: String? = null): ParkingPass? {
        val isValid = when (reason) {
            PASS_VALID -> true
            PASS_LAPSED -> false
            else -> return null
        }
        return ParkingPass(
            id = passId ?: return null,
            isValid = isValid,
            plateNumber = plateDisplay ?: checkedPlate ?: return null,
            holderName = holderName.orEmpty(),
            paidUntil = paidUntil?.toDate(),
        )
    }

    private fun FeeQuoteDto.toQuote() = FeeQuote(
        sessionId = sessionId,
        ticketCode = ticketCode,
        plateNumber = plateNumber,
        vehicleTypeName = vehicleTypeName,
        entryAt = entryAt.toInstant(),
        quotedAt = quotedAt.toInstant(),
        stayMinutes = stayMinutes,
        billedMinutes = billedMinutes,
        graceMinutes = graceMinutes,
        ratePlanName = ratePlanName.orEmpty(),
        feeAmount = feeAmount.toAmount() ?: BigDecimal.ZERO,
        passId = passId,
        ratePlanId = ratePlanId,
        bestRate = bestRate?.toRateQuote(),
        quotes = quotes.mapNotNull { it.toRateQuote() },
    )

    /** Dropped when its fee is not a number: a plan the guard cannot be shown a price for. */
    private fun RateQuoteDto.toRateQuote(): RateQuote? =
        feeAmount.toAmount()?.let { RateQuote(ratePlanId = ratePlanId, ratePlanName = ratePlanName, feeAmount = it) }

    private companion object {
        val CLIENT_ERROR_RANGE = 400..499

        /** How long a catalog read is served from memory. */
        val CATALOG_MAX_AGE = 5.minutes

        const val NO_OPEN_SHIFT = "Open a shift before recording anything."
        const val NO_SUCH_STUB = "No stub matches that code."
        const val NOT_A_PASS_CARD = "That card can't be used as a pass card."

        const val PASS_VALID = "valid"
        const val PASS_LAPSED = "lapsed"

        /** The API's name for a payment sent to a payment destination. */
        const val METHOD_ONLINE = "ONLINE"
    }
}

/**
 * Prisma serialises timestamps as ISO-8601 in UTC. A value this build cannot
 * read falls back to the epoch rather than crashing a gate: the screen shows an
 * obviously wrong time, which a guard can report, instead of nothing at all.
 */
private fun String.toInstant(): Instant =
    runCatching { Instant.parse(this) }.getOrDefault(Instant.EPOCH)

/** A `YYYY-MM-DD` calendar day. Null on anything else. */
private fun String.toDate(): LocalDate? = runCatching { LocalDate.parse(this) }.getOrNull()

/** Prisma Decimal arrives as a string. Null on anything that is not a number. */
private fun String.toAmount(): BigDecimal? = runCatching { BigDecimal(this) }.getOrNull()

private fun parseShiftStatus(value: String): ParkingShiftStatus =
    runCatching { ParkingShiftStatus.valueOf(value) }.getOrDefault(ParkingShiftStatus.UNKNOWN)

private fun parseSessionStatus(value: String): ParkingSessionStatus =
    runCatching { ParkingSessionStatus.valueOf(value) }.getOrDefault(ParkingSessionStatus.UNKNOWN)

/** Absent from an API that predates non-cash exits, when every exit was cash. */
private fun parsePaymentMethod(value: String?): PaymentMethod =
    if (value == null) {
        PaymentMethod.CASH
    } else {
        runCatching { PaymentMethod.valueOf(value) }.getOrDefault(PaymentMethod.UNKNOWN)
    }

/**
 * What a scan or a typed code becomes before it is sent.
 *
 * A keyboard-wedge scanner appends whitespace and a guard copies the dash off
 * the stub, so both go; the API applies the same rule. Anything that is not a
 * whole code returns null, which the caller answers as "no such stub" rather
 * than sending to the API.
 */
internal fun normalizeTicketCode(raw: String): String? {
    val normalized = raw.uppercase().replace(Regex("[^0-9A-Z]"), "")
    return normalized.takeIf { it.length == TICKET_CODE_LENGTH }
}

internal const val TICKET_CODE_LENGTH = 8
