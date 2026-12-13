package io.github.hossamsanad.cardkit

/** The class of a BER tag, held in the two highest bits of its first byte. */
public enum class TagClass { UNIVERSAL, APPLICATION, CONTEXT_SPECIFIC, PRIVATE }

/**
 * A BER-TLV tag of one to three bytes, as used by ISO/IEC 7816 and EMV.
 *
 * @property value the tag bytes read as one big-endian number: `0x84`, `0x9F26`, `0xDF8101`.
 * @throws IllegalArgumentException if [value] is not a well-formed tag.
 */
@JvmInline
public value class Tag(public val value: Int) {
    init {
        require(isWellFormed(value)) { "not a well-formed BER tag: ${value.toString(16)}" }
    }

    /** Number of bytes in the encoded tag. */
    public val size: Int
        get() = when {
            value <= 0xFF -> 1
            value <= 0xFFFF -> 2
            else -> 3
        }

    /** The encoded tag. */
    public val bytes: ByteArray
        get() {
            val length = size
            return ByteArray(length) { index -> (value ushr (8 * (length - 1 - index))).toByte() }
        }

    /** Whether the value of an object with this tag is itself a sequence of TLV objects. */
    public val isConstructed: Boolean get() = firstByte and 0x20 != 0

    /** The class of the tag. */
    public val tagClass: TagClass get() = TagClass.entries[firstByte ushr 6]

    private val firstByte: Int get() = value ushr (8 * (size - 1))

    /** Upper-case hexadecimal, for example `9F26`. */
    override fun toString(): String = bytes.toHex()

    public companion object {
        /** Parses a tag written in hexadecimal, for example `"9F26"`. */
        public fun of(hex: String): Tag {
            val bytes = hex.hexToBytes()
            require(bytes.size in 1..MAX_TAG_BYTES) { "a tag has 1 to 3 bytes: $hex" }
            return Tag(bytes.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) })
        }

        internal const val MAX_TAG_BYTES = 3

        private fun isWellFormed(value: Int): Boolean {
            if (value !in 1..0xFFFFFF) return false
            val b0: Int
            val rest: IntArray
            when {
                value <= 0xFF -> { b0 = value; rest = intArrayOf() }
                value <= 0xFFFF -> { b0 = value ushr 8; rest = intArrayOf(value and 0xFF) }
                else -> {
                    b0 = value ushr 16
                    rest = intArrayOf((value ushr 8) and 0xFF, value and 0xFF)
                }
            }
            // The five low bits of the first byte are either the tag number or, when all set,
            // the announcement that the number follows in further bytes.
            val announcesMore = b0 and 0x1F == 0x1F
            if (rest.isEmpty()) return !announcesMore
            if (!announcesMore) return false
            // Bit 8 marks "another byte follows": set on every byte but the last.
            for (index in rest.indices) {
                val continues = rest[index] and 0x80 != 0
                if (continues != (index < rest.lastIndex)) return false
            }
            // The first following byte must carry part of the number.
            return rest[0] and 0x7F != 0
        }
    }
}

/**
 * A BER-TLV data object: a [Tag], a length and a value. Smart cards answer most commands with
 * these, nested inside each other.
 *
 * Decoding accepts what cards send in practice: definite lengths in any valid form and `00`
 * filler bytes between objects. The indefinite length form is rejected, as ISO/IEC 7816-4
 * requires. Encoding always produces the shortest length form.
 */
public sealed class Tlv {
    /** The tag of this object. */
    public abstract val tag: Tag

    /** A copy of the value field. For a constructed object this is its encoded children. */
    public abstract val value: ByteArray

    /** A data object whose value is plain bytes. */
    public class Primitive(override val tag: Tag, value: ByteArray) : Tlv() {
        private val content: ByteArray = value.copyOf()

        init {
            require(!tag.isConstructed) { "tag $tag is constructed; use Tlv.Constructed" }
        }

        override val value: ByteArray get() = content.copyOf()
    }

    /** A data object whose value is a sequence of further data objects. */
    public class Constructed(override val tag: Tag, children: List<Tlv>) : Tlv() {
        /** The nested objects, in order. */
        public val children: List<Tlv> = children.toList()

        init {
            require(tag.isConstructed) { "tag $tag is primitive; use Tlv.Primitive" }
        }

        override val value: ByteArray
            get() = children.fold(ByteArray(0)) { acc, child -> acc + child.encode() }
    }

    /** Encodes this object, with the shortest possible length field. */
    public fun encode(): ByteArray {
        val content = value
        return tag.bytes + encodeLength(content.size) + content
    }

    /**
     * Returns the first object with the given tag, looking at this object and then depth-first
     * through everything nested in it, or `null` if there is none.
     */
    public fun find(tag: Tag): Tlv? {
        if (this.tag == tag) return this
        if (this is Constructed) {
            for (child in children) {
                child.find(tag)?.let { return it }
            }
        }
        return null
    }

    override fun equals(other: Any?): Boolean = other is Tlv && encode().contentEquals(other.encode())

    override fun hashCode(): Int = encode().contentHashCode()

    /** Describes the shape only; values may be personal data. */
    override fun toString(): String = when (this) {
        is Primitive -> "Tlv($tag, ${value.size} bytes)"
        is Constructed -> "Tlv($tag, ${children.size} children)"
    }

    public companion object {
        /** Nesting depth [parse] accepts unless told otherwise. Real card data stays below 5. */
        public const val DEFAULT_MAX_DEPTH: Int = 8

        /**
         * Decodes a sequence of data objects that fills [bytes] completely.
         *
         * @param maxDepth how many constructed objects may be nested inside each other. The
         * limit keeps hostile input from exhausting the stack.
         * @throws MalformedDataException if the bytes are not valid BER-TLV.
         */
        public fun parse(bytes: ByteArray, maxDepth: Int = DEFAULT_MAX_DEPTH): List<Tlv> {
            require(maxDepth >= 0) { "maxDepth must not be negative" }
            return TlvReader(bytes, maxDepth).readAll(0, bytes.size, depth = 0)
        }

        private fun encodeLength(length: Int): ByteArray = when {
            length < 0x80 -> byteArrayOf(length.toByte())
            length <= 0xFF -> byteArrayOf(0x81.toByte(), length.toByte())
            length <= 0xFFFF -> byteArrayOf(0x82.toByte(), (length ushr 8).toByte(), length.toByte())
            length <= 0xFFFFFF -> byteArrayOf(
                0x83.toByte(), (length ushr 16).toByte(), (length ushr 8).toByte(), length.toByte(),
            )
            else -> byteArrayOf(
                0x84.toByte(),
                (length ushr 24).toByte(), (length ushr 16).toByte(), (length ushr 8).toByte(), length.toByte(),
            )
        }
    }
}

/** Returns the first object with the given tag anywhere in the list, searching depth-first. */
public fun List<Tlv>.find(tag: Tag): Tlv? {
    for (item in this) {
        item.find(tag)?.let { return it }
    }
    return null
}

/**
 * The decoder. Every read is checked against the end of the enclosing object first, so no
 * input can make it read out of bounds or allocate more than the input's own size.
 */
private class TlvReader(private val bytes: ByteArray, private val maxDepth: Int) {

    fun readAll(start: Int, end: Int, depth: Int): List<Tlv> {
        val result = ArrayList<Tlv>()
        var position = start
        while (position < end) {
            // ISO/IEC 7816-4 allows 00 bytes before, between and after data objects.
            if (bytes[position] == 0.toByte()) {
                position++
                continue
            }

            val tagStart = position
            val tag = readTag(position, end)
            position += tag.size

            if (position >= end) throw MalformedDataException("length field missing", position)
            val lengthStart = position
            val first = bytes[position++].toInt() and 0xFF
            val length: Int
            if (first < 0x80) {
                length = first
            } else {
                val count = first and 0x7F
                if (count == 0) {
                    throw MalformedDataException("indefinite length is not allowed", lengthStart)
                }
                if (count > 4) {
                    throw MalformedDataException("length field of $count bytes is too long", lengthStart)
                }
                if (count > end - position) {
                    throw MalformedDataException("length field cut off", lengthStart)
                }
                var wide = 0L
                repeat(count) { wide = (wide shl 8) or (bytes[position++].toLong() and 0xFF) }
                // Compare as Long: a four-byte length can exceed Int range.
                if (wide > end - position) {
                    throw MalformedDataException("value of $wide bytes runs past the end", lengthStart)
                }
                length = wide.toInt()
            }
            if (length > end - position) {
                throw MalformedDataException("value of $length bytes runs past the end", lengthStart)
            }

            val valueEnd = position + length
            result += if (tag.isConstructed) {
                if (depth >= maxDepth) {
                    throw MalformedDataException("nested deeper than $maxDepth levels", tagStart)
                }
                Tlv.Constructed(tag, readAll(position, valueEnd, depth + 1))
            } else {
                Tlv.Primitive(tag, bytes.copyOfRange(position, valueEnd))
            }
            position = valueEnd
        }
        return result
    }

    private fun readTag(start: Int, end: Int): Tag {
        var value = bytes[start].toInt() and 0xFF
        var size = 1
        if (value and 0x1F == 0x1F) {
            while (true) {
                if (start + size >= end) throw MalformedDataException("tag cut off", start)
                if (size == Tag.MAX_TAG_BYTES) {
                    throw MalformedDataException("tag longer than ${Tag.MAX_TAG_BYTES} bytes", start)
                }
                val next = bytes[start + size].toInt() and 0xFF
                value = (value shl 8) or next
                size++
                if (next and 0x80 == 0) break
            }
        }
        return try {
            Tag(value)
        } catch (invalid: IllegalArgumentException) {
            throw MalformedDataException(invalid.message ?: "malformed tag", start)
        }
    }
}
