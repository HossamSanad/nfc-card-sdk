package io.github.hossamsanad.cardkit.sim

import io.github.hossamsanad.cardkit.CardTransport
import io.github.hossamsanad.cardkit.CommandApdu
import io.github.hossamsanad.cardkit.Iso7816
import io.github.hossamsanad.cardkit.StatusWord
import io.github.hossamsanad.cardkit.Tag
import io.github.hossamsanad.cardkit.Tlv
import io.github.hossamsanad.cardkit.hexToBytes

/**
 * A card that exists only in memory. It answers SELECT, READ RECORD, GET DATA and GET RESPONSE
 * the way a real card does, status words included, so code written against [CardTransport]
 * can be developed and tested without a reader, a card or a phone.
 *
 * Build one with [simulatedCard].
 *
 * Simplifications: no secure messaging, no PIN, no logical channels, and under
 * [Protocol.T1] the card returns the whole answer whatever Le says. Like a real card, it
 * handles one command at a time and is not safe for concurrent use.
 */
public class SimulatedCard internal constructor(
    private val applications: List<SimulatedApplication>,
    /** The transmission protocol the card imitates. */
    public val protocol: Protocol,
) : CardTransport {

    /** How the card hands over response data. */
    public enum class Protocol {
        /**
         * Character protocol of contact cards. Response data never comes back with the
         * command that carried data: the card answers `61xx` and waits for GET RESPONSE. A
         * wrong Le is answered with `6Cxx`.
         */
        T0,

        /** Block protocol, also the behaviour of contactless cards: data and status together. */
        T1,
    }

    private var selected: SimulatedApplication? = null
    private var pending: ByteArray = ByteArray(0)

    /** Forgets the selected application, as if the card had left the field and returned. */
    public fun reset() {
        selected = null
        pending = ByteArray(0)
    }

    override suspend fun transceive(command: ByteArray): ByteArray {
        val apdu = try {
            CommandApdu.parse(command)
        } catch (malformed: IllegalArgumentException) {
            return status(StatusWord.WRONG_LENGTH)
        }

        if (apdu.cla == 0x00 && apdu.ins == Iso7816.INS_GET_RESPONSE) return getResponse(apdu)

        // Any other command discards data left over from the previous one.
        pending = ByteArray(0)
        val outcome = process(apdu)
        return deliver(apdu, outcome)
    }

    private fun process(apdu: CommandApdu): Outcome = when {
        apdu.cla != 0x00 && apdu.cla != 0x80 -> Outcome(StatusWord.CLA_NOT_SUPPORTED)
        apdu.cla == 0x00 && apdu.ins == Iso7816.INS_SELECT -> select(apdu)
        apdu.cla == 0x00 && apdu.ins == Iso7816.INS_READ_RECORD -> readRecord(apdu)
        apdu.ins == Iso7816.INS_GET_DATA -> getData(apdu)
        else -> Outcome(StatusWord.INS_NOT_SUPPORTED)
    }

    private fun select(apdu: CommandApdu): Outcome {
        if (apdu.p1 != 0x04 || apdu.p2 != 0x00) return Outcome(StatusWord.INCORRECT_P1_P2)
        val name = apdu.data
        if (name.isEmpty()) return Outcome(StatusWord.WRONG_LENGTH)
        // A DF name may be given as a prefix; the first application that matches is selected.
        val match = applications.firstOrNull { it.aid.startsWith(name) }
            ?: return Outcome(StatusWord.FILE_NOT_FOUND)
        selected = match
        return Outcome(StatusWord.OK, match.fileControlInformation())
    }

    private fun readRecord(apdu: CommandApdu): Outcome {
        val application = selected ?: return Outcome(StatusWord.CONDITIONS_NOT_SATISFIED)
        // Only "P1 is a record number" (100 in the three low bits of P2) with an explicit SFI.
        val sfi = apdu.p2 ushr 3
        if (apdu.p2 and 0x07 != 0x04 || sfi == 0) return Outcome(StatusWord.INCORRECT_P1_P2)
        val file = application.files[sfi] ?: return Outcome(StatusWord.FILE_NOT_FOUND)
        val record = file[apdu.p1] ?: return Outcome(StatusWord.RECORD_NOT_FOUND)
        return Outcome(StatusWord.OK, record)
    }

    private fun getData(apdu: CommandApdu): Outcome {
        val application = selected ?: return Outcome(StatusWord.CONDITIONS_NOT_SATISFIED)
        val tagValue = (apdu.p1 shl 8) or apdu.p2
        val dataObject = application.dataObjects[tagValue] ?: return Outcome(StatusWord.DATA_NOT_FOUND)
        return Outcome(StatusWord.OK, dataObject)
    }

    private fun getResponse(apdu: CommandApdu): ByteArray {
        if (pending.isEmpty()) return status(StatusWord.CONDITIONS_NOT_SATISFIED)
        val wanted = apdu.ne ?: return status(StatusWord.WRONG_LENGTH)
        val count = minOf(wanted, pending.size)
        val chunk = pending.copyOfRange(0, count)
        pending = pending.copyOfRange(count, pending.size)
        return chunk + status(if (pending.isEmpty()) StatusWord.OK else moreAvailable(pending.size))
    }

    private fun deliver(apdu: CommandApdu, outcome: Outcome): ByteArray {
        val data = outcome.data
        if (data.isEmpty()) return status(outcome.statusWord)
        if (protocol == Protocol.T1) return data + status(outcome.statusWord)

        // T=0 moves data in one direction per command. A command that carried data, or that
        // announced no Le, gets its answer through GET RESPONSE.
        val expected = apdu.ne
        if (apdu.nc > 0 || expected == null) {
            pending = data
            return status(moreAvailable(data.size))
        }
        // The builder keeps every answer below 256 bytes, so the length fits SW2.
        return if (expected == data.size) {
            data + status(outcome.statusWord)
        } else {
            status(StatusWord(0x6C00 or data.size))
        }
    }

    private fun moreAvailable(count: Int): StatusWord = StatusWord(0x6100 or (if (count >= 256) 0 else count))

    private fun status(statusWord: StatusWord): ByteArray =
        byteArrayOf((statusWord.value ushr 8).toByte(), statusWord.value.toByte())

    private class Outcome(val statusWord: StatusWord, val data: ByteArray = ByteArray(0))
}

internal class SimulatedApplication(
    val aid: ByteArray,
    val label: String,
    /** SFI to record number to record content. */
    val files: Map<Int, Map<Int, ByteArray>>,
    /** Tag value to the encoded data object GET DATA returns. */
    val dataObjects: Map<Int, ByteArray>,
) {
    /** `6F { 84 <AID>, A5 { 50 <label> } }`, the answer to SELECT. */
    fun fileControlInformation(): ByteArray = Tlv.Constructed(
        Tag(0x6F),
        listOf(
            Tlv.Primitive(Tag(0x84), aid),
            Tlv.Constructed(Tag(0xA5), listOf(Tlv.Primitive(Tag(0x50), label.encodeToByteArray()))),
        ),
    ).encode()
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    prefix.size <= size && prefix.indices.all { this[it] == prefix[it] }

/** Marks the builders of [simulatedCard] so that their scopes do not leak into each other. */
@DslMarker
public annotation class SimulatedCardDsl

/**
 * Describes a [SimulatedCard].
 *
 * ```
 * val card = simulatedCard {
 *     application(aid = "F0 00 00 00 01 01", label = "DEMO") {
 *         record(sfi = 1, number = 1, content = "70 03 5A 01 42".hexToBytes())
 *         dataObject(Tlv.Primitive(Tag(0x9F36), byteArrayOf(0x00, 0x2A)))
 *     }
 * }
 * ```
 */
public fun simulatedCard(
    protocol: SimulatedCard.Protocol = SimulatedCard.Protocol.T1,
    block: SimulatedCardBuilder.() -> Unit,
): SimulatedCard = SimulatedCardBuilder().apply(block).build(protocol)

/** Receiver of the [simulatedCard] block. */
@SimulatedCardDsl
public class SimulatedCardBuilder internal constructor() {
    private val applications = ArrayList<SimulatedApplication>()

    /**
     * Adds an application.
     *
     * @param aid application identifier in hexadecimal, 5 to 16 bytes.
     * @param label printable ASCII name returned in the answer to SELECT, 1 to 16 characters.
     */
    public fun application(aid: String, label: String, block: SimulatedApplicationBuilder.() -> Unit = {}) {
        val aidBytes = aid.hexToBytes()
        require(aidBytes.size in 5..16) { "an AID has 5 to 16 bytes, got ${aidBytes.size}" }
        require(label.length in 1..16 && label.all { it in ' '..'~' }) {
            "the label must be 1 to 16 printable ASCII characters"
        }
        require(applications.none { it.aid.contentEquals(aidBytes) }) { "duplicate AID $aid" }
        applications += SimulatedApplicationBuilder().apply(block).build(aidBytes, label)
    }

    internal fun build(protocol: SimulatedCard.Protocol): SimulatedCard =
        SimulatedCard(applications.toList(), protocol)
}

/** Receiver of the [SimulatedCardBuilder.application] block. */
@SimulatedCardDsl
public class SimulatedApplicationBuilder internal constructor() {
    private val files = HashMap<Int, HashMap<Int, ByteArray>>()
    private val dataObjects = HashMap<Int, ByteArray>()

    /**
     * Adds a record that READ RECORD returns.
     *
     * @param sfi short file identifier, 1 to 30.
     * @param number record number, 1 to 254.
     * @param content record content, 1 to 254 bytes.
     */
    public fun record(sfi: Int, number: Int, content: ByteArray) {
        require(sfi in 1..30) { "SFI out of range: $sfi" }
        require(number in 1..254) { "record number out of range: $number" }
        require(content.size in 1..254) { "a record has 1 to 254 bytes, got ${content.size}" }
        val file = files.getOrPut(sfi) { HashMap() }
        require(number !in file) { "duplicate record $number in SFI $sfi" }
        file[number] = content.copyOf()
    }

    /** Adds a record whose content is one data object. */
    public fun record(sfi: Int, number: Int, content: Tlv) {
        record(sfi, number, content.encode())
    }

    /** Adds a data object that GET DATA returns. Its tag must have one or two bytes. */
    public fun dataObject(dataObject: Tlv.Primitive) {
        val tag = dataObject.tag
        require(tag.size <= 2) { "GET DATA addresses tags of one or two bytes, got $tag" }
        val encoded = dataObject.encode()
        require(encoded.size <= 254) { "data object too long: ${encoded.size} bytes" }
        require(tag.value !in dataObjects) { "duplicate data object $tag" }
        dataObjects[tag.value] = encoded
    }

    internal fun build(aid: ByteArray, label: String): SimulatedApplication =
        SimulatedApplication(aid, label, files.mapValues { it.value.toMap() }, dataObjects.toMap())
}
