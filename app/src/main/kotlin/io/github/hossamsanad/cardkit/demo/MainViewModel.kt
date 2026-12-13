package io.github.hossamsanad.cardkit.demo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hossamsanad.cardkit.CardChannel
import io.github.hossamsanad.cardkit.CardKitException
import io.github.hossamsanad.cardkit.CardScan
import io.github.hossamsanad.cardkit.CardScanner
import io.github.hossamsanad.cardkit.CardStatusException
import io.github.hossamsanad.cardkit.ExchangeListener
import io.github.hossamsanad.cardkit.Tag
import io.github.hossamsanad.cardkit.Tlv
import io.github.hossamsanad.cardkit.android.KeystoreSigner
import io.github.hossamsanad.cardkit.binding.VerifierClient
import io.github.hossamsanad.cardkit.binding.VerifierException
import io.github.hossamsanad.cardkit.find
import io.github.hossamsanad.cardkit.hexToBytes
import io.github.hossamsanad.cardkit.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest
import kotlin.time.DurationUnit

/** One line of the protocol trace. */
data class TraceEntry(val command: String, val response: String, val millis: Double)

/** One data object, flattened for a list: [depth] is its nesting level. */
data class TlvRow(val depth: Int, val tag: String, val name: String?, val value: String?)

/** A titled group of rows: the answer to SELECT, or one record. */
data class TlvSection(val title: String, val rows: List<TlvRow>, val raw: String?)

data class CardUiState(
    val source: String? = null,
    val label: String? = null,
    val sections: List<TlvSection> = emptyList(),
    val trace: List<TraceEntry> = emptyList(),
    val error: String? = null,
)

data class KeyUiState(
    val exists: Boolean = false,
    val securityLevel: String? = null,
    val fingerprint: String? = null,
    val chainLength: Int = 0,
    val busy: Boolean = false,
    val result: String? = null,
)

class MainViewModel : ViewModel() {
    private val _card = MutableStateFlow(CardUiState())
    val card: StateFlow<CardUiState> = _card.asStateFlow()

    private val _key = MutableStateFlow(KeyUiState())
    val key: StateFlow<KeyUiState> = _key.asStateFlow()

    /** Appends to the trace. Called from whichever thread talks to the card. */
    val traceListener = ExchangeListener { exchange ->
        val entry = TraceEntry(
            command = exchange.command.toHex(" "),
            response = exchange.response.toHex(" "),
            millis = exchange.duration.toDouble(DurationUnit.MILLISECONDS),
        )
        _card.update { it.copy(trace = it.trace + entry) }
    }

    init {
        refreshKey()
    }

    // Card

    fun readSimulatedCard() {
        viewModelScope.launch {
            scan("Simulated card", CardChannel(DemoCard.create(), traceListener))
        }
    }

    /**
     * Reads the first application the card has out of the ones this app knows. [channel]
     * must report to [traceListener].
     */
    suspend fun scan(source: String, channel: CardChannel) {
        _card.value = CardUiState(source = source)
        try {
            val scan = selectFirstKnown(channel)
            if (scan == null) {
                _card.update { it.copy(error = "The card has none of the applications this app looks for.") }
            } else {
                _card.update { it.copy(label = labelOf(scan), sections = sectionsOf(scan)) }
            }
        } catch (failure: CardKitException) {
            onReadFailure(failure)
        }
    }

    fun onReadFailure(failure: CardKitException) {
        _card.update { it.copy(error = failure.message ?: "The card could not be read.") }
    }

    private suspend fun selectFirstKnown(channel: CardChannel): CardScan? {
        for (aid in KNOWN_AIDS) {
            try {
                return CardScanner.scan(channel, aid)
            } catch (notPresent: CardStatusException) {
                // Try the next application.
            }
        }
        return null
    }

    private fun labelOf(scan: CardScan): String =
        scan.fileControlInformation?.find(Tag(0x50))?.value?.decodeToString() ?: scan.aid.toHex()

    private fun sectionsOf(scan: CardScan): List<TlvSection> = buildList {
        add(section("Answer to SELECT", scan.fileControlInformation, scan.selectResponse))
        for (record in scan.records) {
            add(section("File ${record.sfi}, record ${record.number}", record.tlv, record.content))
        }
    }

    private fun section(title: String, tlv: List<Tlv>?, raw: ByteArray): TlvSection =
        if (tlv == null) {
            TlvSection(title, emptyList(), raw.toHex(" "))
        } else {
            TlvSection(title, buildList { tlv.forEach { flatten(it, 0, this) } }, null)
        }

    private fun flatten(tlv: Tlv, depth: Int, into: MutableList<TlvRow>) {
        val name = TAG_NAMES[tlv.tag.value]
        when (tlv) {
            is Tlv.Constructed -> {
                into += TlvRow(depth, tlv.tag.toString(), name, null)
                tlv.children.forEach { flatten(it, depth + 1, into) }
            }
            is Tlv.Primitive -> into += TlvRow(depth, tlv.tag.toString(), name, display(tlv))
        }
    }

    private fun display(tlv: Tlv.Primitive): String {
        val value = tlv.value
        val hex = value.toHex(" ")
        // Show text for the tags that are defined as text, next to the bytes.
        return if (tlv.tag.value in TEXT_TAGS && value.all { it in 0x20..0x7E }) {
            "$hex  \"${value.decodeToString()}\""
        } else {
            hex
        }
    }

    // Device key

    private fun refreshKey() {
        viewModelScope.launch {
            val state = withContext(Dispatchers.Default) {
                if (!KeystoreSigner.exists(KEY_ALIAS)) return@withContext KeyUiState()
                val signer = KeystoreSigner.getOrCreate(KEY_ALIAS)
                KeyUiState(
                    exists = true,
                    securityLevel = signer.securityLevel.name,
                    fingerprint = MessageDigest.getInstance("SHA-256").digest(signer.publicKey).toHex(" ").take(47),
                    chainLength = signer.attestationChain.size,
                )
            }
            _key.update { state.copy(result = it.result) }
        }
    }

    fun createKey() {
        viewModelScope.launch {
            _key.update { it.copy(busy = true, result = null) }
            withContext(Dispatchers.Default) { KeystoreSigner.getOrCreate(KEY_ALIAS) }
            _key.update { it.copy(busy = false) }
            refreshKey()
        }
    }

    fun deleteKey() {
        viewModelScope.launch {
            withContext(Dispatchers.Default) { KeystoreSigner.delete(KEY_ALIAS) }
            _key.value = KeyUiState()
        }
    }

    /** Enrols the key with the verifier at [baseUrl] and answers one challenge. */
    fun enrollAndProve(baseUrl: String) {
        viewModelScope.launch {
            _key.update { it.copy(busy = true, result = null) }
            val result = try {
                // Plain http is accepted in debug builds only, for a verifier on the
                // development machine.
                val client = VerifierClient.create(baseUrl.trim(), allowCleartext = BuildConfig.DEBUG)
                val signer = withContext(Dispatchers.Default) { KeystoreSigner.getOrCreate(KEY_ALIAS) }
                val enrolment = client.enroll(signer)
                val verified = client.prove(enrolment.deviceId, signer)
                if (verified) {
                    "Verified. Attestation: ${enrolment.attestation}"
                } else {
                    "The verifier rejected the signature."
                }
            } catch (refused: VerifierException) {
                "The verifier answered ${refused.status}."
            } catch (invalid: IllegalArgumentException) {
                "Not a usable verifier address. It must start with https://"
            } catch (unreachable: IOException) {
                "The verifier could not be reached."
            }
            _key.update { it.copy(busy = false, result = result) }
            refreshKey()
        }
    }

    private companion object {
        const val KEY_ALIAS = "cardkit-demo-device-key"

        /** Applications the app tries to select, in order. */
        val KNOWN_AIDS: List<ByteArray> = listOf(
            DemoCard.AID.hexToBytes(),
            // "2PAY.SYS.DDF01": the public directory contactless payment cards answer to.
            "2PAY.SYS.DDF01".encodeToByteArray(),
        )

        val TAG_NAMES: Map<Int, String> = mapOf(
            0x4F to "Application identifier",
            0x50 to "Application label",
            0x5A to "Card number",
            0x61 to "Application template",
            0x6F to "File control information",
            0x70 to "Record template",
            0x84 to "Dedicated file name",
            0x87 to "Application priority",
            0xA5 to "Proprietary information",
            0x5F20 to "Cardholder name",
            0x5F24 to "Expiry date",
            0x9F36 to "Transaction counter",
            0xBF0C to "Issuer discretionary data",
        )

        val TEXT_TAGS: Set<Int> = setOf(0x50, 0x5F20)
    }
}
