package io.github.hossamsanad.cardkit

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

/** A transport that expects an exact sequence of commands and plays back fixed answers. */
private class ScriptedTransport(vararg script: Pair<String, String>) : CardTransport {
    private val remaining = ArrayDeque(script.toList())
    val sent = ArrayList<String>()

    override suspend fun transceive(command: ByteArray): ByteArray {
        val hex = command.toHex()
        sent += hex
        val (expected, answer) = remaining.removeFirstOrNull() ?: error("unexpected command $hex")
        assertEquals(expected.filterNot { it.isWhitespace() }, hex, "command ${sent.size}")
        return answer.hexToBytes()
    }

    fun assertFinished() = assertTrue(remaining.isEmpty(), "${remaining.size} scripted exchanges were not used")
}

class CardChannelTest {
    private val select = CommandApdu(0x00, 0xA4, 0x04, 0x00, "F00000000101".hexToBytes(), ne = 256)

    @Test
    fun `passes a plain exchange through unchanged`() = runTest {
        val transport = ScriptedTransport("00A4040006F0000000010100" to "6F00 9000")
        val response = CardChannel(transport).transmit(select)
        assertEquals("6F009000", response.bytes.toHex())
        transport.assertFinished()
    }

    @Test
    fun `returns an error status without interpreting it`() = runTest {
        val transport = ScriptedTransport("00A4040006F0000000010100" to "6A82")
        assertEquals(StatusWord.FILE_NOT_FOUND, CardChannel(transport).transmit(select).statusWord)
    }

    @Test
    fun `fetches data announced by 61xx with GET RESPONSE`() = runTest {
        val transport = ScriptedTransport(
            "00A4040006F0000000010100" to "6104",
            "00C0000004" to "6F028400 9000",
        )
        val response = CardChannel(transport).transmit(select)
        assertEquals("6F0284009000", response.bytes.toHex())
        transport.assertFinished()
    }

    @Test
    fun `joins the pieces of a response delivered in several rounds`() = runTest {
        val transport = ScriptedTransport(
            "00B2010C00" to "AABB 6102",
            "00C0000002" to "CCDD 6100",
            "00C0000000" to "EE 9000",
        )
        val response = CardChannel(transport).transmit(CommandApdu(0x00, 0xB2, 0x01, 0x0C, ne = 256))
        assertEquals("AABBCCDDEE", response.data.toHex())
        assertEquals(StatusWord.OK, response.statusWord)
        transport.assertFinished()
    }

    @Test
    fun `keeps the final status when a GET RESPONSE round fails`() = runTest {
        val transport = ScriptedTransport(
            "00B2010C00" to "6102",
            "00C0000002" to "6F00",
        )
        assertEquals(StatusWord(0x6F00), CardChannel(transport).transmit(CommandApdu(0x00, 0xB2, 0x01, 0x0C, ne = 256)).statusWord)
    }

    @Test
    fun `repeats the command with the length named by 6Cxx`() = runTest {
        val transport = ScriptedTransport(
            "00B2010C00" to "6C03",
            "00B2010C03" to "700100 9000",
        )
        val response = CardChannel(transport).transmit(CommandApdu(0x00, 0xB2, 0x01, 0x0C, ne = 256))
        assertEquals("700100", response.data.toHex())
        transport.assertFinished()
    }

    @Test
    fun `repeats for 6Cxx only once`() = runTest {
        val transport = ScriptedTransport(
            "00B2010C00" to "6C03",
            "00B2010C03" to "6C04",
        )
        assertEquals(StatusWord(0x6C04), CardChannel(transport).transmit(CommandApdu(0x00, 0xB2, 0x01, 0x0C, ne = 256)).statusWord)
        transport.assertFinished()
    }

    @Test
    fun `sends GET RESPONSE in the interindustry class on the same logical channel`() = runTest {
        val transport = ScriptedTransport(
            "81CA9F3600" to "6105",
            "01C0000005" to "9F3602002A 9000",
        )
        CardChannel(transport).transmit(CommandApdu(0x81, 0xCA, 0x9F, 0x36, ne = 256)).requireSuccess()
        transport.assertFinished()
    }

    @Test
    fun `gives up on a card that announces more data forever`() = runTest {
        val endless = CardTransport { "AA6101".hexToBytes() }
        assertFailsWith<MalformedDataException> { CardChannel(endless).transmit(select) }
    }

    @Test
    fun `a response shorter than a status word is malformed`() = runTest {
        val broken = CardTransport { byteArrayOf(0x90.toByte()) }
        assertFailsWith<MalformedDataException> { CardChannel(broken).transmit(select) }
    }

    @Test
    fun `transport failures reach the caller`() = runTest {
        val lost = CardTransport { throw TransportException("tag was lost") }
        assertFailsWith<TransportException> { CardChannel(lost).transmit(select) }
    }

    @Test
    fun `reports every exchange to the listener with its duration`() = runTest {
        val clock = TestTimeSource()
        val script = ScriptedTransport(
            "00A4040006F0000000010100" to "6104",
            "00C0000004" to "6F028400 9000",
        )
        val slowCard = CardTransport { command ->
            clock += 12.milliseconds
            script.transceive(command)
        }
        val trace = ArrayList<ApduExchange>()

        CardChannel(slowCard, trace::add, clock).transmit(select)

        assertEquals(2, trace.size)
        assertEquals(12.milliseconds, trace[0].duration)
        assertEquals(">> 00 C0 00 00 04\n<< 6F 02 84 00 90 00", trace[1].toString())
    }
}
