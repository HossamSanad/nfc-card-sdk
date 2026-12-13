package io.github.hossamsanad.cardkit

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HexTest {
    @Test
    fun `formats bytes as upper-case hex`() {
        assertEquals("00A4FF7F80", byteArrayOf(0x00, 0xA4.toByte(), 0xFF.toByte(), 0x7F, 0x80.toByte()).toHex())
    }

    @Test
    fun `formats with a separator between bytes only`() {
        assertEquals("90 00", byteArrayOf(0x90.toByte(), 0x00).toHex(" "))
        assertEquals("", ByteArray(0).toHex(" "))
    }

    @Test
    fun `parses either case and ignores whitespace`() {
        assertContentEquals(byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00), "00 a4\t04\n00".hexToBytes())
        assertContentEquals(ByteArray(0), "".hexToBytes())
    }

    @Test
    fun `round-trips every byte value`() {
        val all = ByteArray(256) { it.toByte() }
        assertContentEquals(all, all.toHex().hexToBytes())
    }

    @Test
    fun `rejects an odd number of digits`() {
        assertFailsWith<IllegalArgumentException> { "ABC".hexToBytes() }
    }

    @Test
    fun `rejects characters that are not hex digits`() {
        assertFailsWith<IllegalArgumentException> { "0G".hexToBytes() }
        // Full-width digits are digits to Character.digit, but not to a card protocol.
        assertFailsWith<IllegalArgumentException> { "１２".hexToBytes() }
    }
}
