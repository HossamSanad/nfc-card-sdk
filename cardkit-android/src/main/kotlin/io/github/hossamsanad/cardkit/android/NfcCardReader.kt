package io.github.hossamsanad.cardkit.android

import android.app.Activity
import android.nfc.NfcAdapter
import android.nfc.tech.IsoDep
import io.github.hossamsanad.cardkit.CardChannel
import io.github.hossamsanad.cardkit.CardKitException
import io.github.hossamsanad.cardkit.ExchangeListener
import io.github.hossamsanad.cardkit.TransportException
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * Waits for contactless cards while an activity is in the foreground and hands each one to
 * the caller as a [CardChannel].
 *
 * It uses Android's reader mode, which turns off peer-to-peer and card emulation while
 * active and skips the NDEF check that would otherwise spend the first exchanges on a
 * protocol smart cards do not speak.
 *
 * Call [start] in `onResume` and [stop] in `onPause`.
 */
public class NfcCardReader(private val activity: Activity) {
    private val adapter: NfcAdapter? = NfcAdapter.getDefaultAdapter(activity)

    /** Whether this device can read cards right now. */
    public enum class Availability {
        /** The device has no NFC hardware. */
        UNSUPPORTED,

        /** NFC is switched off in the system settings. */
        DISABLED,

        READY,
    }

    public val availability: Availability
        get() = when {
            adapter == null -> Availability.UNSUPPORTED
            !adapter.isEnabled -> Availability.DISABLED
            else -> Availability.READY
        }

    /**
     * Starts listening. Does nothing if [availability] is not [Availability.READY].
     *
     * Both callbacks run on a thread Android dedicates to the reader, never on the main
     * thread. The card is disconnected when [onCard] returns.
     *
     * @param listener receives the protocol trace of every card.
     * @param timeoutMillis how long a single command may take before the card counts as lost.
     * @param onFailure a card could not be read: it left the field, it is not an ISO-DEP
     * card, or [onCard] threw a [CardKitException].
     * @param onCard talks to the card.
     */
    public fun start(
        listener: ExchangeListener? = null,
        timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
        onFailure: (CardKitException) -> Unit = {},
        onCard: suspend (CardChannel) -> Unit,
    ) {
        val adapter = adapter?.takeIf { it.isEnabled } ?: return
        val callback = NfcAdapter.ReaderCallback { tag ->
            val isoDep = IsoDep.get(tag)
            if (isoDep == null) {
                onFailure(TransportException("this card does not speak ISO-DEP"))
                return@ReaderCallback
            }
            try {
                isoDep.connect()
                isoDep.timeout = timeoutMillis
                // Blocking is intended: Android keeps the card connected only while this
                // callback thread is busy with it.
                runBlocking { onCard(CardChannel(IsoDepTransport(isoDep), listener)) }
            } catch (lost: IOException) {
                onFailure(TransportException(lost.message ?: "could not connect to the card", lost))
            } catch (failure: CardKitException) {
                onFailure(failure)
            } finally {
                try {
                    isoDep.close()
                } catch (ignored: IOException) {
                    // The card is already gone.
                }
            }
        }
        adapter.enableReaderMode(activity, callback, READER_FLAGS, null)
    }

    /** Stops listening. Safe to call when not started. */
    public fun stop() {
        adapter?.disableReaderMode(activity)
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 5_000
        const val READER_FLAGS =
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
    }
}
