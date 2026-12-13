package io.github.hossamsanad.cardkit.binding

import kotlinx.serialization.Serializable

// The JSON bodies of the verifier's REST API. Binary values travel as standard Base64.

/** Body of `POST /v1/devices`. */
@Serializable
public data class EnrollRequest(
    /** The device's public key: an X.509 SubjectPublicKeyInfo for an EC key on P-256. */
    public val publicKey: String,
    /** The key's attestation certificates, leaf first; empty if the platform has none. */
    public val attestationChain: List<String> = emptyList(),
)

/** How much the verifier knows about where a device's key lives. */
@Serializable
public enum class AttestationLevel {
    /** No certificates were sent: the key may be an ordinary software key. */
    NONE,

    /** The certificates form a valid chain to the key, but its root is not one we trust. */
    CHAIN_VALID,

    /** The certificates form a valid chain from the key to a configured trust anchor. */
    CHAIN_TRUSTED,
}

/** Answer to `POST /v1/devices`. */
@Serializable
public data class EnrollResponse(public val deviceId: String, public val attestation: AttestationLevel)

/** Answer to `POST /v1/devices/{deviceId}/challenges`. */
@Serializable
public data class ChallengeResponse(
    public val challengeId: String,
    /** Random bytes the device must sign, see [ProofMessage]. */
    public val nonce: String,
    public val expiresInSeconds: Long,
)

/** Body of `POST /v1/challenges/{challengeId}/proof`. */
@Serializable
public data class ProofRequest(
    /** ECDSA signature over [ProofMessage.build], ASN.1 DER encoded. */
    public val signature: String,
)

/** Answer to `POST /v1/challenges/{challengeId}/proof`. */
@Serializable
public data class ProofResponse(public val verified: Boolean)

/** Body of every error answer. */
@Serializable
public data class ErrorResponse(public val error: String)
