package com.leaseting.parkingterminal.data.parking.dto

import kotlinx.serialization.Serializable

/**
 * `GET /parking/catalog`.
 *
 * The catalog also carries rate plans and rounding rules. The terminal does not
 * decode them: fees are priced by the API on every exit, so a rate board on the
 * device would only be a second, staler answer to a question it never asks.
 */
@Serializable
data class ParkingCatalogResponse(
    val terminals: List<ParkingTerminalDto> = emptyList(),
    val vehicleTypes: List<VehicleTypeDto> = emptyList(),
)

@Serializable
data class ParkingTerminalDto(
    val id: String,
    val name: String,
    val isActive: Boolean = true,
    val propertyId: String,
    val propertyName: String,
    val propertyIsArchived: Boolean = false,
)

@Serializable
data class VehicleTypeDto(
    val id: String,
    val name: String,
    val isArchived: Boolean = false,
)

/** `POST /parking/shifts`. */
@Serializable
data class OpenShiftRequest(val terminalId: String)

/** `POST /parking/shifts`, `GET /parking/shifts/current`, `POST .../declare`. */
@Serializable
data class ParkingShiftDto(
    val id: String,
    val status: String,
    val openedAt: String,
    val terminalId: String,
    val terminalName: String,
    val propertyId: String,
    val propertyName: String,
    val expectedCash: String? = null,
    val declaredCash: String? = null,
)

/**
 * `GET /parking/shifts/{id}/summary`.
 *
 * `expectedCash` is the drawer only. Exits paid to a payment destination are in
 * `nonCash` and never part of it; an API from before non-cash exits sends neither
 * field, which reads as none.
 */
@Serializable
data class ShiftSummaryDto(
    val shiftId: String,
    val entryCount: Int,
    val paidExitCount: Int,
    val expectedCash: String,
    val nonCashTotal: String? = null,
    val nonCash: List<ShiftNonCashLineDto> = emptyList(),
)

/** The exits one payment destination took this shift. */
@Serializable
data class ShiftNonCashLineDto(
    val destinationId: String,
    val destinationName: String,
    val exits: Int,
    val amount: String,
)

/** `GET /parking/shifts/{id}/payment-destinations`: where the shift's property takes non-cash. */
@Serializable
data class PaymentDestinationDto(
    val id: String,
    val displayName: String,
    val providerName: String = "",
)

/** `POST /parking/shifts/{id}/declare`. */
@Serializable
data class DeclareShiftRequest(
    val declaredCash: String,
    val note: String? = null,
)

/** `POST /parking/sessions`. */
@Serializable
data class CreateSessionRequest(
    val shiftId: String,
    val vehicleTypeId: String,
    val plateNumber: String,
    /** Absent from the body when null. */
    val passId: String? = null,
)

/**
 * `GET /parking-passes/plate-check` and `GET /parking-passes/card-check`. See
 * `docs/api-needs.md`.
 */
@Serializable
data class PassCheckDto(
    /** `valid`, `lapsed` or `none`. */
    val reason: String,
    val passId: String? = null,
    val holderName: String? = null,
    val paidUntil: String? = null,
    /** Card check only: a plate check already knows the plate it asked about. */
    val plateDisplay: String? = null,
)

/** `PUT /parking-passes/{id}/card`. */
@Serializable
data class LinkCardRequest(val cardUid: String)

@Serializable
data class PassCardDto(
    val passId: String,
    val cardUid: String,
)

/**
 * Every parking session route answers with this.
 *
 * The two attendant fields are person names, and they are what an Attendant
 * line prints. They differ when one guard books a vehicle in and another
 * collects on the way out, which is what a shift change looks like on paper.
 * See `docs/integrations/attendant-display-name.md`.
 */
@Serializable
data class ParkingSessionDto(
    val id: String,
    val ticketCode: String,
    val plateNumber: String,
    val status: String,
    val entryAt: String,
    val exitAt: String? = null,
    val terminalName: String,
    val vehicleTypeName: String,
    val ratePlanName: String? = null,
    val feeAmount: String? = null,
    val amountTendered: String? = null,
    val changeGiven: String? = null,
    val entryAttendantDisplayName: String? = null,
    /** Null until the stay is paid. */
    val exitAttendantDisplayName: String? = null,
    val passId: String? = null,
    /** `CASH` or `ONLINE`. Absent from an API that predates non-cash exits: cash. */
    val paymentMethod: String? = null,
    /** Where a non-cash exit was paid. Null on cash. */
    val paymentDestinationName: String? = null,
    /** The last 4 of the payer's reference, in capitals. Null on cash. */
    val paymentReferenceLast4: String? = null,
)

/** One live plan's price for a stay, as the API priced it. */
@Serializable
data class RateQuoteDto(
    val ratePlanId: String,
    val ratePlanName: String,
    val feeAmount: String,
)

/**
 * `GET /parking/sessions/{id}/fee-preview`.
 *
 * Asked without a plan, so `ratePlanName` and `feeAmount` are the best rate: the
 * cheapest of the organization's live plans for this stay. `quotes` is every live
 * plan that prices it, cheapest first, which is what the guard can switch between.
 * An API from before best rate sends neither `bestRate` nor `quotes`.
 */
@Serializable
data class FeeQuoteDto(
    val sessionId: String,
    val ticketCode: String,
    val plateNumber: String,
    val vehicleTypeName: String,
    val entryAt: String,
    val quotedAt: String,
    val stayMinutes: Int,
    val billedMinutes: Int,
    val graceMinutes: Int,
    /** Null when a pass covers the stay. */
    val ratePlanId: String? = null,
    /** Null when a pass covers the stay. */
    val ratePlanName: String? = null,
    val feeAmount: String,
    val passId: String? = null,
    /** Null when a pass covers the stay. */
    val bestRate: RateQuoteDto? = null,
    val quotes: List<RateQuoteDto> = emptyList(),
)

/**
 * `POST /parking/sessions/{id}/exit`.
 *
 * No fee: the amount owed is the API's to decide, priced again at the moment of
 * collection. `ratePlanId` names one of the plans the API quoted, and only when the
 * guard switched away from the best rate. There is no waive field by design — a fee
 * the guard disputes is an admin void in the web client, never a number typed at
 * the gate.
 *
 * A cash exit at the best rate sends only `shiftId` and `amountTendered`, the body
 * every API version accepts. Absent fields stay out of the body (`explicitNulls`
 * is off), which matters because the API refuses fields it does not know.
 */
@Serializable
data class ExitSessionRequest(
    val shiftId: String,
    /** Cash handed over, or for a non-cash payment the fee the payer sent. */
    val amountTendered: String,
    val ratePlanId: String? = null,
    /** `ONLINE` for a non-cash payment. Absent: cash. */
    val method: String? = null,
    val destinationId: String? = null,
    val referenceLast4: String? = null,
    val reference: String? = null,
)
