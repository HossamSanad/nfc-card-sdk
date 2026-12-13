package io.github.hossamsanad.cardkit.demo

import io.github.hossamsanad.cardkit.CardTransport
import io.github.hossamsanad.cardkit.Tag
import io.github.hossamsanad.cardkit.Tlv
import io.github.hossamsanad.cardkit.android.CardEmulationService
import io.github.hossamsanad.cardkit.hexToBytes
import io.github.hossamsanad.cardkit.sim.SimulatedCard
import io.github.hossamsanad.cardkit.sim.simulatedCard

/**
 * The fictional card the app reads when no real one is at hand, and the card the phone
 * itself pretends to be for another phone.
 *
 * Its identifier starts with F0, the range reserved for unregistered identifiers, and all
 * of its content is made up. It imitates no real card scheme.
 */
object DemoCard {
    const val AID = "F00000000101"
    const val LABEL = "CARDKIT DEMO"

    fun create(): SimulatedCard = simulatedCard {
        application(aid = AID, label = LABEL) {
            record(
                sfi = 1,
                number = 1,
                content = Tlv.Constructed(
                    Tag(0x70),
                    listOf(
                        Tlv.Primitive(Tag(0x5F20), "DEMO HOLDER".encodeToByteArray()),
                        Tlv.Primitive(Tag(0x5A), "0000000000000000".hexToBytes()),
                        Tlv.Primitive(Tag(0x5F24), "301231".hexToBytes()),
                    ),
                ),
            )
            record(
                sfi = 2,
                number = 1,
                content = Tlv.Constructed(Tag(0x70), listOf(Tlv.Primitive(Tag(0x9F36), "002A".hexToBytes()))),
            )
            record(
                sfi = 2,
                number = 2,
                content = Tlv.Constructed(Tag(0x70), listOf(Tlv.Primitive(Tag(0xDF8101), "CAFE".hexToBytes()))),
            )
        }
    }
}

/** Host card emulation: this phone answers a reader as [DemoCard]. */
class DemoCardService : CardEmulationService() {
    override fun createCard(): CardTransport = DemoCard.create()

    override fun onCardDeactivated(card: CardTransport) {
        // The next reader starts with nothing selected, as with a card entering the field.
        (card as SimulatedCard).reset()
    }
}
