package io.ogwars.cloud.examples.lobby.reward

import io.ogwars.cloud.examples.lobby.Config
import io.ogwars.cloud.examples.lobby.Lobby
import io.ogwars.cloud.examples.lobby.grouped
import io.ogwars.cloud.examples.lobby.menu.Menu
import io.ogwars.cloud.examples.lobby.menu.ROW
import io.ogwars.cloud.examples.lobby.menu.item
import io.ogwars.cloud.examples.lobby.short
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Player
import java.time.Duration

/** The rewards, which an NPC of OgCloud's SDK hands out. */
internal class RewardMenu(
    private val lobby: Lobby,
    config: Config,
) {
    private val rules =
        RewardRules(
            daily = config.part("daily").coins("coins"),
            more = config.part("daily").coins("more-each-day"),
            longest = config.part("daily").number("days", 1..LONGEST_STREAK),
            monthly = config.part("monthly").coins("coins"),
            vip = config.number("vip-factor", 1..MOST_FACTOR, 1),
        )
    private val rewards = Rewards(lobby.clock, rules)

    /** Puts up the NPC that leads here. */
    fun standUp(
        config: Config,
        world: World,
    ) {
        val at = config.place("at", world)
        lobby.ogcloud.npcs
            .create(NPC)
            .location(world.name, at.x, at.y, at.z, at.yaw, at.pitch)
            .title(config.text("title"))
            .subtitle(config.text("subtitle"))
            .apply { if (config.has("skin")) config.part("skin").run { skin(text("texture"), text("signature")) } }
            .lookAtPlayers(true)
            .onClick { click -> lobby.onServer { lobby.server.getPlayer(click.player)?.let(::open) } }
            .spawn()
    }

    fun open(player: Player): Unit =
        lobby.then(player, lobby.database.run { rewards.offers(it, player.uniqueId, isVip(player)) }) { offers ->
            val menu = Menu(lobby, lobby.texts.of("rewards"), ROWS)
            offers.forEach { offer ->
                val slot = if (offer.reward == Reward.DAILY) ROW + 3 else ROW + 5
                menu.put(slot, item(offer)) { if (offer.ready == null) take(player, offer.reward) }
            }
            menu.openFor(player)
        }

    private fun take(
        player: Player,
        reward: Reward,
    ): Unit =
        lobby.then(player, lobby.database.run { rewards.take(it, player.uniqueId, reward, isVip(player)) }) { taken ->
            if (taken != null) {
                lobby.tell(player, "rewards.taken", "coins" to taken.coins.grouped())
                player.playSound(player.location, Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f)
            }
            open(player)
        }

    private fun item(offer: Offer) =
        lobby.item(
            when {
                offer.ready != null -> Material.MINECART
                offer.reward == Reward.DAILY -> Material.CHEST_MINECART
                else -> Material.ENDER_CHEST
            },
            "rewards.${offer.reward.name.lowercase()}.${if (offer.ready == null) "ready" else "taken"}",
            "coins" to offer.coins.grouped(),
            "day" to offer.day,
            "left" to (offer.ready?.let { Duration.between(lobby.clock.instant(), it).plusSeconds(59).long() } ?: ""),
        )

    /** As in 12d 3h from a day on. */
    private fun Duration.long() = if (toDays() > 0) "${toDays()}d ${toHoursPart()}h" else short()

    private fun isVip(player: Player) = player.hasPermission("lobby.rewards.vip")

    private fun Config.coins(key: String) = number(key, 0..MOST_COINS).toLong()

    private companion object {
        const val NPC = "lobby-rewards"
        const val ROWS = 3
        const val LONGEST_STREAK = 365
        const val MOST_FACTOR = 100
        const val MOST_COINS = 1_000_000
    }
}
