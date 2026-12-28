package io.ogwars.cloud.bukkit

import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toLegacy
import org.bukkit.Location
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import java.util.concurrent.CompletableFuture

/** Runs everything at once on the test thread, with legacy text as 1.8 has it. */
class InlineLine : BukkitLine {
    /** What [watchPlayers] would run again and again. */
    var watch: (Player) -> Unit = {}
        private set

    override fun watchPlayers(task: (Player) -> Unit) {
        watch = task
    }

    override fun global(task: Runnable) = task.run()

    override fun player(
        player: Player,
        task: Runnable,
    ) = task.run()

    override fun teleport(
        player: Player,
        to: Location,
    ): CompletableFuture<Boolean> = CompletableFuture.completedFuture(player.teleport(to))

    /** The players nobody bumps into. */
    val concealed = mutableSetOf<Player>()

    @Suppress("DEPRECATION")
    override fun draw(
        viewer: Player,
        player: Player,
        seen: Boolean,
    ) = if (seen) viewer.showPlayer(player) else viewer.hidePlayer(player)

    override fun conceal(
        player: Player,
        hidden: Boolean,
    ) {
        if (hidden) concealed += player else concealed -= player
    }

    @Suppress("DEPRECATION") // The 1.8 API the shared code targets takes only strings.
    override fun send(
        to: CommandSender,
        text: RichText,
    ) = to.sendMessage(text.toLegacy())
}
