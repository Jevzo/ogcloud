package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.lobby.cosmetic.Catalog
import io.ogwars.cloud.examples.lobby.cosmetic.Dresser
import io.ogwars.cloud.examples.lobby.look.Boards
import io.ogwars.cloud.examples.lobby.look.Crowd
import io.ogwars.cloud.examples.lobby.look.Shown
import io.ogwars.cloud.examples.lobby.look.Sidebar
import io.ogwars.cloud.examples.lobby.look.Snow
import io.ogwars.cloud.examples.lobby.menu.CosmeticsMenu
import io.ogwars.cloud.examples.lobby.menu.CrowdMenu
import io.ogwars.cloud.examples.lobby.menu.LobbyMenu
import io.ogwars.cloud.examples.lobby.menu.Navigator
import io.ogwars.cloud.examples.lobby.menu.SocialMenu
import io.ogwars.cloud.examples.lobby.reward.RewardMenu
import io.ogwars.cloud.examples.lobby.world.Arrival
import io.ogwars.cloud.examples.lobby.world.Builders
import org.bukkit.GameMode
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.util.UUID
import java.util.random.RandomGenerator

/** Every part of the lobby, and what each has to do when a player comes, goes or presses a button. */
internal class LobbyParts(
    private val lobby: Lobby,
    private val builders: Builders,
    config: Config,
    world: World,
) {
    val arrival = Arrival(config.part("world"), world)
    private val hotbar = Hotbar(lobby.plugin, config.part("hotbar"))
    private val navigator = Navigator(lobby, config.part("navigator"), world)
    private val catalog = Catalog(config.part("cosmetics"))
    private val dresser = Dresser(lobby, catalog, hotbar, RandomGenerator.getDefault())
    private val crowd = Crowd(lobby)
    private val snow = Snow(config.part("snow"))
    private val sidebar = Sidebar(lobby)
    private val boards = Boards(lobby, config.parts("boards"), world)
    private val rewards = RewardMenu(lobby, config.part("rewards"))
    private val lobbies = LobbyMenu(lobby)
    private val crowdMenu = CrowdMenu(lobby)
    private val cosmetics = CosmeticsMenu(lobby, catalog, dresser)
    private val social = SocialMenu(lobby)
    private val book = LobbyBook()
    private val choices = mutableMapOf<UUID, Choices>()

    init {
        if (config.part("rewards").has("npc")) rewards.standUp(config.part("rewards").part("npc"), world)
        lobby.repeat(Dresser.STEP.toLong()) { dresser.move() }
        lobby.repeat(FLAKES) { snow.fall(lobby.server.onlinePlayers.filter { choices[it.uniqueId]?.snow == true }) }
        lobby.repeat(SIDEBAR) { sidebar.refresh() }
        lobby.repeat(CIRCLES) { crowd.refresh() }
        lobby.repeat(BOARDS) { boards.refresh() }
        lobby.repeat(CIRCLES) { lobby.names.cleanUp() }
        boards.refresh()
    }

    fun arrived(player: Player) {
        equip(player)
        crowd.arrived(player)
        dresser.arrived(player)
        lobby.quietly(player, lobby.database.run { book.choices(it, player.uniqueId) }) {
            choices[player.uniqueId] = it
            snow.set(player, it.snow)
            if (it.shown != Shown.EVERYBODY) crowd.choose(player, it.shown)
        }
        // So that the sidebar does not take its seconds to come up.
        sidebar.refresh()
    }

    fun left(player: Player) {
        val id = player.uniqueId
        choices -= id
        builders.left(id)
        crowd.left(id)
        dresser.left(id)
        sidebar.left(id)
    }

    fun press(
        player: Player,
        button: Button,
    ) {
        when (button) {
            Button.NAVIGATOR -> navigator.open(player)
            Button.PLAYERS -> crowdMenu.open(player, crowd.of(player)) { look(player, it) }
            Button.COSMETICS -> cosmetics.open(player)
            Button.SOCIAL -> social.open(player)
            Button.LOBBIES -> lobbies.open(player)
            Button.GADGET -> dresser.useGadget(player)
        }
    }

    fun button(item: ItemStack?): Button? = hotbar.button(item)

    fun toggleSnow(player: Player) {
        val now = of(player).run { copy(snow = !snow) }
        choose(player, now)
        snow.set(player, now.snow)
        lobby.tell(player, if (now.snow) "snow.on" else "snow.off")
    }

    fun toggleBuilding(player: Player) {
        val builds = builders.toggle(player.uniqueId)
        if (builds) {
            dresser.undress(player.uniqueId)
            player.inventory.clear()
            player.gameMode = GameMode.CREATIVE
        } else {
            equip(player)
            dresser.dress(player)
        }
        lobby.tell(player, if (builds) "build.on" else "build.off")
    }

    private fun equip(player: Player) {
        arrival.ready(player)
        hotbar.give(player)
    }

    private fun look(
        player: Player,
        shown: Shown,
    ) {
        choose(player, of(player).copy(shown = shown))
        crowd.choose(player, shown)
    }

    private fun of(player: Player) = choices[player.uniqueId] ?: Choices()

    private fun choose(
        player: Player,
        now: Choices,
    ) {
        choices[player.uniqueId] = now
        lobby.then(player, lobby.database.run { book.choose(it, player.uniqueId, now) }) {}
    }

    private companion object {
        const val FLAKES = 4L
        const val SIDEBAR = 5 * Lobby.SECOND
        const val CIRCLES = 10 * Lobby.SECOND
        const val BOARDS = 60 * Lobby.SECOND
    }
}
