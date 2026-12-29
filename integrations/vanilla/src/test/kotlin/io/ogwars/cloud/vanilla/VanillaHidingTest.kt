package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.visibility.Visibility
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.minecraft.SharedConstants
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundSetTimePacket
import net.minecraft.server.Bootstrap
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.EntityTypes
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.util.UUID

/** What needs no mixin; the rest is tried on real servers. */
class VanillaHidingTest {
    private val rita = UUID.randomUUID()
    private val steve = UUID.randomUUID()
    private val visibility =
        mockk<Visibility> {
            every { isHidden(any()) } answers { firstArg<UUID>() == rita }
            every { sees(any(), any()) } answers { secondArg<UUID>() != rita }
        }
    private val hiding = VanillaHiding(visibility)
    private val viewer =
        mockk<ServerPlayer>(
            relaxed = true,
        ) { every { uuid } returns steve }.apply { connection = mockk(relaxed = true) }

    /** A player's name as Minecraft puts it into its sentences. */
    private fun named(
        player: UUID,
        name: String,
    ): Component =
        Component.literal("").append(Component.literal(name)).withStyle {
            it.withHoverEvent(
                HoverEvent.ShowEntity(
                    HoverEvent.EntityTooltipInfo(EntityTypes.PLAYER, player, Component.literal(name)),
                ),
            )
        }

    @Test
    fun `nothing is announced that names a hidden player, whoever else it names`() {
        val names = listOf(named(steve, "Steve"), named(rita, "Rita"))

        names.map { hiding.namesNobody(Component.translatable("multiplayer.player.joined", it)) } shouldBe
            listOf(true, false)
        hiding.namesNobody(Component.translatable("death.attack.player", *names.toTypedArray())) shouldBe false
        hiding.namesNobody(Component.literal("The round starts, Rita")) shouldBe true
    }

    @Test
    fun `whom a client never saw does not leave its tablist`() {
        fun left(vararg players: UUID) = hiding.filtered(viewer, ClientboundPlayerInfoRemovePacket(players.toList()))

        left(steve, rita).shouldBeInstanceOf<ClientboundPlayerInfoRemovePacket>().profileIds() shouldBe listOf(steve)
        left(rita).shouldBeInstanceOf<ClientboundPlayerInfoRemovePacket>().profileIds() shouldBe emptyList()
        val other = mockk<ClientboundSetTimePacket>()
        hiding.filtered(viewer, other) shouldBe other
    }

    @Test
    fun `the server looks at a player again once, however many no longer see them`() {
        val world = mockk<ServerLevel>(relaxed = true)
        val hidden =
            mockk<ServerPlayer>(relaxed = true) {
                every { uuid } returns rita
                every { level() } returns world
            }
        val curtain = VanillaCurtain()
        repeat(3) { curtain.draw(viewer, hidden, seen = false) }

        repeat(2) { curtain.tick() }

        verify(exactly = 1) { world.chunkSource.move(hidden) }
        verify(exactly = 1) { world.waypointManager.updateWaypoint(hidden) }
    }

    private companion object {
        @JvmStatic
        @BeforeAll
        fun minecraft() {
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
    }
}
