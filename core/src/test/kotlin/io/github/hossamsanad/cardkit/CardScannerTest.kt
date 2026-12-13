package io.github.hossamsanad.cardkit

import io.github.hossamsanad.cardkit.sim.SimulatedCard
import io.github.hossamsanad.cardkit.sim.simulatedCard
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CardScannerTest {
    private val aid = "F00000000101".hexToBytes()

    private fun card(protocol: SimulatedCard.Protocol = SimulatedCard.Protocol.T1) = simulatedCard(protocol) {
        application(aid = "F00000000101", label = "DEMO") {
            record(sfi = 1, number = 1, content = "70 03 5A 01 11".hexToBytes())
            record(sfi = 1, number = 2, content = "70 03 5A 01 22".hexToBytes())
            record(sfi = 3, number = 1, content = "DEADBEEF".hexToBytes()) // not TLV: DE AD is a tag and a length that overruns
            record(sfi = 3, number = 3, content = "70 00".hexToBytes()) // unreachable: record 2 is missing
        }
    }

    @Test
    fun `reads the answer to SELECT and every consecutive record`() = runTest {
        val scan = CardScanner.scan(CardChannel(card()), aid)

        assertEquals("F00000000101", scan.aid.toHex())
        assertEquals("DEMO", scan.fileControlInformation?.find(Tag(0x50))?.value?.decodeToString())
        assertEquals(listOf(1 to 1, 1 to 2, 3 to 1), scan.records.map { it.sfi to it.number })
        assertEquals("22", scan.records[1].tlv?.find(Tag(0x5A))?.value?.toHex())
    }

    @Test
    fun `keeps a record that is not TLV as raw bytes`() = runTest {
        val record = CardScanner.scan(CardChannel(card()), aid).records.last()
        assertEquals("DEADBEEF", record.content.toHex())
        assertNull(record.tlv)
    }

    @Test
    fun `finds the same content on a T0 card`() = runTest {
        val t1 = CardScanner.scan(CardChannel(card(SimulatedCard.Protocol.T1)), aid)
        val t0 = CardScanner.scan(CardChannel(card(SimulatedCard.Protocol.T0)), aid)
        assertEquals(t1.selectResponse.toHex(), t0.selectResponse.toHex())
        assertEquals(t1.records.map { it.content.toHex() }, t0.records.map { it.content.toHex() })
    }

    @Test
    fun `sends one command per record plus one refusal per file`() = runTest {
        var exchanges = 0
        CardScanner.scan(CardChannel(card(), { exchanges++ }), aid, maxSfi = 3)
        // SELECT, then SFI 1: two records and a refusal, SFI 2: a refusal, SFI 3: one record and a refusal.
        assertEquals(1 + 3 + 1 + 2, exchanges)
    }

    @Test
    fun `honours the limits`() = runTest {
        val scan = CardScanner.scan(CardChannel(card()), aid, maxSfi = 1, maxRecordsPerFile = 1)
        assertEquals(listOf(1 to 1), scan.records.map { it.sfi to it.number })
        assertFailsWith<IllegalArgumentException> { CardScanner.scan(CardChannel(card()), aid, maxSfi = 31) }
    }

    @Test
    fun `an application that is not on the card is a CardStatusException`() = runTest {
        val failure = assertFailsWith<CardStatusException> {
            CardScanner.scan(CardChannel(card()), "A000000001".hexToBytes())
        }
        assertEquals(StatusWord.FILE_NOT_FOUND, failure.statusWord)
    }
}
