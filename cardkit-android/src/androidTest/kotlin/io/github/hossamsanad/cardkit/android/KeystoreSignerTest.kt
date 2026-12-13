package io.github.hossamsanad.cardkit.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.hossamsanad.cardkit.binding.ProofMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.security.KeyFactory
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Runs against the real Android Keystore of the device or emulator. */
@RunWith(AndroidJUnit4::class)
class KeystoreSignerTest {
    private val alias = "cardkit-test-key"

    @Before
    @After
    fun deleteKey() = KeystoreSigner.delete(alias)

    private fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey))
        return Signature.getInstance(ProofMessage.SIGNATURE_ALGORITHM).run {
            initVerify(key)
            update(message)
            verify(signature)
        }
    }

    @Test
    fun createsAP256KeyAndSignsWithIt() = runBlocking {
        assertFalse(KeystoreSigner.exists(alias))
        val signer = KeystoreSigner.getOrCreate(alias)
        assertTrue(KeystoreSigner.exists(alias))

        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(signer.publicKey)) as ECPublicKey
        assertEquals(256, key.params.curve.field.fieldSize)

        val message = ProofMessage.build("device-1", ByteArray(32) { it.toByte() })
        val signature = signer.sign(message)
        assertTrue(verify(signer.publicKey, message, signature))
        assertFalse(verify(signer.publicKey, message + 0, signature))
    }

    @Test
    fun returnsTheSameKeyOnTheSecondCall() {
        val first = KeystoreSigner.getOrCreate(alias)
        val second = KeystoreSigner.getOrCreate(alias)
        assertContentEquals(first.publicKey, second.publicKey)
    }

    @Test
    fun deleteRemovesTheKeyAndANewOneDiffers() {
        val first = KeystoreSigner.getOrCreate(alias).publicKey
        KeystoreSigner.delete(alias)
        assertFalse(KeystoreSigner.exists(alias))
        assertFalse(first.contentEquals(KeystoreSigner.getOrCreate(alias).publicKey))
    }

    @Test
    fun attestationChainStartsWithACertificateForTheKey() {
        val signer = KeystoreSigner.getOrCreate(alias, attestationChallenge = "enrolment-42".encodeToByteArray())
        val chain = signer.attestationChain
        assertTrue(chain.isNotEmpty())

        val leaf = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(chain.first())) as X509Certificate
        assertContentEquals(signer.publicKey, leaf.publicKey.encoded)
        // 1.3.6.1.4.1.11129.2.1.17 is the Android key attestation extension; a key created
        // with a challenge carries it.
        assertNotNull(leaf.getExtensionValue("1.3.6.1.4.1.11129.2.1.17"))
    }

    @Test
    fun reportsWhereTheKeyLives() {
        val level = KeystoreSigner.getOrCreate(alias).securityLevel
        // Which level depends on the device; an emulator reports SOFTWARE or TRUSTED_ENVIRONMENT.
        assertTrue(level in KeystoreSigner.SecurityLevel.entries)
    }
}
