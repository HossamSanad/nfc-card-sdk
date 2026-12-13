package io.github.hossamsanad.cardkit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommandApduTest {
    private fun encoded(apdu: CommandApdu) = apdu.encode().toHex()

    @Test
    fun `case 1 is the bare header`() {
        assertEquals("00A40000", encoded(CommandApdu(0x00, 0xA4)))
    }

    @Test
    fun `case 2 short appends Le`() {
        assertEquals("00B2010C10", encoded(CommandApdu(0x00, 0xB2, 0x01, 0x0C, ne = 16)))
    }

    @Test
    fun `Ne of 256 is written as Le 00`() {
        assertEquals("00B2010C00", encoded(CommandApdu(0x00, 0xB2, 0x01, 0x0C, ne = 256)))
    }

    @Test
    fun `case 3 short prefixes the data with Lc`() {
        assertEquals("0020008004AABBCCDD", encoded(CommandApdu(0x00, 0x20, 0x00, 0x80, "AABBCCDD".hexToBytes())))
    }

    @Test
    fun `case 4 short has Lc data and Le`() {
        val select = CommandApdu(0x00, 0xA4, 0x04, 0x00, "F00000000101".hexToBytes(), ne = 256)
        assertEquals("00A4040006F0000000010100", encoded(select))
        assertFalse(select.isExtended)
    }

    @Test
    fun `case 2 extended is used above 256 expected bytes`() {
        val apdu = CommandApdu(0x00, 0xB0, ne = 257)
        assertTrue(apdu.isExtended)
        assertEquals("00B00000000101", encoded(apdu))
    }

    @Test
    fun `Ne of 65536 is written as Le 0000`() {
        assertEquals("00B00000000000", encoded(CommandApdu(0x00, 0xB0, ne = 65536)))
    }

    @Test
    fun `case 3 extended is used above 255 data bytes`() {
        val data = ByteArray(256) { 0x11 }
        val bytes = CommandApdu(0x00, 0xD6, data = data).encode()
        assertEquals(4 + 3 + 256, bytes.size)
        assertEquals("00D60000000100", bytes.copyOfRange(0, 7).toHex())
        assertEquals("11", bytes.copyOfRange(bytes.size - 1, bytes.size).toHex())
    }

    @Test
    fun `case 4 extended uses two-byte Le even for a small Ne`() {
        val data = ByteArray(300) { 0x22 }
        val bytes = CommandApdu(0x80, 0x2A, 0x9E, 0x9A, data, ne = 5).encode()
        assertEquals(4 + 3 + 300 + 2, bytes.size)
        assertEquals("802A9E9A00012C", bytes.copyOfRange(0, 7).toHex())
        assertEquals("0005", bytes.copyOfRange(bytes.size - 2, bytes.size).toHex())
    }

    @Test
    fun `parse reverses encode for every case`() {
        val commands = listOf(
            CommandApdu(0x00, 0xA4),
            CommandApdu(0x00, 0xB2, 0x01, 0x0C, ne = 16),
            CommandApdu(0x00, 0xB2, 0x01, 0x0C, ne = 256),
            CommandApdu(0x00, 0x20, 0x00, 0x80, "AABBCCDD".hexToBytes()),
            CommandApdu(0x00, 0xA4, 0x04, 0x00, "F00000000101".hexToBytes(), ne = 256),
            CommandApdu(0x00, 0xA4, 0x04, 0x00, ByteArray(255) { it.toByte() }, ne = 1),
            CommandApdu(0x00, 0xB0, ne = 257),
            CommandApdu(0x00, 0xB0, ne = 65536),
            CommandApdu(0x00, 0xD6, data = ByteArray(256) { it.toByte() }),
            CommandApdu(0x80, 0x2A, 0x9E, 0x9A, ByteArray(65535) { it.toByte() }, ne = 65536),
        )
        for (command in commands) {
            assertEquals(command, CommandApdu.parse(command.encode()), "round trip of $command")
        }
    }

    @Test
    fun `parse reads the logical fields of a case 4 short command`() {
        val apdu = CommandApdu.parse("00A4040006F0000000010100".hexToBytes())
        assertEquals(0x00, apdu.cla)
        assertEquals(0xA4, apdu.ins)
        assertEquals(0x04, apdu.p1)
        assertEquals(0x00, apdu.p2)
        assertEquals("F00000000101", apdu.data.toHex())
        assertEquals(256, apdu.ne)
        assertNull(CommandApdu.parse("0020008004AABBCCDD".hexToBytes()).ne)
    }

    @Test
    fun `parse rejects malformed commands`() {
        val malformed = listOf(
            "00A404",               // header cut off
            "00A4040006F000",       // Lc says 6, 2 bytes follow
            "00A4040002AABBCCDD",   // Lc says 2, 4 bytes follow
            "00B000000001",         // 00 marker, then only one length byte
            "00D6000000000011",     // extended Lc of zero
            "00D60000000002AA",     // extended Lc says 2, 1 byte follows
            "00D600000001AA00",     // extended Lc and data, then half an Le
        )
        for (hex in malformed) {
            assertFailsWith<IllegalArgumentException>("accepted $hex") { CommandApdu.parse(hex.hexToBytes()) }
        }
    }

    @Test
    fun `constructor rejects values that do not fit the encoding`() {
        assertFailsWith<IllegalArgumentException> { CommandApdu(0x100, 0xA4) }
        assertFailsWith<IllegalArgumentException> { CommandApdu(0x00, -1) }
        assertFailsWith<IllegalArgumentException> { CommandApdu(0x00, 0xA4, ne = 0) }
        assertFailsWith<IllegalArgumentException> { CommandApdu(0x00, 0xA4, ne = 65537) }
        assertFailsWith<IllegalArgumentException> { CommandApdu(0x00, 0xA4, data = ByteArray(65536)) }
    }

    @Test
    fun `the command is isolated from the caller's array`() {
        val data = byteArrayOf(1, 2, 3)
        val apdu = CommandApdu(0x00, 0x20, data = data)
        data[0] = 99
        apdu.data[1] = 99
        assertEquals("010203", apdu.data.toHex())
    }

    @Test
    fun `toString leaves the command data out`() {
        val verifyPin = CommandApdu(0x00, 0x20, 0x00, 0x80, "31323334".hexToBytes())
        assertEquals("CommandApdu(00200080, Nc=4, Ne=none)", verifyPin.toString())
    }
}
