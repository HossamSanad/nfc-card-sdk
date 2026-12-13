package io.github.hossamsanad.cardkit

import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * The raw link to a card: send command bytes, receive response bytes.
 *
 * This is the only thing a platform has to provide. On Android it wraps `IsoDep.transceive`,
 * on iOS an `NFCISO7816Tag`, in tests a [io.github.hossamsanad.cardkit.sim.SimulatedCard].
 */
public fun interface CardTransport {
    /**
     * Sends one command APDU and returns the card's complete answer, status bytes included.
     *
     * @throws TransportException if the link fails.
     */
    public suspend fun transceive(command: ByteArray): ByteArray
}

/**
 * One command and its answer as they crossed the link, for protocol traces.
 *
 * A trace holds everything the card and the application exchanged, including any PIN and any
 * personal data. Show it in debugging tools only and never write it to a shared log.
 *
 * @property command the command bytes as sent.
 * @property response the response bytes as received.
 * @property duration how long the card took to answer.
 */
public class ApduExchange(
    public val command: ByteArray,
    public val response: ByteArray,
    public val duration: Duration,
) {
    /** Two lines in the usual trace notation: `>>` for the command, `<<` for the response. */
    override fun toString(): String = ">> ${command.toHex(" ")}\n<< ${response.toHex(" ")}"
}

/** Receives every [ApduExchange] a [CardChannel] performs. */
public fun interface ExchangeListener {
    public fun onExchange(exchange: ApduExchange)
}

/**
 * Sends [CommandApdu]s over a [CardTransport] and takes care of the two status words that ask
 * the terminal to act before the answer is complete:
 *
 * - `61xx`: more response bytes are waiting. The channel fetches them with GET RESPONSE and
 *   returns one joined response.
 * - `6Cxx`: the expected length was wrong. The channel repeats the command once with the
 *   length the card named.
 *
 * Contact cards speaking T=0 rely on both; contactless cards rarely send them. Handling them
 * here means callers see the same behaviour on every card.
 *
 * A channel is not safe for concurrent use: a card processes one command at a time.
 *
 * @param transport the link to the card.
 * @param listener told about every exchange, including the ones the channel adds itself.
 * @param timeSource clock used to time exchanges; replaceable in tests.
 */
public class CardChannel(
    private val transport: CardTransport,
    private val listener: ExchangeListener? = null,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    /**
     * Sends a command and returns the complete response.
     *
     * The status word is returned as it is; use [ResponseApdu.requireSuccess] to insist on
     * `9000`.
     *
     * @throws TransportException if the link fails.
     * @throws MalformedDataException if the card sends fewer than two bytes or never stops
     * announcing more data.
     */
    public suspend fun transmit(command: CommandApdu): ResponseApdu {
        var response = exchange(command)

        response.statusWord.correctLength?.let { exact ->
            response = exchange(command.withNe(exact))
        }

        if (response.statusWord.remainingBytes == null) return response

        var collected = ByteArray(0)
        var rounds = 0
        while (true) {
            val remaining = response.statusWord.remainingBytes ?: break
            if (++rounds > MAX_GET_RESPONSE_ROUNDS) {
                throw MalformedDataException("card keeps announcing more response data")
            }
            collected += response.data
            // GET RESPONSE goes out in the interindustry class, on the logical channel (the
            // two low bits) of the command it completes.
            response = exchange(CommandApdu(command.cla and 0x03, Iso7816.INS_GET_RESPONSE, ne = remaining))
        }
        return ResponseApdu(collected + response.data, response.statusWord)
    }

    private suspend fun exchange(command: CommandApdu): ResponseApdu {
        val commandBytes = command.encode()
        val mark = timeSource.markNow()
        val responseBytes = transport.transceive(commandBytes)
        listener?.onExchange(ApduExchange(commandBytes, responseBytes, mark.elapsedNow()))
        return ResponseApdu(responseBytes)
    }

    private companion object {
        // 256 rounds of up to 256 bytes each is more than an extended response can hold.
        const val MAX_GET_RESPONSE_ROUNDS = 256
    }
}
