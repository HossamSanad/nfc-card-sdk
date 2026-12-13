package io.github.hossamsanad.cardkit.binding

import io.ktor.client.HttpClient
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ProofMessageTest {
    @Test
    fun `message is prefix, length-prefixed identifier, nonce`() {
        val message = ProofMessage.build("ab", byteArrayOf(1, 2, 3))
        val expected = "cardkit-proof-v1".encodeToByteArray() + byteArrayOf(0, 0, 2, 'a'.code.toByte(), 'b'.code.toByte(), 1, 2, 3)
        assertContentEquals(expected, message)
    }

    @Test
    fun `moving a byte between identifier and nonce changes the message`() {
        val one = ProofMessage.build("ab", byteArrayOf('c'.code.toByte(), 1))
        val other = ProofMessage.build("abc", byteArrayOf(1))
        assertEquals(one.size, other.size)
        assertFalse(one.contentEquals(other))
    }
}

class VerifierClientTest {
    @Test
    fun `refuses cleartext unless explicitly allowed`() {
        HttpClient().use { http ->
            assertFailsWith<IllegalArgumentException> { VerifierClient(http, "http://verifier.example.com") }
            assertFailsWith<IllegalArgumentException> { VerifierClient(http, "ftp://verifier.example.com", allowCleartext = true) }
            VerifierClient(http, "https://verifier.example.com/")
            VerifierClient(http, "http://10.0.2.2:8080", allowCleartext = true)
        }
    }
}
