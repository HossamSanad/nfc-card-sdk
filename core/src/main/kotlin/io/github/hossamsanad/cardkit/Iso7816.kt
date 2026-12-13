package io.github.hossamsanad.cardkit

/** Builders for the ISO/IEC 7816-4 commands every card application understands. */
public object Iso7816 {
    public const val INS_SELECT: Int = 0xA4
    public const val INS_READ_RECORD: Int = 0xB2
    public const val INS_GET_RESPONSE: Int = 0xC0
    public const val INS_GET_DATA: Int = 0xCA

    /**
     * SELECT by application identifier (DF name). The card answers with the application's
     * file control information.
     *
     * @param aid the identifier, 5 to 16 bytes. A shorter prefix selects the first match.
     */
    public fun select(aid: ByteArray): CommandApdu {
        require(aid.size in 1..16) { "an AID has at most 16 bytes, got ${aid.size}" }
        return CommandApdu(0x00, INS_SELECT, p1 = 0x04, p2 = 0x00, data = aid, ne = 256)
    }

    /**
     * READ RECORD from a file addressed by its short file identifier.
     *
     * @param sfi short file identifier, 1 to 30.
     * @param record record number, 1 to 254.
     */
    public fun readRecord(sfi: Int, record: Int): CommandApdu {
        require(sfi in 1..30) { "SFI out of range: $sfi" }
        require(record in 1..254) { "record number out of range: $record" }
        // P2: the SFI in the five high bits, then 100 for "P1 is a record number".
        return CommandApdu(0x00, INS_READ_RECORD, p1 = record, p2 = (sfi shl 3) or 0x04, ne = 256)
    }

    /**
     * GET DATA for one data object. The tag travels in P1 and P2, so it has one or two bytes.
     *
     * @param cla class byte; EMV applications expect `0x80`.
     */
    public fun getData(tag: Tag, cla: Int = 0x00): CommandApdu {
        require(tag.size <= 2) { "GET DATA takes a tag of one or two bytes, got $tag" }
        return CommandApdu(cla, INS_GET_DATA, p1 = tag.value ushr 8, p2 = tag.value and 0xFF, ne = 256)
    }
}
