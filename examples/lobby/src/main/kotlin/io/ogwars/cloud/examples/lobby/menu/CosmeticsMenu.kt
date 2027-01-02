package io.ogwars.cloud.examples.lobby.menu

import io.ogwars.cloud.examples.lobby.Lobby
import io.ogwars.cloud.examples.lobby.cosmetic.Catalog
import io.ogwars.cloud.examples.lobby.cosmetic.Cosmetic
import io.ogwars.cloud.examples.lobby.cosmetic.Dresser
import io.ogwars.cloud.examples.lobby.cosmetic.Kind
import io.ogwars.cloud.examples.lobby.grouped
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/** Cosmetics by kind, to put on or to buy for coins. Buying takes a second click. */
internal class CosmeticsMenu(
    private val lobby: Lobby,
    private val catalog: Catalog,
    private val dresser: Dresser,
) {
    fun open(
        player: Player,
        kind: Kind = catalog.kinds.first(),
    ): Unit = lobby.then(player, lobby.network.coins.balance(player.uniqueId)) { show(player, kind, it, null) }

    private fun show(
        player: Player,
        kind: Kind,
        coins: Long,
        asked: Cosmetic?,
    ) {
        val cosmetics = catalog[kind].take(MOST)
        val menu = Menu(lobby, lobby.texts.of("cosmetics"), (cosmetics.size + ROW - 1) / ROW + 3)
        catalog.kinds.forEachIndexed { index, other ->
            val item = lobby.item(other.icon, "cosmetics.${other.key}").glint(other == kind)
            menu.put(index * 2, item) { show(player, other, coins, null) }
        }
        cosmetics.forEachIndexed { index, cosmetic ->
            menu.put(ROW * 2 + index, item(player, cosmetic, coins, cosmetic === asked)) {
                click(player, cosmetic, coins, asked)
            }
        }
        menu.put(
            menu.inventory.size - 1,
            lobby.item(Material.SUNFLOWER, "cosmetics.coins", "coins" to coins.grouped()),
        )
        menu.openFor(player)
    }

    private fun click(
        player: Player,
        cosmetic: Cosmetic,
        coins: Long,
        asked: Cosmetic?,
    ) {
        val kind = cosmetic.kind
        when {
            dresser.worn(player, kind) === cosmetic -> {
                dresser.wear(player, kind, null)
                show(player, kind, coins, null)
            }

            dresser.owns(player, cosmetic) -> {
                dresser.wear(player, kind, cosmetic)
                show(player, kind, coins, null)
            }

            coins < cosmetic.price -> {
                player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 1f, 1f)
            }

            cosmetic !== asked -> {
                show(player, kind, coins, cosmetic)
            }

            else -> {
                dresser.buy(player, cosmetic) { bought ->
                    if (bought) player.playSound(player.location, Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f)
                    open(player, kind)
                }
            }
        }
    }

    private fun item(
        player: Player,
        cosmetic: Cosmetic,
        coins: Long,
        asked: Boolean,
    ): ItemStack {
        val worn = dresser.worn(player, cosmetic.kind) === cosmetic
        val state =
            when {
                worn -> "cosmetics.worn"
                dresser.owns(player, cosmetic) -> "cosmetics.owned"
                coins < cosmetic.price -> "cosmetics.too-dear"
                asked -> "cosmetics.sure"
                else -> "cosmetics.buy"
            }
        val words =
            lobby.texts.lines(
                state,
                "price" to cosmetic.price.grouped(),
                "missing" to (cosmetic.price - coins).grouped(),
            )
        return cosmetic.item.apply { lore(lore().orEmpty() + words.map { it.upright() }) }.glint(worn)
    }

    private companion object {
        const val MOST = 3 * ROW
    }
}
