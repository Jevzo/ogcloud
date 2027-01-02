package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.api.Mode
import io.ogwars.cloud.examples.api.Round
import io.ogwars.cloud.examples.core.friend.FriendBook
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.bukkit.Difficulty
import org.bukkit.GameMode
import org.bukkit.GameRules
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.Event
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.EquipmentSlot
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.simulate.entity.PlayerSimulation
import java.time.Duration

class LobbyTest {
    private val lobby = TestLobby()
    private val steve = lobby.joins("Steve")

    @AfterEach
    fun close() = lobby.close()

    private fun Player.wears(slot: EquipmentSlot) = inventory.getItem(slot).type

    @Test
    fun `the world stands still`() {
        val world = lobby.world
        world.getGameRuleValue(GameRules.RANDOM_TICK_SPEED) shouldBe 0
        world.getGameRuleValue(GameRules.ADVANCE_TIME) shouldBe false
        world.getGameRuleValue(GameRules.MOB_GRIEFING) shouldBe false
        world.time shouldBe 18_001
        world.difficulty shouldBe Difficulty.PEACEFUL
        world.isAutoSave shouldBe false
        world.worldBorder.size shouldBe 400.0
    }

    @Test
    fun `players arrive in adventure mode with the hotbar of the config and nothing else`() {
        steve.gameMode shouldBe GameMode.ADVENTURE
        (0..8).filter { steve.inventory.getItem(it) != null } shouldContainExactly listOf(0, 1, 4, 7, 8)
        steve.inventory.getItem(0)?.type shouldBe Material.COMPASS
    }

    @Test
    fun `the navigator brings them to a place of the config`() {
        lobby.use(steve, 0).useItemInHand() shouldBe Event.Result.DENY
        lobby.menu(steve) shouldBe mapOf(4 to "Market")
        lobby.click(steve, 4)
        steve.location.run { Triple(x, y, yaw) } shouldBe Triple(100.0, 64.0, 180f)
        lobby.menu(steve).shouldBeEmpty()
    }

    @Test
    fun `whoever falls out of the map comes back`() {
        steve.teleport(steve.location.apply { y = 51.0 })
        PlayerSimulation(steve)
            .simulatePlayerMove(steve.location.apply { y = 49.0 })
        steve.location.run { Triple(x, y, z) } shouldBe Triple(10.5, 70.0, 20.5)
    }

    @Test
    fun `somebody who builds has creative mode and free hands until they end it`() {
        lobby.parts.toggleBuilding(steve)
        steve.gameMode shouldBe GameMode.CREATIVE
        steve.inventory.isEmpty shouldBe true
        lobby.parts.toggleBuilding(steve)
        steve.gameMode shouldBe GameMode.ADVENTURE
        steve.inventory.getItem(0)?.type shouldBe Material.COMPASS
    }

    @Test
    fun `players see whom they want to, in the next lobby too`() {
        val friend = lobby.joins("Friend")
        val vip = lobby.joins("Vip", "lobby.vip")
        lobby.database
            .run {
                val book =
                    FriendBook(lobby.clock)
                book.ask(it, steve.uniqueId, friend.uniqueId)
                book.accept(it, friend.uniqueId, steve.uniqueId)
            }.join()

        fun seen() = listOf(friend, vip).map(steve::canSee)

        fun choose(slot: Int) {
            lobby.use(steve, 1)
            lobby.click(steve, slot)
        }
        seen() shouldBe listOf(true, true)
        choose(12)
        seen() shouldBe listOf(true, false)
        choose(14)
        seen() shouldBe listOf(false, true)
        choose(16)
        seen() shouldBe listOf(false, false)
        val late = lobby.joins("Late")
        steve.canSee(late) shouldBe false
        late.canSee(steve) shouldBe true

        steve.disconnect()
        val back = lobby.joins("Steve", id = steve.uniqueId)
        listOf(friend, vip, late).map(back::canSee) shouldBe listOf(false, false, false)
        lobby.use(back, 1)
        lobby.click(back, 10)
        back.canSee(late) shouldBe true
    }

    @Test
    fun `cosmetics are bought with a second click, worn, and worn again in the next lobby`() {
        lobby.use(steve, 4)
        lobby.menu(steve)[18] shouldBe "Frost | Costs 250 coins | You need 250 more"
        lobby.click(steve, 18)
        lobby.coins(steve, 300)
        lobby.use(steve, 4)
        lobby.menu(steve)[18] shouldBe "Frost | Costs 250 coins | Click to buy it"
        lobby.click(steve, 18)
        lobby.menu(steve)[18] shouldBe "Frost | Costs 250 coins | Click again to buy it"
        steve.wears(EquipmentSlot.FEET) shouldBe Material.AIR
        lobby.click(steve, 18)
        lobby.menu(steve)[18] shouldBe "Frost | You wear it | Click to take it off"
        steve.wears(EquipmentSlot.FEET) shouldBe Material.LEATHER_BOOTS
        lobby.network.coins
            .balance(steve.uniqueId)
            .join() shouldBe 50

        steve.disconnect()
        val back = lobby.joins("Steve", id = steve.uniqueId)
        back.wears(EquipmentSlot.FEET) shouldBe Material.LEATHER_BOOTS
        lobby.use(back, 4)
        lobby.click(back, 18)
        back.wears(EquipmentSlot.FEET) shouldBe Material.AIR
        lobby.menu(back)[18] shouldBe "Frost | Click to put it on"
    }

    @Test
    fun `what costs nothing is there for everybody, and a permission gives the rest`() {
        lobby.use(steve, 4)
        lobby.click(steve, 2)
        lobby.menu(steve)[19] shouldBe "Snow head | Click to put it on"
        lobby.click(steve, 19)
        steve.wears(EquipmentSlot.HEAD) shouldBe Material.SNOW_BLOCK

        val vip = lobby.joins("Vip", "lobby.cosmetics.all")
        lobby.use(vip, 4)
        lobby.click(vip, 2)
        lobby.click(vip, 18)
        vip.wears(EquipmentSlot.HEAD) shouldBe Material.GOLDEN_HELMET
        lobby.click(vip, 19)
        vip.wears(EquipmentSlot.HEAD) shouldBe Material.SNOW_BLOCK
    }

    @Test
    fun `a gadget stands in the hotbar and rests after each use`() {
        lobby.coins(steve, 100)
        lobby.use(steve, 4)
        lobby.click(steve, 4)
        repeat(2) { lobby.click(steve, 18) }
        steve.inventory.getItem(3)?.type shouldBe Material.SUGAR
        steve.getCooldown(Material.SUGAR) shouldBe 0
        lobby.use(steve, 3)
        steve.getCooldown(Material.SUGAR) shouldBe 160
    }

    @Test
    fun `the rewards come from the NPC, once`() {
        lobby.clickNpc(steve)
        lobby.menu(steve) shouldBe
            mapOf(
                12 to "Daily reward | Day 1 in a row: 100 coins | Click to take it",
                14 to "Monthly reward | 1,000 coins | Click to take it",
            )
        lobby.click(steve, 12)
        lobby.menu(steve)[12] shouldBe "Daily reward | Next: day 2, 120 coins | In 1d 0h"
        lobby.click(steve, 12)
        lobby.click(steve, 14)
        lobby.menu(steve)[14] shouldBe "Monthly reward | Next: 1,000 coins | In 7d 6h"
        lobby.network.coins
            .balance(steve.uniqueId)
            .join() shouldBe 1_100
        lobby.clock.pass(Duration.ofHours(23))
        lobby.clickNpc(steve)
        lobby.menu(steve)[12] shouldBe "Daily reward | Next: day 2, 120 coins | In 1h 0m"
    }

    @Test
    fun `another lobby is a click away`() {
        lobby.cloud.add("l-2", "lobby", 50, 7)
        lobby.cloud.add("b-1", "bedwars", 8)
        val moves = mutableListOf<String>()
        lobby.cloud.onTransfer = { _, to -> moves += to }
        lobby.use(steve, 8)
        lobby.menu(steve) shouldBe
            mapOf(
                9 to "Lobby 1 | 3 of 50 players | You are here",
                10 to "Lobby 2 | 7 of 50 players | Click to go there",
            )
        lobby.click(steve, 10)
        moves shouldContainExactly listOf("l-2")
    }

    @Test
    fun `friends and the party are managed by commands the proxy runs`() {
        val friend = lobby.joins("Friend")
        val books =
            FriendBook(lobby.clock)
        lobby.database.run { books.ask(it, friend.uniqueId, steve.uniqueId) }.join()
        lobby.use(steve, 7)
        lobby.menu(steve)[22] shouldBe "No friends here yet | Ask somebody to be one"
        lobby.click(steve, 3)
        lobby.menu(steve)[9] shouldBe "Friend | Click to accept | Shift-click to turn down"
        lobby.click(steve, 9)
        lobby.commands.single().contains("friend accept Friend") shouldBe true

        lobby.database.run { books.accept(it, steve.uniqueId, friend.uniqueId) }.join()
        lobby.ticks(10)
        lobby.menu(steve)[22] shouldBe "Nobody is waiting for your answer"
        lobby.click(steve, 1)
        lobby.menu(steve)[9] shouldBe "Friend | Online  | Click for more"
        lobby.click(steve, 9)
        lobby.click(steve, 14)
        lobby.commands.size shouldBe 1
        lobby.click(steve, 14, ClickType.SHIFT_LEFT)
        lobby.commands.last().contains("friend remove Friend") shouldBe true
        lobby.click(steve, 10)
        lobby.commands.last().contains("friend jump Friend") shouldBe true
        lobby.menu(steve).shouldBeEmpty()
    }

    @Test
    fun `switches show how they stand`() {
        lobby.use(steve, 7)
        lobby.click(steve, 7)
        lobby.menu(steve)[20] shouldBe "Friend requests | Everybody can ask you | Click to turn them off"
        lobby.click(steve, 20)
        lobby.commands.single().contains("friend toggle requests") shouldBe true
    }

    @Test
    fun `nothing leaves a menu or the hotbar below it`() {
        lobby.use(steve, 0)
        for (slot in listOf(4, 36)) {
            lobby.use(steve, 0)
            lobby.click(steve, slot, ClickType.SHIFT_LEFT)
            steve.itemOnCursor.type shouldBe Material.AIR
        }
        (0..8).filter { steve.inventory.getItem(it) != null } shouldContainExactly listOf(0, 1, 4, 7, 8)
    }

    @Test
    fun `a leaderboard hangs in the air from before the first round on`() {
        val board =
            lobby.world.entities
                .filterIsInstance<TextDisplay>()
                .single()

        fun text() = lobby.words(board.text()).lines()
        text() shouldContainExactly listOf("Bed wars", "Soon on this network")
        lobby.network.stats
            .register(Mode("bedwars", "BedWars", mapOf("wins" to "wins"), "wins"))
            .join()
        lobby.ticks(1_200)
        text() shouldContainExactly listOf("BedWars", "The best by wins", "Nobody played yet. Be the first!")
        lobby.network.stats
            .finish(Round("bedwars").count(steve.uniqueId, "wins", 1_200))
            .join()
        lobby.ticks(1_200)
        text() shouldContainExactly listOf("BedWars", "The best by wins", "1. Steve 1,200")
    }
}
