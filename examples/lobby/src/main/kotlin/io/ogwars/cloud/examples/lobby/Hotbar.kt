package io.ogwars.cloud.examples.lobby

import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin

/** What the items in a player's hands open. Each has its part of the config, and one that is missing there is left out. */
internal enum class Button {
    NAVIGATOR,
    PLAYERS,
    COSMETICS,
    SOCIAL,
    LOBBIES,
    GADGET,
}

internal class Hotbar(
    plugin: Plugin,
    config: Config,
) {
    private val key = NamespacedKey(plugin, "button")
    private val gadgetSlot = if (config.has("gadget")) config.part("gadget").slot() else null
    private val items =
        (Button.entries - Button.GADGET)
            .filter { config.has(it.key) }
            .map { config.part(it.key).run { slot() to marked(item(), it) } }

    fun give(player: Player) = items.forEach { (slot, item) -> player.inventory.setItem(slot, item.clone()) }

    /** Puts a gadget beside the other items, or takes it away. */
    fun gadget(
        player: Player,
        item: ItemStack?,
    ) {
        if (gadgetSlot != null) player.inventory.setItem(gadgetSlot, item?.let { marked(it, Button.GADGET) })
    }

    fun button(item: ItemStack?): Button? {
        val name = item?.persistentDataContainer?.get(key, PersistentDataType.STRING) ?: return null
        return Button.entries.find { it.name == name }
    }

    private fun marked(
        item: ItemStack,
        button: Button,
    ) = item.apply { editPersistentDataContainer { it.set(key, PersistentDataType.STRING, button.name) } }

    private fun Config.slot() = number("slot", 0 until SLOTS)

    private val Button.key get() = name.lowercase()

    private companion object {
        const val SLOTS = 9
    }
}
