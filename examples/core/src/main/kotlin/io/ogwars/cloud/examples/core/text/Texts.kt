package io.ogwars.cloud.examples.core.text

import io.ogwars.cloud.examples.core.data.Settings
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import java.nio.file.Path

/** What players read, from a plugin's `messages.properties`, in MiniMessage. */
class Texts private constructor(
    private val lines: Settings,
) {
    private val mini = MiniMessage.miniMessage()
    private val prefix = mini.deserialize(lines.text("prefix"))

    val keys: Set<String> get() = lines.keys

    /**
     * The text under [key]. Each of [values] stands for `<name>` in it: a component as it is, anything else as plain text,
     * so nothing a player writes turns into a colour or a click.
     */
    fun of(
        key: String,
        vararg values: Pair<String, Any>,
    ): Component = render(lines.text(key), values)

    /** As [of], behind the prefix, for the chat. */
    fun line(
        key: String,
        vararg values: Pair<String, Any>,
    ): Component = prefix.append(of(key, *values))

    /** The lines of a text that has several, such as a menu item's. */
    fun lines(
        key: String,
        vararg values: Pair<String, Any>,
    ): List<Component> =
        lines
            .text(key)
            .lines()
            .filter(String::isNotEmpty)
            .map { render(it, values) }

    /** A text that runs [command] for whoever clicks it. */
    fun button(
        key: String,
        command: String,
    ): Component = of(key).clickEvent(ClickEvent.runCommand(command)).hoverEvent(Component.text(command))

    private fun render(
        text: String,
        values: Array<out Pair<String, Any>>,
    ): Component =
        mini.deserialize(
            text,
            TagResolver.resolver(
                values.map { (name, value) ->
                    when (value) {
                        is Component -> Placeholder.component(name, value)
                        else -> Placeholder.unparsed(name, value.toString())
                    }
                },
            ),
        )

    companion object {
        fun read(
            folder: Path,
            jar: Class<*>,
        ): Texts = Texts(Settings.read(folder.resolve("messages.properties"), jar))
    }
}
