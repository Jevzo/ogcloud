package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.SaveHold
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class WorldHoldTest {
    @TempDir
    lateinit var data: Path
    private val overworld = FakeWorld(true)
    private val lobby = FakeWorld(false)
    private val platform = FakeServerPlatform().apply { loadedWorlds += listOf(overworld, lobby) }
    private var now = Duration.ofDays(1).toNanos()
    private val hold by lazy { WorldHold(data, platform) { now } }
    private val answer get() = data.resolve(SaveHold.ANSWER_FILE)

    private fun ask(request: String) = request().createParentDirectories().writeText("$request\n")

    private fun request() = data.resolve(SaveHold.REQUEST_FILE)

    private fun wait(seconds: Int) {
        now += Duration.ofSeconds(seconds.toLong()).toNanos()
        hold.check()
    }

    /** The server's thread takes the request up, and the writes under way end. */
    private fun held(request: String) {
        ask(request)
        hold.check()
        platform.tick()
        wait(SaveHold.SETTLE_SECONDS)
    }

    @Test
    fun `worlds stop saving until they were read, and those that never saved stay that way`() {
        hold.check()
        ask("first")
        hold.check()
        overworld.autoSave shouldBe true

        platform.tick()
        overworld.autoSave shouldBe false
        wait(SaveHold.SETTLE_SECONDS - 1)
        answer.exists() shouldBe false
        wait(1)
        answer.readText() shouldBe "first"
        platform.worldsWritten shouldBe 0

        request().deleteExisting()
        hold.check()
        overworld.autoSave shouldBe true
        lobby.autoSave shouldBe false
    }

    @Test
    fun `a request may ask for the worlds to be written first, and failing at that does not lose the hold`() {
        held("first ${SaveHold.WRITE_FIRST}")
        platform.worldsWritten shouldBe 1
        answer.readText() shouldBe "first"

        platform.writing = { error("disk full") }
        held("second ${SaveHold.WRITE_FIRST}")
        answer.readText() shouldBe "second"
        overworld.autoSave shouldBe false
    }

    @Test
    fun `an agent that died does not keep the server from saving`() {
        held("first")
        wait(SaveHold.LIMIT_SECONDS)
        overworld.autoSave shouldBe true
        wait(SaveHold.SETTLE_SECONDS)
        platform.tick()
        overworld.autoSave shouldBe true

        // The next one asks again.
        held("second")
        overworld.autoSave shouldBe false
        answer.readText() shouldBe "second"
    }

    @Test
    fun `a request that is gone before the server took it up holds nothing`() {
        ask("first")
        hold.check()
        request().deleteExisting()
        hold.check()
        platform.tick()
        overworld.autoSave shouldBe true
    }

    @Test
    fun `a server that stops saves its worlds, whatever is asked`() {
        held("first")
        hold.close()
        overworld.autoSave shouldBe true

        ask("second")
        hold.check()
        platform.tick()
        overworld.autoSave shouldBe true
    }

    @Test
    fun `a server that stops while it takes a request up saves its worlds`() {
        ask("first")
        hold.check()
        hold.close()
        platform.tick()
        overworld.autoSave shouldBe true
    }

    @Test
    fun `a request nobody can read any more ends the hold`() {
        held("first")
        request().writeBytes(byteArrayOf(-1, -2))
        hold.check()
        overworld.autoSave shouldBe true
    }

    @Test
    fun `a world that is unloaded meanwhile saves, and the others do not`() {
        val arena = FakeWorld(true).also { platform.loadedWorlds += it }
        hold.unloading(arena)
        held("first")

        hold.unloading(arena)
        hold.unloading(lobby)

        listOf(arena, overworld, lobby).map(FakeWorld::autoSave) shouldBe listOf(true, false, false)
        arena.autoSave = false
        hold.close()
        arena.autoSave shouldBe false
    }

    @Test
    fun `an empty request asks for nothing`() {
        ask("")
        hold.check()
        platform.serverTasks.size shouldBe 0
        answer.exists() shouldBe false
    }
}
