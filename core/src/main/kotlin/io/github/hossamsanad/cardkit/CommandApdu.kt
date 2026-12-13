package io.github.hossamsanad.cardkit

/**
 * A command APDU as defined by ISO/IEC 7816-4: a four-byte header, optional command data and
 * an optional expected response length.
 *
 * The class holds the logical fields. [encode] chooses the wire format: the short form when it
 * fits, the extended form when the data is longer than 255 bytes or more than 256 response
 * bytes are expected.
 *
 * | Case | Data | Ne  | Short encoding            | Extended encoding                  |
 * |------|------|-----|---------------------------|------------------------------------|
 * | 1    | no   | no  | `CLA INS P1 P2`           |                                    |
 * | 2    | no   | yes | `CLA INS P1 P2 Le`        | `CLA INS P1 P2 00 Le Le`           |
 * | 3    | yes  | no  | `CLA INS P1 P2 Lc data`   | `CLA INS P1 P2 00 Lc Lc data`      |
 * | 4    | yes  | yes | `CLA INS P1 P2 Lc data Le`| `CLA INS P1 P2 00 Lc Lc data Le Le`|
 *
 * @property cla class byte, 0 to 255.
 * @property ins instruction byte, 0 to 255.
 * @property p1 first parameter byte, 0 to 255.
 * @property p2 second parameter byte, 0 to 255.
 * @property ne maximum number of response data bytes expected, 1 to 65536, or `null` when no
 * response data is expected. 256 is encoded as `Le = 00` in the short form and 65536 as
 * `Le = 0000` in the extended form.
 * @param data command data, at most 65535 bytes. The array is copied.
 */
public class CommandApdu(
    public val cla: Int,
    public val ins: Int,
    public val p1: Int = 0,
    public val p2: Int = 0,
    data: ByteArray = ByteArray(0),
    public val ne: Int? = null,
) {
    private val body: ByteArray = data.copyOf()

    init {
        require(cla in 0..0xFF) { "CLA out of range: $cla" }
        require(ins in 0..0xFF) { "INS out of range: $ins" }
        require(p1 in 0..0xFF) { "P1 out of range: $p1" }
        require(p2 in 0..0xFF) { "P2 out of range: $p2" }
        require(body.size <= MAX_DATA_LENGTH) { "command data too long: ${body.size} bytes" }
        require(ne == null || ne in 1..MAX_NE_EXTENDED) { "Ne out of range: $ne" }
    }

    /** A copy of the command data. Empty when the command carries none. */
    public val data: ByteArray get() = body.copyOf()

    /** Number of command data bytes (Nc). */
    public val nc: Int get() = body.size

    /** Whether [encode] uses extended length fields. */
    public val isExtended: Boolean get() = body.size > MAX_DATA_SHORT || (ne ?: 0) > MAX_NE_SHORT

    /** Returns the same command with a different expected response length. */
    public fun withNe(ne: Int?): CommandApdu = CommandApdu(cla, ins, p1, p2, body, ne)

    /** Encodes the command for transmission. */
    public fun encode(): ByteArray {
        val extended = isExtended
        val lcSize = if (body.isEmpty()) 0 else if (extended) 2 else 1
        val leSize = if (ne == null) 0 else if (extended) 2 else 1
        // The extended form starts its length fields with a single 00 marker byte.
        val markerSize = if (extended) 1 else 0
        val out = ByteArray(HEADER_LENGTH + markerSize + lcSize + body.size + leSize)

        out[0] = cla.toByte()
        out[1] = ins.toByte()
        out[2] = p1.toByte()
        out[3] = p2.toByte()
        var position = HEADER_LENGTH + markerSize

        if (body.isNotEmpty()) {
            if (extended) {
                out[position++] = (body.size ushr 8).toByte()
            }
            out[position++] = body.size.toByte()
            body.copyInto(out, position)
            position += body.size
        }
        if (ne != null) {
            // 256 and 65536 wrap to zero here, which is exactly how they are encoded.
            if (extended) {
                out[position++] = (ne ushr 8).toByte()
            }
            out[position] = ne.toByte()
        }
        return out
    }

    override fun equals(other: Any?): Boolean =
        other is CommandApdu &&
            cla == other.cla && ins == other.ins && p1 == other.p1 && p2 == other.p2 &&
            ne == other.ne && body.contentEquals(other.body)

    override fun hashCode(): Int {
        var result = cla
        result = 31 * result + ins
        result = 31 * result + p1
        result = 31 * result + p2
        result = 31 * result + (ne ?: 0)
        result = 31 * result + body.contentHashCode()
        return result
    }

    /**
     * Describes the header and the lengths only. Command data can hold a PIN or a key, so it
     * is left out of anything that might reach a log.
     */
    override fun toString(): String {
        val header = byteArrayOf(cla.toByte(), ins.toByte(), p1.toByte(), p2.toByte()).toHex()
        return "CommandApdu($header, Nc=$nc, Ne=${ne ?: "none"})"
    }

    public companion object {
        private const val HEADER_LENGTH = 4
        private const val MAX_DATA_SHORT = 255
        private const val MAX_DATA_LENGTH = 65535

        /** Largest [ne] that fits the short encoding. */
        public const val MAX_NE_SHORT: Int = 256

        /** Largest [ne] that fits the extended encoding. */
        public const val MAX_NE_EXTENDED: Int = 65536

        /**
         * Decodes a command APDU in short or extended form.
         *
         * @throws IllegalArgumentException if the bytes are not a well-formed command APDU.
         */
        public fun parse(bytes: ByteArray): CommandApdu {
            require(bytes.size >= HEADER_LENGTH) {
                "a command APDU has at least 4 bytes, got ${bytes.size}"
            }
            val cla = bytes[0].toInt() and 0xFF
            val ins = bytes[1].toInt() and 0xFF
            val p1 = bytes[2].toInt() and 0xFF
            val p2 = bytes[3].toInt() and 0xFF
            val bodyLength = bytes.size - HEADER_LENGTH

            if (bodyLength == 0) return CommandApdu(cla, ins, p1, p2)

            val first = bytes[4].toInt() and 0xFF
            if (bodyLength == 1) {
                return CommandApdu(cla, ins, p1, p2, ne = if (first == 0) MAX_NE_SHORT else first)
            }

            if (first != 0) {
                // Short form: `first` is Lc.
                val data = { bytes.copyOfRange(5, 5 + first) }
                return when (bodyLength) {
                    1 + first -> CommandApdu(cla, ins, p1, p2, data())
                    2 + first -> {
                        val le = bytes[bytes.size - 1].toInt() and 0xFF
                        CommandApdu(cla, ins, p1, p2, data(), if (le == 0) MAX_NE_SHORT else le)
                    }
                    else -> throw IllegalArgumentException(
                        "Lc is $first but ${bodyLength - 1} bytes follow it",
                    )
                }
            }

            // Extended form: a 00 marker, then two-byte length fields.
            require(bodyLength >= 3) { "extended APDU is cut off after the 00 marker" }
            val length = u16(bytes, 5)
            if (bodyLength == 3) {
                return CommandApdu(cla, ins, p1, p2, ne = if (length == 0) MAX_NE_EXTENDED else length)
            }
            require(length != 0) { "extended Lc must not be zero" }
            val data = { bytes.copyOfRange(7, 7 + length) }
            return when (bodyLength) {
                3 + length -> CommandApdu(cla, ins, p1, p2, data())
                5 + length -> {
                    val le = u16(bytes, bytes.size - 2)
                    CommandApdu(cla, ins, p1, p2, data(), if (le == 0) MAX_NE_EXTENDED else le)
                }
                else -> throw IllegalArgumentException(
                    "extended Lc is $length but ${bodyLength - 3} bytes follow it",
                )
            }
        }

        private fun u16(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }
}
