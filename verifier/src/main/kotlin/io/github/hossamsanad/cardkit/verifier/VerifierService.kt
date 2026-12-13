package io.github.hossamsanad.cardkit.verifier

import io.github.hossamsanad.cardkit.binding.AttestationLevel
import io.github.hossamsanad.cardkit.binding.ProofMessage
import io.ktor.http.HttpStatusCode
import java.io.ByteArrayInputStream
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A request the service refuses; [status] and the message go back to the caller. */
class ApiException(val status: HttpStatusCode, message: String) : RuntimeException(message)

class Device(val id: String, val publicKey: PublicKey, val attestation: AttestationLevel)

class Challenge(val id: String, val deviceId: String, val nonce: ByteArray, val expiresAt: Instant)

/**
 * Enrols device keys and checks that a device still holds its key.
 *
 * State is kept in memory: the service is a reference implementation of the protocol, and a
 * restart forgets every device. All limits that keep one caller from exhausting that memory
 * are constants below.
 *
 * @param trustAnchors root certificates whose attestation chains earn
 * [AttestationLevel.CHAIN_TRUSTED].
 */
class VerifierService(
    private val clock: Clock = Clock.systemUTC(),
    private val random: SecureRandom = SecureRandom(),
    private val trustAnchors: Collection<X509Certificate> = emptyList(),
    val challengeTtl: Duration = Duration.ofMinutes(2),
) {
    private val devices = ConcurrentHashMap<String, Device>()
    private val challenges = ConcurrentHashMap<String, Challenge>()

    fun enroll(publicKeyBase64: String, chainBase64: List<String>): Device {
        val keyBytes = decode(publicKeyBase64, "publicKey")
        val publicKey = parseP256Key(keyBytes)
        val level = if (chainBase64.isEmpty()) AttestationLevel.NONE else checkChain(keyBytes, chainBase64)

        if (devices.size >= MAX_DEVICES) throw ApiException(HttpStatusCode.ServiceUnavailable, "device limit reached")
        // 128 random bits from SecureRandom: identifiers cannot be guessed or enumerated.
        val id = UUID(random.nextLong(), random.nextLong()).toString()
        return Device(id, publicKey, level).also { devices[id] = it }
    }

    fun challenge(deviceId: String): Challenge {
        if (!devices.containsKey(deviceId)) throw ApiException(HttpStatusCode.NotFound, "unknown device")
        val now = clock.instant()
        challenges.values.removeIf { it.expiresAt <= now }
        if (challenges.values.count { it.deviceId == deviceId } >= MAX_OPEN_CHALLENGES_PER_DEVICE) {
            throw ApiException(HttpStatusCode.TooManyRequests, "too many open challenges")
        }
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val id = UUID(random.nextLong(), random.nextLong()).toString()
        return Challenge(id, deviceId, nonce, now.plus(challengeTtl)).also { challenges[id] = it }
    }

    /**
     * Checks a signature over a challenge. The challenge is used up by the attempt whether it
     * succeeds or not, so a signature can never be replayed and a guess can never be retried.
     */
    fun verify(challengeId: String, signatureBase64: String): Boolean {
        val signature = decode(signatureBase64, "signature")
        // remove() is atomic: of two concurrent attempts, only one gets the challenge.
        val challenge = challenges.remove(challengeId) ?: throw ApiException(HttpStatusCode.NotFound, "unknown challenge")
        if (challenge.expiresAt <= clock.instant()) throw ApiException(HttpStatusCode.Gone, "challenge expired")
        val device = devices[challenge.deviceId] ?: throw ApiException(HttpStatusCode.NotFound, "unknown device")

        return try {
            Signature.getInstance(ProofMessage.SIGNATURE_ALGORITHM).run {
                initVerify(device.publicKey)
                update(ProofMessage.build(device.id, challenge.nonce))
                verify(signature)
            }
        } catch (malformed: GeneralSecurityException) {
            // Bytes that are not a DER signature at all are simply not a valid signature.
            false
        }
    }

    private fun decode(base64: String, field: String): ByteArray = try {
        Base64.getDecoder().decode(base64)
    } catch (invalid: IllegalArgumentException) {
        throw ApiException(HttpStatusCode.BadRequest, "$field is not valid Base64")
    }

    private fun parseP256Key(encoded: ByteArray): PublicKey {
        val key = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))
        } catch (invalid: GeneralSecurityException) {
            throw ApiException(HttpStatusCode.BadRequest, "publicKey is not an EC public key")
        }
        // Accept the one curve the protocol names, so no weaker one can be enrolled.
        val params = (key as ECPublicKey).params
        if (params.curve != P256.curve || params.generator != P256.generator || params.order != P256.order) {
            throw ApiException(HttpStatusCode.BadRequest, "publicKey is not on P-256")
        }
        return key
    }

    /**
     * Checks that the certificates lead from the enrolled key upwards: the leaf certifies
     * exactly that key, every certificate is within its validity period and is signed by the
     * next one, and the last one is self-signed.
     *
     * Not checked: revocation, and the Android key attestation extension that says whether
     * the key is in a TEE or StrongBox and which challenge it was created for.
     */
    private fun checkChain(keyBytes: ByteArray, chainBase64: List<String>): AttestationLevel {
        if (chainBase64.size > MAX_CHAIN_LENGTH) throw ApiException(HttpStatusCode.BadRequest, "attestation chain too long")
        val factory = CertificateFactory.getInstance("X.509")
        val now = Date.from(clock.instant())
        try {
            val chain = chainBase64.map {
                factory.generateCertificate(ByteArrayInputStream(decode(it, "attestationChain"))) as X509Certificate
            }
            if (!chain.first().publicKey.encoded.contentEquals(keyBytes)) {
                throw ApiException(HttpStatusCode.UnprocessableEntity, "attestation is for a different key")
            }
            chain.forEachIndexed { index, certificate ->
                certificate.checkValidity(now)
                val issuer = chain.getOrElse(index + 1) { certificate }
                certificate.verify(issuer.publicKey)
            }
            val root = chain.last()
            return if (trustAnchors.any { it.encoded.contentEquals(root.encoded) }) {
                AttestationLevel.CHAIN_TRUSTED
            } else {
                AttestationLevel.CHAIN_VALID
            }
        } catch (invalid: GeneralSecurityException) {
            throw ApiException(HttpStatusCode.UnprocessableEntity, "attestation chain is not valid")
        }
    }

    companion object {
        const val NONCE_BYTES = 32
        const val MAX_DEVICES = 10_000
        const val MAX_OPEN_CHALLENGES_PER_DEVICE = 5
        const val MAX_CHAIN_LENGTH = 10

        private val P256: ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }
}
