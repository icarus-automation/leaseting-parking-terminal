package com.leaseting.parkingterminal.domain.card

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The handheld's NFC reader, as the rest of the app sees it.
 *
 * A pass card is its UID and nothing else. No sector is read or written.
 */
interface CardReader {
    /** Whether the handheld has NFC and it is switched on. */
    val isReady: StateFlow<Boolean>

    /** The UID of each card as it is tapped, as [toCardUid] writes it. */
    val taps: SharedFlow<String>
}

/**
 * `490FA779` for the bytes `49 0F A7 79`: uppercase hex, first byte first.
 *
 * The vendor's `nfc-reader` sample calls this order "ID (reversed hex)" and
 * prints the opposite one as "ID (hex)". This is the order the card sends and
 * the order other NFC tools show.
 */
fun ByteArray.toCardUid(): String = toHexString(HexFormat.UpperCase)

/** A MIFARE Classic 1K UID is 4 bytes. Anything else is not a pass card. */
fun isPassCardUid(uid: String): Boolean = PASS_CARD_UID.matches(uid)

private val PASS_CARD_UID = Regex("[0-9A-F]{8}")
