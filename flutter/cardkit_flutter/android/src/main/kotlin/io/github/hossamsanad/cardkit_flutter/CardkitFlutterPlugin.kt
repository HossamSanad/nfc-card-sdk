package io.github.hossamsanad.cardkit_flutter

import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.github.hossamsanad.cardkit.CardChannel
import io.github.hossamsanad.cardkit.CardScanner
import io.github.hossamsanad.cardkit.MalformedDataException
import io.github.hossamsanad.cardkit.Tag
import io.github.hossamsanad.cardkit.Tlv
import io.github.hossamsanad.cardkit.hexToBytes
import io.github.hossamsanad.cardkit.sim.SimulatedCard
import io.github.hossamsanad.cardkit.sim.simulatedCard
import kotlin.time.DurationUnit

/** The Android side of the plugin: a thin adapter from the Pigeon interface to the CardKit SDK. */
class CardkitFlutterPlugin :
    FlutterPlugin,
    CardKitHostApi {

    override fun onAttachedToEngine(flutterPluginBinding: FlutterPlugin.FlutterPluginBinding) {
        CardKitHostApi.setUp(flutterPluginBinding.binaryMessenger, this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        CardKitHostApi.setUp(binding.binaryMessenger, null)
    }

    override fun parseTlv(data: ByteArray, maxDepth: Long): List<TlvEntryMessage> {
        if (maxDepth !in 0..255) throw FlutterError("invalid-argument", "maxDepth must be 0 to 255")
        val objects = try {
            Tlv.parse(data, maxDepth.toInt())
        } catch (malformed: MalformedDataException) {
            // The offset travels as the error's details; Dart turns this into MalformedTlvException.
            throw FlutterError("malformed", malformed.message, malformed.offset?.toLong())
        }
        return buildList { objects.forEach { flatten(it, depth = 0, into = this) } }
    }

    /** Document order with depths: the same flat shape the Rust decoder uses across its FFI. */
    private fun flatten(tlv: Tlv, depth: Long, into: MutableList<TlvEntryMessage>) {
        when (tlv) {
            is Tlv.Primitive -> into += TlvEntryMessage(tlv.tag.value.toLong(), depth, false, tlv.value)
            is Tlv.Constructed -> {
                into += TlvEntryMessage(tlv.tag.value.toLong(), depth, true, ByteArray(0))
                tlv.children.forEach { flatten(it, depth + 1, into) }
            }
        }
    }

    override suspend fun scanSimulatedCard(): CardScanMessage {
        val trace = ArrayList<ExchangeMessage>()
        val channel = CardChannel(demoCard(), { exchange ->
            trace += ExchangeMessage(
                exchange.command,
                exchange.response,
                exchange.duration.toLong(DurationUnit.MICROSECONDS),
            )
        })
        val scan = CardScanner.scan(channel, DEMO_AID.hexToBytes())
        return CardScanMessage(
            aid = scan.aid,
            selectResponse = scan.selectResponse,
            records = scan.records.map { RecordMessage(it.sfi.toLong(), it.number.toLong(), it.content) },
            trace = trace,
        )
    }

    private companion object {
        // F0... is the range reserved for unregistered identifiers. All content is made up.
        const val DEMO_AID = "F00000000101"

        fun demoCard(): SimulatedCard = simulatedCard {
            application(aid = DEMO_AID, label = "CARDKIT DEMO") {
                record(
                    sfi = 1,
                    number = 1,
                    content = Tlv.Constructed(
                        Tag(0x70),
                        listOf(
                            Tlv.Primitive(Tag(0x5F20), "DEMO HOLDER".encodeToByteArray()),
                            Tlv.Primitive(Tag(0x5F24), "301231".hexToBytes()),
                        ),
                    ),
                )
                record(
                    sfi = 2,
                    number = 1,
                    content = Tlv.Constructed(Tag(0x70), listOf(Tlv.Primitive(Tag(0x9F36), "002A".hexToBytes()))),
                )
            }
        }
    }
}
