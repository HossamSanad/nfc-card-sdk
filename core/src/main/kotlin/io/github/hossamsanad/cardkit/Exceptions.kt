package io.github.hossamsanad.cardkit

/** Base class of every exception this library throws for a problem that is not a caller bug. */
public open class CardKitException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/**
 * The link to the card failed: the card left the field, the reader timed out, and so on.
 * [CardTransport] implementations wrap platform errors in this type.
 */
public class TransportException(message: String, cause: Throwable? = null) :
    CardKitException(message, cause)

/**
 * Bytes received from a card do not follow the expected encoding.
 *
 * Data from a card is untrusted input, so decoders report every violation with this exception
 * and never with an index or arithmetic error.
 *
 * @property offset position of the offending byte in the decoded input, when known.
 */
public class MalformedDataException(message: String, public val offset: Int? = null) :
    CardKitException(if (offset == null) message else "$message (at offset $offset)")

/** The card answered with a status word other than the one required. */
public class CardStatusException(public val statusWord: StatusWord) :
    CardKitException("card returned $statusWord: ${statusWord.description}")
