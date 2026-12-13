package io.github.hossamsanad.cardkit.nativecore

import io.github.hossamsanad.cardkit.MalformedDataException
import io.github.hossamsanad.cardkit.Tag
import io.github.hossamsanad.cardkit.Tlv
import io.github.hossamsanad.cardkit.find
import io.github.hossamsanad.cardkit.hexToBytes
import io.github.hossamsanad.cardkit.toHex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NativeTlvTest {
    @Test
    fun `builds the same tree types as the Kotlin decoder`() {
        val objects = NativeTlv.parse("6F 0E 84 06 F00000000101 A5 04 50 02 4849 5A 01 11".hexToBytes())

        assertEquals(listOf(Tag(0x6F), Tag(0x5A)), objects.map { it.tag })
        val fci = assertIs<Tlv.Constructed>(objects[0])
        assertEquals(listOf(Tag(0x84), Tag(0xA5)), fci.children.map { it.tag })
        assertEquals("HI", objects.find(Tag(0x50))?.value?.decodeToString())
    }

    @Test
    fun `reports malformed input as MalformedDataException with the offset`() {
        val failure = assertFailsWith<MalformedDataException> { NativeTlv.parse("5A 01 11 30 80".hexToBytes()) }
        assertEquals(4, failure.offset)
        assertEquals("indefinite length is not allowed (at offset 4)", failure.message)
    }

    @Test
    fun `honours the depth limit`() {
        assertFailsWith<MalformedDataException> { NativeTlv.parse("E0 02 E0 00".hexToBytes(), maxDepth = 1) }
        assertEquals(1, NativeTlv.parse("E0 02 E0 00".hexToBytes(), maxDepth = 2).size)
    }

    /** What a decoder made of an input: the re-encoded trees, or the offset it rejected. */
    private fun outcome(decode: () -> List<Tlv>): String = try {
        "ok " + decode().joinToString(" ") { it.encode().toHex() }
    } catch (malformed: MalformedDataException) {
        "malformed at ${malformed.offset}"
    }

    private fun assertSameOutcome(input: ByteArray, maxDepth: Int) {
        assertEquals(
            outcome { Tlv.parse(input, maxDepth) },
            outcome { NativeTlv.parse(input, maxDepth) },
            "decoders disagree on ${input.toHex()} with maxDepth $maxDepth",
        )
    }

    @Test
    fun `agrees with the Kotlin decoder on random bytes`() {
        val random = Random(7816)
        repeat(50_000) {
            assertSameOutcome(random.nextBytes(random.nextInt(0, 24)), maxDepth = random.nextInt(0, 5))
        }
    }

    @Test
    fun `agrees with the Kotlin decoder on valid trees and on trees with one byte changed`() {
        val random = Random(20261207)
        var accepted = 0
        repeat(5_000) {
            val encoded = randomTlv(random, depth = 0).encode()
            assertSameOutcome(encoded, maxDepth = 8)

            val damaged = encoded.copyOf()
            damaged[random.nextInt(damaged.size)] = random.nextInt(256).toByte()
            assertSameOutcome(damaged, maxDepth = random.nextInt(0, 9))
            if (runCatching { Tlv.parse(damaged) }.isSuccess) accepted++
        }
        // The damaged inputs must exercise both paths, or the comparison proves little.
        assertTrue(accepted in 500..4_500, "$accepted of 5000 damaged inputs were still valid")
    }

    private fun randomTlv(random: Random, depth: Int): Tlv {
        val primitiveTags = listOf(0x5A, 0x84, 0x9F26, 0x5F24, 0xDF8101)
        val constructedTags = listOf(0x6F, 0xA5, 0x70, 0xBF0C, 0xFF8101)
        return if (depth < 5 && random.nextInt(2) == 0) {
            val children = List(random.nextInt(4)) { randomTlv(random, depth + 1) }
            Tlv.Constructed(Tag(constructedTags.random(random)), children)
        } else {
            val size = listOf(0, 1, 2, 5, 127, 128, 200).random(random)
            Tlv.Primitive(Tag(primitiveTags.random(random)), random.nextBytes(size))
        }
    }
}
