package io.github.hossamsanad.cardkit.nativecore

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.hossamsanad.cardkit.MalformedDataException
import io.github.hossamsanad.cardkit.Tag
import io.github.hossamsanad.cardkit.Tlv
import io.github.hossamsanad.cardkit.find
import io.github.hossamsanad.cardkit.hexToBytes
import io.github.hossamsanad.cardkit.toHex
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The Rust decoder, cross-compiled and loaded from the APK, running on Android. */
@RunWith(AndroidJUnit4::class)
class NativeTlvDeviceTest {
    @Test
    fun decodesATemplateOnTheDevice() {
        val objects = NativeTlv.parse("6F 0E 84 06 F00000000101 A5 04 50 02 4849".hexToBytes())
        assertEquals("HI", objects.find(Tag(0x50))?.value?.decodeToString())
    }

    @Test
    fun reportsMalformedInputWithItsOffset() {
        val failure = assertFailsWith<MalformedDataException> { NativeTlv.parse("5A 01 11 30 80".hexToBytes()) }
        assertEquals(4, failure.offset)
    }

    @Test
    fun agreesWithTheKotlinDecoderOnRandomBytes() {
        fun outcome(decode: () -> List<Tlv>): String = try {
            "ok " + decode().joinToString(" ") { it.encode().toHex() }
        } catch (malformed: MalformedDataException) {
            "malformed at ${malformed.offset}"
        }

        val random = Random(7816)
        repeat(5_000) {
            val input = random.nextBytes(random.nextInt(0, 24))
            assertEquals(outcome { Tlv.parse(input) }, outcome { NativeTlv.parse(input) }, input.toHex())
        }
    }
}
