package io.github.hossamsanad.cardkit.android

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import io.github.hossamsanad.cardkit.CardKitException
import io.github.hossamsanad.cardkit.CardTransport
import kotlinx.coroutines.runBlocking

/**
 * Makes the phone answer a reader as if it were a card (host card emulation). Each command
 * APDU the reader sends is passed to a [CardTransport], and what it returns goes back to the
 * reader.
 *
 * A subclass supplies the card and is declared in the app's manifest with the
 * `BIND_NFC_SERVICE` permission and an `apduservice` resource listing the application
 * identifiers it answers for.
 *
 * Android delivers commands on the main thread and the reader waits for the answer, so the
 * card must respond without blocking: an in-memory card such as
 * [io.github.hossamsanad.cardkit.sim.SimulatedCard] is the intended use.
 */
public abstract class CardEmulationService : HostApduService() {
    private val card: CardTransport by lazy { createCard() }

    /** Creates the card this service emulates. Called once, on the first command. */
    protected abstract fun createCard(): CardTransport

    /** The reader went away or selected another application. Reset per-session state here. */
    protected open fun onCardDeactivated(card: CardTransport) {}

    final override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        if (commandApdu == null) return NO_PRECISE_DIAGNOSIS
        return try {
            runBlocking { card.transceive(commandApdu) }
        } catch (failure: CardKitException) {
            NO_PRECISE_DIAGNOSIS
        }
    }

    final override fun onDeactivated(reason: Int) {
        onCardDeactivated(card)
    }

    private companion object {
        /** Status word 6F00. */
        val NO_PRECISE_DIAGNOSIS = byteArrayOf(0x6F, 0x00)
    }
}
