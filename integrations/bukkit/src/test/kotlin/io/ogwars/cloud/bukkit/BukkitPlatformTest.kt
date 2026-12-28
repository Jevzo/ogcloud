package io.ogwars.cloud.bukkit

import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bukkit.Server
import org.bukkit.World
import org.junit.jupiter.api.Test

class BukkitPlatformTest {
    private val smp = world(autoSave = true)
    private val lobby = world(autoSave = false)
    private val server = mockk<Server>(relaxed = true) { every { worlds } returns listOf(smp, lobby) }
    private val platform = BukkitPlatform(server, "s-1", mockk(), mockk(), mockk(), mockk(), InlineLine(), mockk())

    @Test
    fun `writing the worlds out leaves out those whose saving somebody turned off`() {
        platform.writeWorlds()

        verify(exactly = 1) {
            server.savePlayers()
            smp.save()
        }
        verify(exactly = 0) { lobby.save() }
    }

    @Test
    fun `a world's own saving is turned off and on`() {
        val worlds = platform.worlds()

        worlds.map { it.autoSave } shouldBe listOf(true, false)
        worlds.first().autoSave = false
        verify { smp.isAutoSave = false }
    }

    private fun world(autoSave: Boolean) = mockk<World>(relaxed = true) { every { isAutoSave } returns autoSave }
}
