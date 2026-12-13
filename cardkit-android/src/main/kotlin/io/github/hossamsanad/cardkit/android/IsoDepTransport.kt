package io.github.hossamsanad.cardkit.android

import android.nfc.tech.IsoDep
import io.github.hossamsanad.cardkit.CardTransport
import io.github.hossamsanad.cardkit.TransportException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A [CardTransport] over a contactless card that Android has discovered as ISO-DEP
 * (ISO/IEC 14443-4).
 *
 * @param isoDep a connected [IsoDep]. The caller connects and closes it.
 * @param ioDispatcher where the blocking `transceive` call runs.
 */
public class IsoDepTransport(
    private val isoDep: IsoDep,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CardTransport {

    override suspend fun transceive(command: ByteArray): ByteArray = withContext(ioDispatcher) {
        val limit = isoDep.maxTransceiveLength
        if (command.size > limit) {
            throw TransportException("command of ${command.size} bytes exceeds this phone's limit of $limit")
        }
        try {
            isoDep.transceive(command)
        } catch (lost: IOException) {
            // Includes TagLostException: the card left the field.
            throw TransportException(lost.message ?: "communication with the card failed", lost)
        } catch (stale: SecurityException) {
            // Android invalidates a Tag object once the card has been removed and presented again.
            throw TransportException("the card was removed", stale)
        }
    }
}
