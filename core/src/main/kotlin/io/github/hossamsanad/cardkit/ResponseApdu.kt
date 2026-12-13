package io.github.hossamsanad.cardkit

/**
 * The two status bytes SW1 and SW2 that end every response APDU.
 *
 * @property value both bytes as one number, for example `0x9000`.
 */
@JvmInline
public value class StatusWord(public val value: Int) {
    init {
        require(value in 0..0xFFFF) { "status word out of range: $value" }
    }

    /** First status byte. */
    public val sw1: Int get() = value ushr 8

    /** Second status byte. */
    public val sw2: Int get() = value and 0xFF

    /** `9000`: the command completed normally. */
    public val isSuccess: Boolean get() = value == 0x9000

    /** `62xx` or `63xx`: the command completed with a warning. */
    public val isWarning: Boolean get() = sw1 == 0x62 || sw1 == 0x63

    /**
     * For `61xx`, the number of response bytes the card still holds and hands out through
     * GET RESPONSE; `null` for every other status. `6100` means 256.
     */
    public val remainingBytes: Int? get() = if (sw1 == 0x61) lengthFrom(sw2) else null

    /**
     * For `6Cxx`, the exact Le the card wants the command repeated with; `null` for every
     * other status. `6C00` means 256.
     */
    public val correctLength: Int? get() = if (sw1 == 0x6C) lengthFrom(sw2) else null

    /** A short English explanation of the status, for traces and error messages. */
    public val description: String
        get() = when {
            value == 0x9000 -> "success"
            sw1 == 0x61 -> "$remainingBytes more response bytes available"
            sw1 == 0x6C -> "wrong Le, exact length is $correctLength"
            value == 0x6283 -> "selected file deactivated"
            sw1 == 0x63 && (sw2 and 0xF0) == 0xC0 -> "verification failed, ${sw2 and 0x0F} tries left"
            value == 0x6700 -> "wrong length"
            value == 0x6982 -> "security status not satisfied"
            value == 0x6983 -> "authentication method blocked"
            value == 0x6985 -> "conditions of use not satisfied"
            value == 0x6A80 -> "incorrect data in command"
            value == 0x6A81 -> "function not supported"
            value == 0x6A82 -> "file or application not found"
            value == 0x6A83 -> "record not found"
            value == 0x6A86 -> "incorrect P1 or P2"
            value == 0x6A88 -> "referenced data not found"
            value == 0x6D00 -> "instruction not supported"
            value == 0x6E00 -> "class not supported"
            value == 0x6F00 -> "no precise diagnosis"
            sw1 == 0x62 || sw1 == 0x63 -> "warning"
            else -> "unknown status"
        }

    /** Four upper-case hexadecimal digits, for example `9000`. */
    override fun toString(): String = value.toString(16).uppercase().padStart(4, '0')

    public companion object {
        public val OK: StatusWord = StatusWord(0x9000)
        public val WRONG_LENGTH: StatusWord = StatusWord(0x6700)
        public val CONDITIONS_NOT_SATISFIED: StatusWord = StatusWord(0x6985)
        public val FILE_NOT_FOUND: StatusWord = StatusWord(0x6A82)
        public val RECORD_NOT_FOUND: StatusWord = StatusWord(0x6A83)
        public val INCORRECT_P1_P2: StatusWord = StatusWord(0x6A86)
        public val DATA_NOT_FOUND: StatusWord = StatusWord(0x6A88)
        public val INS_NOT_SUPPORTED: StatusWord = StatusWord(0x6D00)
        public val CLA_NOT_SUPPORTED: StatusWord = StatusWord(0x6E00)

        private fun lengthFrom(sw2: Int): Int = if (sw2 == 0) 256 else sw2
    }
}

/**
 * A response APDU: response data followed by a [StatusWord].
 *
 * @param bytes the response exactly as received. The array is copied.
 * @throws MalformedDataException if [bytes] is shorter than the two status bytes.
 */
public class ResponseApdu(bytes: ByteArray) {
    private val raw: ByteArray

    init {
        if (bytes.size < 2) {
            throw MalformedDataException("a response APDU has at least 2 bytes, got ${bytes.size}")
        }
        raw = bytes.copyOf()
    }

    /** Builds a response from its parts. */
    public constructor(data: ByteArray, statusWord: StatusWord) : this(
        data + byteArrayOf((statusWord.value ushr 8).toByte(), statusWord.value.toByte()),
    )

    /** A copy of the response data, without the status bytes. */
    public val data: ByteArray get() = raw.copyOfRange(0, raw.size - 2)

    /** The status the card reported. */
    public val statusWord: StatusWord
        get() = StatusWord(
            ((raw[raw.size - 2].toInt() and 0xFF) shl 8) or (raw[raw.size - 1].toInt() and 0xFF),
        )

    /** A copy of the whole response, data and status bytes. */
    public val bytes: ByteArray get() = raw.copyOf()

    /**
     * Returns this response if the card reported success.
     *
     * @throws CardStatusException for any status other than `9000`.
     */
    public fun requireSuccess(): ResponseApdu {
        if (!statusWord.isSuccess) throw CardStatusException(statusWord)
        return this
    }

    override fun equals(other: Any?): Boolean = other is ResponseApdu && raw.contentEquals(other.raw)

    override fun hashCode(): Int = raw.contentHashCode()

    /** Describes the length and the status only; response data may be personal data. */
    override fun toString(): String = "ResponseApdu(${raw.size - 2} bytes, SW=$statusWord)"
}
