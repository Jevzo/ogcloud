package io.ogwars.cloud.examples.lobby.menu

import io.ogwars.cloud.examples.lobby.Lobby
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack

internal const val ROW = 9

/** Whether a click on a menu meant it: an action that is hard to undo wants Shift held down. */
internal data class Click(
    val player: Player,
    val sure: Boolean,
)

/** A chest full of buttons. Nobody takes anything out of it, see [Menus]. */
internal class Menu(
    lobby: Lobby,
    title: Component,
    rows: Int,
) : InventoryHolder {
    private val inventory = lobby.server.createInventory(this, rows * ROW, title)
    private val buttons = mutableMapOf<Int, (Click) -> Unit>()

    override fun getInventory(): Inventory = inventory

    fun put(
        slot: Int,
        item: ItemStack,
        onClick: ((Click) -> Unit)? = null,
    ) {
        inventory.setItem(slot, item)
        if (onClick == null) buttons -= slot else buttons[slot] = onClick
    }

    fun click(
        slot: Int,
        click: Click,
    ) {
        buttons[slot]?.invoke(click)
    }

    fun openFor(player: Player) {
        player.openInventory(inventory)
    }

    /** Whether [player] still looks at it. */
    fun isOpenFor(player: Player) = player.openInventory.topInventory.holder === this
}

internal class Menus : Listener {
    // `Protection` refuses every click in an inventory, these included, so this does not ask whether one was refused.
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onClick(event: InventoryClickEvent) {
        val menu = event.view.topInventory.holder as? Menu ?: return
        event.isCancelled = true
        if (event.clickedInventory !== menu.inventory) return
        menu.click(event.slot, Click(event.whoClicked as Player, event.isShiftClick))
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is Menu) event.isCancelled = true
    }
}

/** An item named by the first line of the text under [key], with the others below it. */
internal fun Lobby.item(
    item: ItemStack,
    key: String,
    vararg values: Pair<String, Any>,
): ItemStack {
    val lines = texts.lines(key, *values).map(Component::upright)
    item.editMeta { it.displayName(lines.first()) }
    item.lore(lines.drop(1))
    return item
}

internal fun Lobby.item(
    material: Material,
    key: String,
    vararg values: Pair<String, Any>,
): ItemStack = item(ItemStack(material), key, *values)

/** Minecraft writes what stands on items in italics unless told otherwise. */
internal fun Component.upright(): Component = decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)

internal fun ItemStack.glint(on: Boolean): ItemStack = apply { editMeta { it.setEnchantmentGlintOverride(on) } }
