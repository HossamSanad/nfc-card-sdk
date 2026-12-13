package io.github.hossamsanad.cardkit.binding

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * A signing key that belongs to this device.
 *
 * The private key never appears in the interface, which is what lets an implementation keep
 * it in hardware: the Android Keystore or StrongBox, or the Secure Enclave on iOS.
 */
public interface DeviceSigner {
    /** The public key as an X.509 SubjectPublicKeyInfo. An EC key on P-256. */
    public val publicKey: ByteArray

    /**
     * Certificates in which the platform vouches for the key, leaf first, each DER encoded.
     * Empty when the platform offers no attestation.
     */
    public val attestationChain: List<ByteArray>

    /** Signs [message] with ECDSA and SHA-256 and returns the ASN.1 DER signature. */
    public suspend fun sign(message: ByteArray): ByteArray
}

/**
 * A [DeviceSigner] whose key lives in process memory. For tests and desktop tools only: it
 * offers none of the protection the interface exists to allow.
 */
public class SoftwareSigner(private val keyPair: KeyPair = generateKeyPair()) : DeviceSigner {
    override val publicKey: ByteArray get() = keyPair.public.encoded

    override val attestationChain: List<ByteArray> get() = emptyList()

    override suspend fun sign(message: ByteArray): ByteArray =
        Signature.getInstance(ProofMessage.SIGNATURE_ALGORITHM).run {
            initSign(keyPair.private)
            update(message)
            sign()
        }

    public companion object {
        /** Generates an EC key pair on P-256. */
        public fun generateKeyPair(): KeyPair =
            KeyPairGenerator.getInstance("EC").run {
                initialize(ECGenParameterSpec("secp256r1"))
                generateKeyPair()
            }
    }
}
