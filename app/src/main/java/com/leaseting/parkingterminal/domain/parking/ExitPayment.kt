package com.leaseting.parkingterminal.domain.parking

import java.math.BigDecimal

/**
 * How a stay was paid at the gate. Cash goes in the drawer. [ONLINE] went from the
 * payer to one of the organization's payment destinations and never touches it.
 */
enum class PaymentMethod {
    CASH,
    ONLINE,

    /** A method this build does not know. Printed as neither cash nor a destination. */
    UNKNOWN,
}

/** Where the shift's property takes non-cash payments: a GCash number, a bank account. */
data class PaymentDestination(
    val id: String,
    val displayName: String,
    val providerName: String,
)

/**
 * What the guard took, as it is sent to the API. Neither carries a fee: the API
 * prices the stay again when it records the exit.
 */
sealed interface ExitPayment {

    /** Cash handed over. The API works out the change. */
    data class Cash(val amountTendered: BigDecimal) : ExitPayment

    /**
     * Sent by the payer to [destinationId]. [amount] is the fee the guard showed the
     * payer, and the API records the exit only while it still prices the stay at
     * exactly that; a non-cash payment has no change to give.
     */
    data class NonCash(
        val amount: BigDecimal,
        val destinationId: String,
        val referenceLast4: String,
        val reference: String?,
    ) : ExitPayment
}

private const val REFERENCE_LAST4_LENGTH = 4

/** The API's own rule for a stored last 4. */
private val REFERENCE_LAST4 = Regex("^[A-Z0-9]{$REFERENCE_LAST4_LENGTH}$")
private val REFERENCE_SEPARATORS = Regex("[\\s-]+")

/**
 * What the last-4 box keeps of what is typed: ASCII letters and digits, in capitals,
 * four at most. The API stores the last 4 the same way.
 */
fun filterReferenceLast4(raw: String): String =
    raw.uppercase().filter { it.code < ASCII_LIMIT && it.isLetterOrDigit() }.take(REFERENCE_LAST4_LENGTH)

/** The last 4 once it is whole: exactly 4 letters or digits, in capitals. Null before then. */
fun referenceLast4OrNull(raw: String): String? =
    raw.trim().uppercase().takeIf { REFERENCE_LAST4.matches(it) }

/**
 * A full reference, when one is typed, has to end in the last 4. The spaces and
 * dashes a payer copies along with it do not count, which is the API's rule too.
 */
fun referenceEndsWith(reference: String, last4: String): Boolean =
    reference.replace(REFERENCE_SEPARATORS, "").uppercase().endsWith(last4)

private const val ASCII_LIMIT = 128
