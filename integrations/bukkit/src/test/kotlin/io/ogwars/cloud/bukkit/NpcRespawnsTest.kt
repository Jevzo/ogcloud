package io.ogwars.cloud.bukkit

import io.ogwars.cloud.npc.NpcHub
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import io.kotest.matchers.collections.shouldBeEmpty
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.util.UUID

class NpcRespawnsTest {
    private val steve = UUID.randomUUID()
    private val hub = mockk<NpcHub<*>>(relaxed = true)
    private val after = mutableListOf<Runnable>()

    @Test
    fun `a respawning client gets its NPCs again, but only after the packet that drops them`() {
        send(PacketType.Play.Server.RESPAWN)
        verify(exactly = 0) { hub.reset(steve) }

        after.forEach(Runnable::run)

        verify(exactly = 1) { hub.reset(steve) }
    }

    @Test
    fun `other packets change nothing`() {
        send(PacketType.Play.Server.UPDATE_HEALTH)

        after.shouldBeEmpty()
    }

    private fun send(type: PacketType.Play.Server) =
        NpcRespawns(hub).onPacketSend(
            mockk<PacketSendEvent> {
                every { packetType } returns type
                every { user.uuid } returns steve
                every { tasksAfterSend } returns after
            },
        )
}
