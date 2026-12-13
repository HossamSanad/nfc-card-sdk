package io.github.hossamsanad.cardkit.nativecore

import io.github.hossamsanad.cardkit.MalformedDataException
import io.github.hossamsanad.cardkit.Tag
import io.github.hossamsanad.cardkit.Tlv
import io.github.hossamsanad.cardkit.nativecore.ffi.TlvEntry
import io.github.hossamsanad.cardkit.nativecore.ffi.TlvParseException
import io.github.hossamsanad.cardkit.nativecore.ffi.parseTlv

/**
 * The BER-TLV decoder implemented in Rust, with the same contract as [Tlv.parse]: the same
 * trees for valid input and a [MalformedDataException] at the same offset for invalid input.
 *
 * The shared Rust code is what the Swift package uses too, so both platforms decode card data
 * with one implementation. The native library `cardkit_ffi` must be loadable by JNA.
 */
public object NativeTlv {
    /**
     * Decodes a sequence of data objects that fills [bytes] completely.
     *
     * @param maxDepth how many constructed objects may be nested inside each other, 0 to 255.
     * @throws MalformedDataException if the bytes are not valid BER-TLV.
     */
    public fun parse(bytes: ByteArray, maxDepth: Int = Tlv.DEFAULT_MAX_DEPTH): List<Tlv> {
        require(maxDepth in 0..255) { "maxDepth must be 0 to 255" }
        val entries = try {
            parseTlv(bytes, maxDepth.toUByte())
        } catch (malformed: TlvParseException.Malformed) {
            throw MalformedDataException(malformed.reason, malformed.offset.toInt())
        }
        return TreeBuilder(entries).level(depth = 0)
    }

    /**
     * Rebuilds the tree from the flat, document-order list: an entry's children are the
     * entries that follow it with a greater depth. Recursion is bounded by `maxDepth`.
     */
    private class TreeBuilder(private val entries: List<TlvEntry>) {
        private var index = 0

        fun level(depth: Int): List<Tlv> {
            val result = ArrayList<Tlv>()
            while (index < entries.size && entries[index].depth.toInt() == depth) {
                val entry = entries[index++]
                val tag = Tag(entry.tag.toInt())
                result += if (entry.constructed) {
                    Tlv.Constructed(tag, level(depth + 1))
                } else {
                    Tlv.Primitive(tag, entry.value)
                }
            }
            return result
        }
    }
}
