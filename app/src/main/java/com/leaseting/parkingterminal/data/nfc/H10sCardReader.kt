package com.leaseting.parkingterminal.data.nfc

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.nfc.NfcAdapter
import android.os.Build
import com.leaseting.parkingterminal.domain.card.CardReader
import com.leaseting.parkingterminal.domain.card.toCardUid
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The H10S NFC reader.
 *
 * The vendor ships no NFC library. Its development document is one line,
 * "standard Android access", and its `nfc-reader` sample uses `android.nfc`
 * alone, so there is no JAR to add and no service to bind. This follows that
 * sample: foreground dispatch while the activity is resumed, and the UID off
 * the tag intent.
 *
 * Two departures, both forced by a newer target SDK: the `PendingIntent` states
 * its mutability, which Android 12 requires, and the sample's NDEF push is left
 * out because Android has removed it.
 */
class H10sCardReader(context: Context) : CardReader {

    private val adapter: NfcAdapter? = NfcAdapter.getDefaultAdapter(context)

    private val _isReady = MutableStateFlow(adapter?.isEnabled == true)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    /** No replay: a card tapped on another screen must not act on the next one. */
    private val _taps = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val taps: SharedFlow<String> = _taps.asSharedFlow()

    /** Called from `onResume`, the only state Android takes the dispatch in. */
    fun start(activity: Activity) {
        _isReady.value = adapter?.isEnabled == true
        adapter?.enableForegroundDispatch(activity, tagIntent(activity), null, null)
    }

    /** Called from `onPause`. */
    fun stop(activity: Activity) {
        adapter?.disableForegroundDispatch(activity)
    }

    /** Called from `onNewIntent`. Anything that is not a tag is ignored. */
    fun onIntent(intent: Intent) {
        if (intent.action !in TAG_ACTIONS) return
        val id = intent.getByteArrayExtra(NfcAdapter.EXTRA_ID) ?: return
        _taps.tryEmit(id.toCardUid())
    }

    /** Mutable, because the NFC service writes the tag into it. */
    private fun tagIntent(activity: Activity): PendingIntent = PendingIntent.getActivity(
        activity,
        0,
        Intent(activity, activity.javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
    )

    private companion object {
        val TAG_ACTIONS = setOf(
            NfcAdapter.ACTION_TAG_DISCOVERED,
            NfcAdapter.ACTION_TECH_DISCOVERED,
            NfcAdapter.ACTION_NDEF_DISCOVERED,
        )
    }
}
