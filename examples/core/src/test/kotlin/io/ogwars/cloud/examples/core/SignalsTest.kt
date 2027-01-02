package io.ogwars.cloud.examples.core

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import org.junit.jupiter.api.Test
import java.util.UUID

class SignalsTest {
    private val channels = FakeChannels()
    private val signals = Signals(channels)
    private val heard = mutableListOf<Any>()
    private val steve = UUID.randomUUID()
    private val alex = UUID.randomUUID()

    init {
        signals.listen(
            object : SignalListener {
                override fun told(tell: Tell) {
                    heard.add(listOf(tell.players, tell.server, tell.text, tell.from))
                }

                override fun partyChanged(players: Collection<UUID>) {
                    heard.add(players)
                }

                override fun asked(
                    player: UUID,
                    command: String,
                ) {
                    heard.add(player to command)
                }
            },
        )
    }

    @Test
    fun `what one proxy says, the others hear as it was said`() {
        val words = text("Hello", NamedTextColor.GOLD).clickEvent(ClickEvent.runCommand("/party join ABCDE"))
        signals.tell(Tell(listOf(steve), null, words, alex))
        signals.tell(Tell(emptyList(), "s-1", words, null))
        signals.partyChanged(listOf(steve, alex))
        signals.ask(steve, "friend list")
        heard shouldContainExactly
            listOf(
                listOf(listOf(steve), null, words, alex),
                listOf(emptyList<UUID>(), "s-1", words, null),
                listOf(steve, alex),
                steve to "friend list",
            )
    }

    @Test
    fun `words for nobody are not sent, and a message nobody can read ends nothing`() {
        signals.tell(Tell(emptyList(), null, text("Hello"), null))
        channels.publish("examples.network", "tell", "no json".encodeToByteArray())
        channels.publish("examples.network", "something new", "{}".encodeToByteArray())
        signals.ask(steve, "friend list")
        heard.size shouldBe 1
    }
}
