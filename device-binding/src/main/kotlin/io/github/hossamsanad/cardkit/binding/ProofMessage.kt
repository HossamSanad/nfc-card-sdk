package io.github.hossamsanad.cardkit.binding

/**
 * The bytes a device signs to answer a challenge. Client and verifier both build them here,
 * so they cannot drift apart.
 *
 * The message is `"cardkit-proof-v1" 00 | length(deviceId) | deviceId | nonce`:
 *
 * - the fixed prefix keeps a signature made for this protocol from being valid in any other
 *   use of the same key;
 * - the device identifier binds the signature to one enrolment;
 * - the two-byte length before the identifier makes the split between identifier and nonce
 *   unambiguous.
 */
public object ProofMessage {
    /** JCA name of the signature scheme: ECDSA over P-256 with SHA-256. */
    public const val SIGNATURE_ALGORITHM: String = "SHA256withECDSA"

    private val PREFIX = "cardkit-proof-v1\u0000".encodeToByteArray()

    public fun build(deviceId: String, nonce: ByteArray): ByteArray {
        val id = deviceId.encodeToByteArray()
        require(id.size <= 0xFFFF) { "device identifier too long" }
        return PREFIX + byteArrayOf((id.size ushr 8).toByte(), id.size.toByte()) + id + nonce
    }
}
