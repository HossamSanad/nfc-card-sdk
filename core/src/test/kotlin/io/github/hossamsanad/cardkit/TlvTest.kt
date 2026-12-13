package io.github.hossamsanad.cardkit

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TagTest {
    @Test
    fun `reads class and form from the first byte`() {
        assertEquals(TagClass.APPLICATION, Tag(0x6F).tagClass)
        assertTrue(Tag(0x6F).isConstructed)
        assertEquals(TagClass.CONTEXT_SPECIFIC, Tag(0x84).tagClass)
        assertFalse(Tag(0x84).isConstructed)
        assertEquals(TagClass.UNIVERSAL, Tag(0x30).tagClass)
        assertEquals(TagClass.PRIVATE, Tag(0xDF8101).tagClass)
        assertTrue(Tag(0xBF0C).isConstructed)
        assertFalse(Tag(0x9F26).isConstructed)
    }

    @Test
    fun `encodes one to three bytes`() {
        assertEquals("84", Tag(0x84).bytes.toHex())
        assertEquals("9F26", Tag(0x9F26).bytes.toHex())
        assertEquals("DF8101", Tag(0xDF8101).bytes.toHex())
        assertEquals(3, Tag(0xDF8101).size)
        assertEquals(Tag(0x9F26), Tag.of("9f 26"))
        assertEquals("9F26", Tag(0x9F26).toString())
    }

    @Test
    fun `accepts EMV tags that use the long form for a small number`() {
        // 9F02 (amount) has tag number 2, which would fit one byte. EMV uses it anyway.
        assertEquals(2, Tag(0x9F02).size)
    }

    @Test
    fun `rejects numbers that are not a tag`() {
        val invalid = listOf(
            0x00,       // no tag
            0x1F,       // announces more bytes, has none
            0x9F,       // same
            0x8426,     // first byte does not announce a second
            0x9F80,     // last byte still says "more follows"
            0xDF0101,   // middle byte lacks the "more follows" bit
            0xDF8001,   // first following byte carries no part of the number
            0x1000000,  // four bytes
            -1,
        )
        for (value in invalid) {
            assertFailsWith<IllegalArgumentException>("accepted ${value.toString(16)}") { Tag(value) }
        }
    }
}

class TlvTest {
    private fun parse(hex: String, maxDepth: Int = Tlv.DEFAULT_MAX_DEPTH) = Tlv.parse(hex.hexToBytes(), maxDepth)

    @Test
    fun `parses a nested file control information template`() {
        // 6F { 84 <AID>, A5 { 50 "HI" } }
        val fci = parse("6F 0E 84 06 F00000000101 A5 04 50 02 4849").single()

        assertIs<Tlv.Constructed>(fci)
        assertEquals(Tag(0x6F), fci.tag)
        assertEquals(listOf(Tag(0x84), Tag(0xA5)), fci.children.map { it.tag })
        assertEquals("F00000000101", fci.children[0].value.toHex())
        assertEquals("HI", fci.find(Tag(0x50))?.value?.decodeToString())
    }

    @Test
    fun `parses several objects in a row`() {
        val objects = parse("5A 02 1234 9F36 02 002A 5F24 03 301231")
        assertEquals(listOf(Tag(0x5A), Tag(0x9F36), Tag(0x5F24)), objects.map { it.tag })
        assertEquals("002A", objects[1].value.toHex())
    }

    @Test
    fun `parses two- and three-byte tags`() {
        val template = parse("BF0C 05 9F4D 02 0B0A").single()
        assertIs<Tlv.Constructed>(template)
        assertEquals("0B0A", template.children.single().value.toHex())

        val private = parse("DF8101 01 FF").single()
        assertEquals(Tag(0xDF8101), private.tag)
        assertEquals("FF", private.value.toHex())
    }

    @Test
    fun `parses long-form lengths`() {
        val twoHundred = ByteArray(200) { 0x5A }
        assertEquals(200, Tlv.parse("5381C8".hexToBytes() + twoHundred).single().value.size)

        val threeHundred = ByteArray(300) { 0x5A }
        assertEquals(300, Tlv.parse("5382012C".hexToBytes() + threeHundred).single().value.size)
    }

    @Test
    fun `accepts a length written longer than necessary`() {
        // BER allows 81 02 where 02 would do, and some cards do it.
        assertEquals("1234", parse("5A 81 02 1234").single().value.toHex())
    }

    @Test
    fun `accepts a zero-length value`() {
        assertEquals(0, parse("5A 00").single().value.size)
        val empty = parse("6F 00").single()
        assertIs<Tlv.Constructed>(empty)
        assertTrue(empty.children.isEmpty())
    }

    @Test
    fun `skips 00 filler before between and after objects`() {
        val objects = parse("00 00 5A 01 11 00 9F36 01 22 00 00")
        assertEquals(listOf(Tag(0x5A), Tag(0x9F36)), objects.map { it.tag })
        assertTrue(parse("").isEmpty())
        assertTrue(parse("00 00").isEmpty())
    }

    @Test
    fun `find searches depth-first and returns null when absent`() {
        val objects = parse("6F 0E 84 06 F00000000101 A5 04 50 02 4849 5A 01 11")
        assertNotNull(objects.find(Tag(0x50)))
        assertEquals("11", objects.find(Tag(0x5A))?.value?.toHex())
        assertNull(objects.find(Tag(0x9F26)))
    }

    @Test
    fun `encode chooses the shortest length form`() {
        fun header(size: Int) = Tlv.Primitive(Tag(0x53), ByteArray(size)).encode().copyOfRange(0, 4).toHex()
        assertEquals("537F", header(127).take(4))
        assertEquals("538180", header(128).take(6))
        assertEquals("5381FF", header(255).take(6))
        assertEquals("53820100", header(256))
        assertEquals("5382FFFF", header(65535))
        assertEquals("5383010000", Tlv.Primitive(Tag(0x53), ByteArray(65536)).encode().copyOfRange(0, 5).toHex())
    }

    @Test
    fun `encode reproduces a canonical input byte for byte`() {
        val hex = "6F0E8406F00000000101A50450024849"
        assertEquals(hex, parse(hex).single().encode().toHex())
    }

    @Test
    fun `random trees survive encode then parse`() {
        val random = Random(20261207)
        repeat(200) {
            val tree = randomTlv(random, depth = 0)
            assertEquals(listOf(tree), Tlv.parse(tree.encode()), "tree ${tree.encode().toHex()}")
        }
    }

    private fun randomTlv(random: Random, depth: Int): Tlv {
        val primitiveTags = listOf(0x5A, 0x84, 0x9F26, 0x5F24, 0xDF8101)
        val constructedTags = listOf(0x6F, 0xA5, 0x70, 0xBF0C, 0xFF8101)
        return if (depth < 4 && random.nextInt(3) == 0) {
            val children = List(random.nextInt(4)) { randomTlv(random, depth + 1) }
            Tlv.Constructed(Tag(constructedTags.random(random)), children)
        } else {
            // 0, short-form and long-form lengths all occur.
            val size = listOf(0, 1, 127, 128, 255, 256, 300).random(random)
            Tlv.Primitive(Tag(primitiveTags.random(random)), random.nextBytes(size))
        }
    }

    @Test
    fun `rejects malformed input with MalformedDataException`() {
        val malformed = mapOf(
            "tag only" to "5A",
            "multi-byte tag cut off" to "9F",
            "tag of four bytes" to "9F818101 00",
            "tag whose number starts with 80" to "9F8001 00",
            "indefinite length" to "30 80 0000",
            "length of five bytes" to "5A 85 0000000001 00",
            "length field cut off" to "5A 82 01",
            "value cut off" to "5A 05 0102",
            "long-form value cut off" to "5A 81 05 0102",
            "length beyond Int range" to "5A 84 FFFFFFFF 00",
            "length of two gigabytes" to "5A 84 7FFFFFFF 00",
            "child runs past its parent" to "6F 03 84 05 0102030405",
            "child cut off inside its parent" to "6F 02 84 01 FF",
        )
        for ((name, hex) in malformed) {
            assertFailsWith<MalformedDataException>(name) { parse(hex) }
        }
    }

    @Test
    fun `reports where the input went wrong`() {
        val failure = assertFailsWith<MalformedDataException> { parse("5A 01 11 30 80") }
        assertEquals(4, failure.offset)
    }

    @Test
    fun `limits nesting depth`() {
        fun nested(levels: Int): String = if (levels == 0) "" else {
            val inner = nested(levels - 1)
            "E0" + (inner.length / 2).toString(16).padStart(2, '0') + inner
        }
        assertEquals(1, parse(nested(8), maxDepth = 8).size)
        assertFailsWith<MalformedDataException> { parse(nested(9), maxDepth = 8) }
        assertFailsWith<MalformedDataException> { parse("E0 00", maxDepth = 0) }
        assertEquals(1, parse("5A 00", maxDepth = 0).size)
    }

    @Test
    fun `never fails with anything but MalformedDataException on arbitrary bytes`() {
        val random = Random(7816)
        repeat(20_000) {
            val bytes = random.nextBytes(random.nextInt(0, 24))
            try {
                Tlv.parse(bytes)
            } catch (expected: MalformedDataException) {
                // The only acceptable way to refuse input.
            }
        }
    }

    @Test
    fun `constructors enforce the form the tag declares`() {
        assertFailsWith<IllegalArgumentException> { Tlv.Primitive(Tag(0x6F), ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { Tlv.Constructed(Tag(0x84), emptyList()) }
    }

    @Test
    fun `values are isolated from the caller's array`() {
        val bytes = byteArrayOf(1, 2)
        val tlv = Tlv.Primitive(Tag(0x5A), bytes)
        bytes[0] = 99
        tlv.value[1] = 99
        assertEquals("0102", tlv.value.toHex())
    }

    @Test
    fun `toString leaves values out`() {
        assertEquals("Tlv(5A, 2 bytes)", Tlv.Primitive(Tag(0x5A), byteArrayOf(1, 2)).toString())
        assertEquals("Tlv(6F, 0 children)", Tlv.Constructed(Tag(0x6F), emptyList()).toString())
    }
}
