package io.github.hossamsanad.cardkit

/**
 * One record read from a card.
 *
 * @property sfi short file identifier of the file the record is in.
 * @property number record number within that file.
 */
public class CardRecord(public val sfi: Int, public val number: Int, content: ByteArray) {
    private val bytes: ByteArray = content.copyOf()

    /** A copy of the record content. */
    public val content: ByteArray get() = bytes.copyOf()

    /** The content decoded as BER-TLV, or `null` if it is not BER-TLV. */
    public val tlv: List<Tlv>? get() = parseOrNull(bytes)

    override fun toString(): String = "CardRecord(SFI $sfi, record $number, ${bytes.size} bytes)"
}

/**
 * What [CardScanner] found in one application.
 *
 * @property records every record that could be read, ordered by file and record number.
 */
public class CardScan(aid: ByteArray, selectResponse: ByteArray, public val records: List<CardRecord>) {
    private val aidBytes: ByteArray = aid.copyOf()
    private val selectBytes: ByteArray = selectResponse.copyOf()

    /** The application identifier that was selected. */
    public val aid: ByteArray get() = aidBytes.copyOf()

    /** The card's answer to SELECT, normally the file control information template. */
    public val selectResponse: ByteArray get() = selectBytes.copyOf()

    /** The answer to SELECT decoded as BER-TLV, or `null` if it is not BER-TLV. */
    public val fileControlInformation: List<Tlv>? get() = parseOrNull(selectBytes)
}

private fun parseOrNull(bytes: ByteArray): List<Tlv>? = try {
    Tlv.parse(bytes)
} catch (notTlv: MalformedDataException) {
    null
}

/**
 * Reads everything an application lets anyone read: its answer to SELECT and the records of
 * its files.
 *
 * A card does not list its files, so the scanner asks for record 1, 2, 3 and so on of each
 * short file identifier and moves to the next file at the first refusal. That costs one
 * command per file that does not exist, which is why the range is limited.
 */
public object CardScanner {
    /**
     * @param maxSfi highest short file identifier to try, 1 to 30.
     * @param maxRecordsPerFile most records to read from one file, 1 to 254.
     * @throws CardStatusException if the application cannot be selected.
     * @throws TransportException if the link fails.
     */
    public suspend fun scan(
        channel: CardChannel,
        aid: ByteArray,
        maxSfi: Int = 10,
        maxRecordsPerFile: Int = 16,
    ): CardScan {
        require(maxSfi in 1..30) { "maxSfi out of range: $maxSfi" }
        require(maxRecordsPerFile in 1..254) { "maxRecordsPerFile out of range: $maxRecordsPerFile" }

        val selected = channel.transmit(Iso7816.select(aid)).requireSuccess()
        val records = ArrayList<CardRecord>()
        for (sfi in 1..maxSfi) {
            for (number in 1..maxRecordsPerFile) {
                val response = channel.transmit(Iso7816.readRecord(sfi, number))
                // Any refusal ends this file: no such file, no such record, or not allowed.
                if (!response.statusWord.isSuccess) break
                records += CardRecord(sfi, number, response.data)
            }
        }
        return CardScan(aid, selected.data, records)
    }
}
