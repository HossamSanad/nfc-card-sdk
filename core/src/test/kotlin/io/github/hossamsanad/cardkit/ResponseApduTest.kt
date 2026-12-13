package io.github.hossamsanad.cardkit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseApduTest {
    @Test
    fun `splits data from the status word`() {
        val response = ResponseApdu("6F028400 9000".hexToBytes())
        assertEquals("6F028400", response.data.toHex())
        assertEquals(StatusWord.OK, response.statusWord)
        assertEquals("6F0284009000", response.bytes.toHex())
    }

    @Test
    fun `a status word alone is a complete response`() {
        val response = ResponseApdu("6A82".hexToBytes())
        assertEquals(0, response.data.size)
        assertEquals(StatusWord.FILE_NOT_FOUND, response.statusWord)
    }

    @Test
    fun `builds the same response from its parts`() {
        assertEquals(ResponseApdu("AABB9000".hexToBytes()), ResponseApdu("AABB".hexToBytes(), StatusWord.OK))
    }

    @Test
    fun `fewer than two bytes is malformed`() {
        assertFailsWith<MalformedDataException> { ResponseApdu(ByteArray(0)) }
        assertFailsWith<MalformedDataException> { ResponseApdu(byteArrayOf(0x90.toByte())) }
    }

    @Test
    fun `requireSuccess passes 9000 through and throws otherwise`() {
        val ok = ResponseApdu("9000".hexToBytes())
        assertSame(ok, ok.requireSuccess())
        val failure = assertFailsWith<CardStatusException> { ResponseApdu("6A82".hexToBytes()).requireSuccess() }
        assertEquals(StatusWord.FILE_NOT_FOUND, failure.statusWord)
        assertEquals("card returned 6A82: file or application not found", failure.message)
    }

    @Test
    fun `status word exposes its parts and classification`() {
        val sw = StatusWord(0x6283)
        assertEquals(0x62, sw.sw1)
        assertEquals(0x83, sw.sw2)
        assertTrue(sw.isWarning)
        assertFalse(sw.isSuccess)
        assertTrue(StatusWord.OK.isSuccess)
        assertEquals("0090", StatusWord(0x0090).toString())
    }

    @Test
    fun `61xx and 6Cxx carry a length where 00 means 256`() {
        assertEquals(0x1A, StatusWord(0x611A).remainingBytes)
        assertEquals(256, StatusWord(0x6100).remainingBytes)
        assertNull(StatusWord(0x611A).correctLength)
        assertEquals(0x0E, StatusWord(0x6C0E).correctLength)
        assertEquals(256, StatusWord(0x6C00).correctLength)
        assertNull(StatusWord.OK.remainingBytes)
    }

    @Test
    fun `describes common status words`() {
        assertEquals("verification failed, 2 tries left", StatusWord(0x63C2).description)
        assertEquals("26 more response bytes available", StatusWord(0x611A).description)
        assertEquals("unknown status", StatusWord(0x1234).description)
    }

    @Test
    fun `rejects values that are not two bytes`() {
        assertFailsWith<IllegalArgumentException> { StatusWord(0x10000) }
        assertFailsWith<IllegalArgumentException> { StatusWord(-1) }
    }

    @Test
    fun `toString leaves the response data out`() {
        assertEquals("ResponseApdu(2 bytes, SW=9000)", ResponseApdu("AABB9000".hexToBytes()).toString())
    }
}
