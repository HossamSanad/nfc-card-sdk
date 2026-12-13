package io.github.hossamsanad.cardkit.sim

import io.github.hossamsanad.cardkit.ApduExchange
import io.github.hossamsanad.cardkit.CardChannel
import io.github.hossamsanad.cardkit.CommandApdu
import io.github.hossamsanad.cardkit.Iso7816
import io.github.hossamsanad.cardkit.StatusWord
import io.github.hossamsanad.cardkit.Tag
import io.github.hossamsanad.cardkit.Tlv
import io.github.hossamsanad.cardkit.find
import io.github.hossamsanad.cardkit.hexToBytes
import io.github.hossamsanad.cardkit.toHex
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SimulatedCardTest {
    // F0... is the range ISO/IEC 7816-5 leaves for unregistered, proprietary identifiers.
    private val aid = "F00000000101".hexToBytes()
    private val counter = Tlv.Primitive(Tag(0x9F36), "002A".hexToBytes())
    private val record = Tlv.Constructed(Tag(0x70), listOf(Tlv.Primitive(Tag(0x5A), "1122334455".hexToBytes())))

    private fun card(protocol: SimulatedCard.Protocol = SimulatedCard.Protocol.T1) = simulatedCard(protocol) {
        application(aid = "F0 00 00 00 01 01", label = "DEMO") {
            record(sfi = 1, number = 1, content = record)
            record(sfi = 2, number = 3, content = "70 00".hexToBytes())
            dataObject(counter)
        }
        application(aid = "F0 00 00 00 02", label = "SECOND")
    }

    private suspend fun SimulatedCard.send(hex: String): String = transceive(hex.hexToBytes()).toHex()

    @Test
    fun `SELECT answers with the application's file control information`() = runTest {
        val response = CardChannel(card()).transmit(Iso7816.select(aid)).requireSuccess()
        val fci = Tlv.parse(response.data)
        assertEquals("F00000000101", fci.find(Tag(0x84))?.value?.toHex())
        assertEquals("DEMO", fci.find(Tag(0x50))?.value?.decodeToString())
    }

    @Test
    fun `SELECT accepts a prefix and takes the first match`() = runTest {
        val response = CardChannel(card()).transmit(Iso7816.select("F0000000".hexToBytes()))
        assertEquals("F00000000101", Tlv.parse(response.data).find(Tag(0x84))?.value?.toHex())
    }

    @Test
    fun `SELECT of an unknown application is 6A82`() = runTest {
        assertEquals("6A82", card().send("00A4040005A00000000100"))
    }

    @Test
    fun `SELECT by anything but DF name is 6A86`() = runTest {
        assertEquals("6A86", card().send("00A40000023F00"))
    }

    @Test
    fun `READ RECORD returns the record`() = runTest {
        val channel = CardChannel(card())
        channel.transmit(Iso7816.select(aid)).requireSuccess()
        val response = channel.transmit(Iso7816.readRecord(sfi = 1, record = 1)).requireSuccess()
        assertEquals(listOf<Tlv>(record), Tlv.parse(response.data))
    }

    @Test
    fun `READ RECORD distinguishes a missing file from a missing record`() = runTest {
        val channel = CardChannel(card())
        channel.transmit(Iso7816.select(aid)).requireSuccess()
        assertEquals(StatusWord.FILE_NOT_FOUND, channel.transmit(Iso7816.readRecord(sfi = 5, record = 1)).statusWord)
        assertEquals(StatusWord.RECORD_NOT_FOUND, channel.transmit(Iso7816.readRecord(sfi = 1, record = 2)).statusWord)
    }

    @Test
    fun `READ RECORD without an explicit SFI or in another mode is 6A86`() = runTest {
        val card = card()
        card.send("00A4040006F0000000010100")
        assertEquals("6A86", card.send("00B2010400")) // SFI 0: "current file"
        assertEquals("6A86", card.send("00B2010A00")) // mode 010: "next record"
    }

    @Test
    fun `nothing can be read before an application is selected`() = runTest {
        val card = card()
        assertEquals("6985", card.send("00B2010C00"))
        assertEquals("6985", card.send("80CA9F3600"))
    }

    @Test
    fun `GET DATA returns the data object with tag and length`() = runTest {
        val channel = CardChannel(card())
        channel.transmit(Iso7816.select(aid)).requireSuccess()
        val response = channel.transmit(Iso7816.getData(Tag(0x9F36), cla = 0x80)).requireSuccess()
        assertEquals("9F3602002A", response.data.toHex())
        assertEquals(StatusWord.DATA_NOT_FOUND, channel.transmit(Iso7816.getData(Tag(0x9F17), cla = 0x80)).statusWord)
    }

    @Test
    fun `selecting another application changes what can be read`() = runTest {
        val channel = CardChannel(card())
        channel.transmit(Iso7816.select(aid)).requireSuccess()
        channel.transmit(Iso7816.select("F000000002".hexToBytes())).requireSuccess()
        assertEquals(StatusWord.FILE_NOT_FOUND, channel.transmit(Iso7816.readRecord(sfi = 1, record = 1)).statusWord)
    }

    @Test
    fun `reset deselects the application`() = runTest {
        val card = card()
        card.send("00A4040006F0000000010100")
        card.reset()
        assertEquals("6985", card.send("00B2010C00"))
    }

    @Test
    fun `unknown class instruction and malformed commands get the standard status words`() = runTest {
        val card = card()
        assertEquals("6E00", card.send("90A40400"))
        assertEquals("6D00", card.send("00880000"))
        assertEquals("6700", card.send("00A404"))
        assertEquals("6700", card.send("00A40400"))
    }

    @Test
    fun `under T0 SELECT announces its answer with 61xx and GET RESPONSE delivers it`() = runTest {
        val card = card(SimulatedCard.Protocol.T0)
        // The answer is 18 bytes: 6F 10 { 84 06 <AID>, A5 06 { 50 04 "DEMO" } }.
        assertEquals("6112", card.send("00A4040006F0000000010100"))
        assertEquals("6F108406F00000000101A506500444454D4F9000", card.send("00C0000012"))
        assertEquals("6985", card.send("00C0000012")) // nothing left
    }

    @Test
    fun `under T0 GET RESPONSE can fetch the answer in pieces`() = runTest {
        val card = card(SimulatedCard.Protocol.T0)
        card.send("00A4040006F0000000010100")
        assertEquals("6F108406610E", card.send("00C0000004")) // 4 bytes, 14 more waiting
        assertEquals("F00000000101A506500444454D4F9000", card.send("00C000000E"))
    }

    @Test
    fun `under T0 a wrong Le is answered with the right one`() = runTest {
        val card = card(SimulatedCard.Protocol.T0)
        card.send("00A4040006F0000000010100")
        assertEquals("6C09", card.send("00B2010C00"))
        assertEquals("70075A0511223344559000", card.send("00B2010C09"))
    }

    @Test
    fun `a new command discards an answer that was not fetched`() = runTest {
        val card = card(SimulatedCard.Protocol.T0)
        card.send("00A4040006F0000000010100")
        card.send("00B2020C00") // record not found: an unrelated command
        assertEquals("6985", card.send("00C0000012"))
    }

    @Test
    fun `the channel hides the difference between T0 and T1`() = runTest {
        suspend fun readEverything(protocol: SimulatedCard.Protocol, trace: MutableList<ApduExchange>): List<String> {
            val channel = CardChannel(card(protocol), trace::add)
            return listOf(
                Iso7816.select(aid),
                Iso7816.readRecord(sfi = 1, record = 1),
                Iso7816.getData(Tag(0x9F36), cla = 0x80),
            ).map { channel.transmit(it).requireSuccess().data.toHex() }
        }

        val t1Trace = ArrayList<ApduExchange>()
        val t0Trace = ArrayList<ApduExchange>()
        assertEquals(readEverything(SimulatedCard.Protocol.T1, t1Trace), readEverything(SimulatedCard.Protocol.T0, t0Trace))
        assertEquals(3, t1Trace.size)
        assertEquals(6, t0Trace.size) // every command needed a second exchange
    }

    @Test
    fun `the builder rejects descriptions no card could have`() {
        assertFailsWith<IllegalArgumentException> { simulatedCard { application("F000", "SHORT AID") } }
        assertFailsWith<IllegalArgumentException> { simulatedCard { application("F000000001", "") } }
        assertFailsWith<IllegalArgumentException> {
            simulatedCard {
                application("F000000001", "A")
                application("F000000001", "B")
            }
        }
        assertFailsWith<IllegalArgumentException> {
            simulatedCard { application("F000000001", "A") { record(sfi = 31, number = 1, content = byteArrayOf(1)) } }
        }
        assertFailsWith<IllegalArgumentException> {
            simulatedCard {
                application("F000000001", "A") {
                    record(sfi = 1, number = 1, content = byteArrayOf(1))
                    record(sfi = 1, number = 1, content = byteArrayOf(2))
                }
            }
        }
        assertFailsWith<IllegalArgumentException> {
            simulatedCard { application("F000000001", "A") { dataObject(Tlv.Primitive(Tag(0xDF8101), byteArrayOf(1))) } }
        }
    }
}
