package com.leaseting.parkingterminal.data.printing

/**
 * The liability notice at the foot of every slip the terminal prints, the entry
 * stub and the exit receipt alike.
 *
 * It is wrapped here at word boundaries by [ReceiptLayout] rather than left to
 * the printer, whose own wrapping is undocumented: this is legal wording, and
 * every word of it has to reach the paper whole.
 */
internal object ReceiptNotice {

    const val TITLE = "PARK AT YOUR OWN RISK"

    const val BODY = "The building management shall not be held liable for any loss, " +
        "damage, theft, or accident involving vehicles, motorcycles, bicycles, " +
        "e-trikes, or any personal belongings left inside them while parked " +
        "within the premises."

    fun bodyLines(columns: Int = ReceiptLayout.COLUMNS): List<String> =
        ReceiptLayout.wrap(BODY, columns)
}
