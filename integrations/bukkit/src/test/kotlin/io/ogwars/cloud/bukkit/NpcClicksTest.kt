package io.ogwars.cloud.bukkit

import io.ogwars.cloud.npc.NpcHub
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketReceiveEvent
import com.github.retrooper.packetevents.manager.server.ServerVersion
import com.github.retrooper.packetevents.netty.buffer.ByteBufOperator
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.util.UUID

/** Feeds the packets as clients send them, since what a click looks like changed in Minecraft 26.1. */
class NpcClicksTest {
    private val steve = UUID.randomUUID()
    private val hub = mockk<NpcHub<*>>(relaxed = true)
    private val clicks = NpcClicks(hub)

    @BeforeEach
    fun `packets are read from plain bytes`() {
        val bytes = mockk<ByteBufOperator>(relaxed = true)
        every { bytes.readByte(any()) } answers { firstArg<ByteBuffer>().get() }
        every { bytes.readUnsignedByte(any()) } answers { firstArg<ByteBuffer>().get().toShort() }
        every { bytes.readFloat(any()) } answers { firstArg<ByteBuffer>().getFloat() }
        PacketEvents.setAPI(mockk(relaxed = true) { every { nettyManager.byteBufOperator } returns bytes })
    }

    @Test
    fun `one right click on 26 1 and later is one packet, at a point`() {
        receive(ServerVersion.V_26_1, PacketType.Play.Client.INTERACT_ENTITY, NPC, MAIN_HAND, NO_OFFSET, STANDING)

        verify(exactly = 1) { hub.clicked(steve, NPC.toInt(), rightClick = true) }
    }

    @Test
    fun `the off hand's share of a right click on 26 1 and later does not count`() {
        receive(ServerVersion.V_26_1, PacketType.Play.Client.INTERACT_ENTITY, NPC, OFF_HAND, NO_OFFSET, STANDING)

        verify(exactly = 0) { hub.clicked(any(), any(), any()) }
    }

    @Test
    fun `an attack on 26 1 and later is a packet of its own`() {
        receive(ServerVersion.V_26_1, PacketType.Play.Client.ATTACK, NPC)

        verify(exactly = 1) { hub.clicked(steve, NPC.toInt(), rightClick = false) }
    }

    @Test
    fun `on 1 8 a right click at a point counts, as an armor stand gets no other`() {
        val at = ByteArray(3 * Float.SIZE_BYTES)
        receive(ServerVersion.V_1_8_8, PacketType.Play.Client.INTERACT_ENTITY, NPC, INTERACT_AT, *at)

        verify(exactly = 1) { hub.clicked(steve, NPC.toInt(), rightClick = true) }
    }

    @Test
    fun `on 1 8 a plain right click counts`() {
        receive(ServerVersion.V_1_8_8, PacketType.Play.Client.INTERACT_ENTITY, NPC, INTERACT)

        verify(exactly = 1) { hub.clicked(steve, NPC.toInt(), rightClick = true) }
    }

    @Test
    fun `an attack on 1 8 is a left click`() {
        receive(ServerVersion.V_1_8_8, PacketType.Play.Client.INTERACT_ENTITY, NPC, ATTACK)

        verify(exactly = 1) { hub.clicked(steve, NPC.toInt(), rightClick = false) }
    }

    private fun receive(
        version: ServerVersion,
        type: PacketType.Play.Client,
        vararg packet: Byte,
    ) {
        val event =
            mockk<PacketReceiveEvent>(relaxed = true) {
                every { packetType } returns type
                every { serverVersion } returns version
                every { byteBuf } returns ByteBuffer.wrap(packet)
                every { lastUsedWrapper } returns null
                every { user.uuid } returns steve
            }
        clicks.onPacketReceive(event)
    }

    private companion object {
        const val NPC: Byte = 42
        const val MAIN_HAND: Byte = 0
        const val OFF_HAND: Byte = 1
        const val NO_OFFSET: Byte = 0
        const val STANDING: Byte = 0
        const val INTERACT: Byte = 0
        const val ATTACK: Byte = 1
        const val INTERACT_AT: Byte = 2
    }
}
