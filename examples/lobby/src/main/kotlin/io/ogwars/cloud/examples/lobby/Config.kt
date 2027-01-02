package io.ogwars.cloud.examples.lobby

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Keyed
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Registry
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.inventory.ItemStack
import java.io.File

/**
 * A part of `config.yml`. What is wrong in it ends the start with the place it stands at, rather than with a lobby that
 * lacks something.
 */
internal class Config private constructor(
    private val server: Server,
    private val section: ConfigurationSection,
) {
    private val at get() = section.currentPath.orEmpty()

    fun has(key: String) = section.contains(key)

    fun part(key: String): Config = Config(server, section.getConfigurationSection(key) ?: wrong(key, "is missing"))

    /** The parts below [key] by their names, in the order they stand in; none when it is missing. */
    fun parts(key: String): Map<String, Config> {
        val all = section.getConfigurationSection(key) ?: return emptyMap()
        return all.getKeys(false).associateWith { part("$key.$it") }
    }

    fun text(key: String): String = section.getString(key) ?: wrong(key, "is missing")

    fun number(
        key: String,
        allowed: IntRange,
        other: Int? = null,
    ): Int {
        if (other != null && !has(key)) return other
        return section.getInt(key, Int.MIN_VALUE).takeIf { it in allowed && section.isInt(key) }
            ?: wrong(key, "must be a whole number from ${allowed.first} to ${allowed.last}")
    }

    fun switch(
        key: String,
        other: Boolean,
    ): Boolean = section.getBoolean(key, other)

    fun <T : Enum<T>> one(
        key: String,
        of: Array<T>,
    ): T {
        val name = text(key).replace('-', '_')
        return of.find { it.name.equals(name, ignoreCase = true) }
            ?: wrong(key, "must be one of ${of.joinToString { it.name.lowercase() }}")
    }

    fun <T : Keyed> known(
        key: String,
        of: Registry<T>,
    ): T = NamespacedKey.fromString(text(key).lowercase())?.let(of::get) ?: wrong(key, "is nothing Minecraft knows")

    /** A place in [world]: `x`, `y`, `z` and, where one looks somewhere, `yaw` and `pitch`. */
    fun place(
        key: String,
        world: World,
    ): Location {
        val place = part(key)
        return Location(
            world,
            place.decimal("x"),
            place.decimal("y"),
            place.decimal("z"),
            place.section.getDouble("yaw").toFloat(),
            place.section.getDouble("pitch").toFloat(),
        )
    }

    /**
     * An item: `item` as in Minecraft's `/give`, components and all, with `name` and `lore` in MiniMessage and `amount`.
     */
    fun item(): ItemStack {
        val item =
            try {
                val given = text("item")
                Material.matchMaterial(given)?.let(::ItemStack) ?: server.itemFactory.createItemStack(given)
            } catch (e: IllegalArgumentException) {
                wrong("item", "is no item: ${e.message}")
            }
        item.amount = number("amount", 1..item.maxStackSize, 1)
        if (has("name")) item.editMeta { it.displayName(mini(text("name"))) }
        if (has("lore")) item.lore(section.getStringList("lore").map(::mini))
        if (has("glint")) item.editMeta { it.setEnchantmentGlintOverride(switch("glint", false)) }
        return item
    }

    private fun decimal(key: String): Double {
        if (!section.isDouble(key) && !section.isInt(key)) wrong(key, "must be a number")
        return section.getDouble(key)
    }

    fun wrong(
        key: String,
        why: String,
    ): Nothing =
        throw IllegalArgumentException(
            "config.yml: ${listOf(at, key).filter(String::isNotEmpty).joinToString(".")} $why",
        )

    companion object {
        private val MINI = MiniMessage.miniMessage()

        /** Minecraft writes lore in italics unless told otherwise. */
        fun mini(text: String): Component =
            MINI.deserialize(text).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)

        fun read(
            server: Server,
            file: File,
        ): Config = Config(server, YamlConfiguration().apply { load(file) })
    }
}
