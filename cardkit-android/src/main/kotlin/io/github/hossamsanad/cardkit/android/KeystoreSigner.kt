package io.github.hossamsanad.cardkit.android

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import io.github.hossamsanad.cardkit.binding.DeviceSigner
import io.github.hossamsanad.cardkit.binding.ProofMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.spec.ECGenParameterSpec

/**
 * A [DeviceSigner] whose private key is generated inside the Android Keystore and cannot be
 * exported from it. Signing happens in the keystore; this process only ever holds a handle.
 *
 * The key is created in StrongBox, a dedicated secure element, when the device has one, and
 * in the trusted execution environment otherwise. [securityLevel] says which.
 */
public class KeystoreSigner private constructor(
    private val privateKey: PrivateKey,
    private val certificates: List<Certificate>,
) : DeviceSigner {

    /** Where the private key lives. */
    public enum class SecurityLevel {
        /** A dedicated secure element with its own CPU and storage. */
        STRONGBOX,

        /** The trusted execution environment of the main processor. */
        TRUSTED_ENVIRONMENT,

        /** Software only. Typical for emulators. */
        SOFTWARE,

        /** The keystore did not say. */
        UNKNOWN,
    }

    override val publicKey: ByteArray get() = certificates.first().publicKey.encoded

    /**
     * The certificate chain the keystore issued for the key. On devices with hardware
     * attestation it leads to a Google root and its leaf describes the key.
     */
    override val attestationChain: List<ByteArray> get() = certificates.map { it.encoded }

    public val securityLevel: SecurityLevel
        get() {
            val info = KeyFactory.getInstance(privateKey.algorithm, ANDROID_KEYSTORE)
                .getKeySpec(privateKey, KeyInfo::class.java)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> SecurityLevel.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> SecurityLevel.TRUSTED_ENVIRONMENT
                    KeyProperties.SECURITY_LEVEL_SOFTWARE -> SecurityLevel.SOFTWARE
                    else -> SecurityLevel.UNKNOWN
                }
            } else {
                // Before Android 12 the keystore only says "secure hardware or not".
                @Suppress("DEPRECATION")
                if (info.isInsideSecureHardware) SecurityLevel.TRUSTED_ENVIRONMENT else SecurityLevel.SOFTWARE
            }
        }

    override suspend fun sign(message: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        Signature.getInstance(ProofMessage.SIGNATURE_ALGORITHM).run {
            initSign(privateKey)
            update(message)
            sign()
        }
    }

    public companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"

        private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

        /**
         * Returns the signer for the key stored under [alias], creating the key first if
         * there is none.
         *
         * @param attestationChallenge bytes from the verifier to embed in a new key's
         * attestation certificate, proving the key was created for this enrolment. Ignored
         * when the key already exists.
         */
        public fun getOrCreate(alias: String, attestationChallenge: ByteArray? = null): KeystoreSigner {
            val store = keyStore()
            if (!store.containsAlias(alias)) generate(alias, attestationChallenge)
            return load(store, alias) ?: load(keyStore(), alias) ?: error("key $alias could not be created")
        }

        /** Whether a key is stored under [alias]. */
        public fun exists(alias: String): Boolean = keyStore().containsAlias(alias)

        /** Deletes the key stored under [alias], if any. The key cannot be recovered. */
        public fun delete(alias: String) {
            keyStore().deleteEntry(alias)
        }

        private fun load(store: KeyStore, alias: String): KeystoreSigner? {
            val key = store.getKey(alias, null) as? PrivateKey ?: return null
            val chain = store.getCertificateChain(alias)?.toList().orEmpty()
            if (chain.isEmpty()) return null
            return KeystoreSigner(key, chain)
        }

        private fun generate(alias: String, attestationChallenge: ByteArray?) {
            fun spec(strongBox: Boolean) =
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setIsStrongBoxBacked(strongBox)
                    .apply { if (attestationChallenge != null) setAttestationChallenge(attestationChallenge) }
                    .build()

            fun generate(strongBox: Boolean) {
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).run {
                    initialize(spec(strongBox))
                    generateKeyPair()
                }
            }

            try {
                generate(strongBox = true)
            } catch (unavailable: StrongBoxUnavailableException) {
                generate(strongBox = false)
            }
        }
    }
}
