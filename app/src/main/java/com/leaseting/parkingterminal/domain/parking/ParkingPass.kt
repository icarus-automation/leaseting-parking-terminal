package com.leaseting.parkingterminal.domain.parking

import java.time.LocalDate

/**
 * A monthly pass, as the API answered a plate or a card.
 *
 * [isValid] is the API's decision, paid-until plus grace days, and it is never
 * worked out from [paidUntil] here. The date is only what the attendant reads
 * out.
 */
data class ParkingPass(
    val id: String,
    val isValid: Boolean,
    val plateNumber: String,
    val holderName: String,
    val paidUntil: LocalDate?,
)
