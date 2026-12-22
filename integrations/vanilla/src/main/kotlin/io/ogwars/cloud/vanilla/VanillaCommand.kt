package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.command.CommandSender
import io.ogwars.cloud.node.core.command.CommandTree
import io.ogwars.cloud.text.RichText
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import java.util.UUID

/** `/ogcloud` and `/oc` on a Fabric or NeoForge backend, as on Paper: node-core's tree behind one greedy argument. */
class VanillaCommand(
    private val tree: CommandTree,
    private val hasPermission: (UUID, String) -> Boolean,
) {
    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        val root =
            dispatcher.register(
                Commands
                    .literal(NAME)
                    .executes { run(it, "") }
                    .then(
                        Commands
                            .argument(ARGUMENTS, StringArgumentType.greedyString())
                            .suggests { context, builder ->
                                val typed = builder.remaining
                                val words = if (typed.isEmpty()) listOf("") else typed.split(' ')
                                val start = builder.createOffset(builder.start + typed.lastIndexOf(' ') + 1)
                                tree.complete(Sender(context.source), words).forEach(start::suggest)
                                start.buildFuture()
                            }.executes { run(it, StringArgumentType.getString(it, ARGUMENTS)) },
                    ),
            )
        dispatcher.register(Commands.literal(ALIAS).redirect(root))
    }

    private fun run(
        context: CommandContext<CommandSourceStack>,
        arguments: String,
    ): Int {
        tree.execute(Sender(context.source), if (arguments.isBlank()) emptyList() else arguments.trim().split(' '))
        return 1
    }

    private inner class Sender(
        private val source: CommandSourceStack,
    ) : CommandSender {
        override val player: UUID? = source.player?.uuid

        // The console holds every node.
        override fun hasPermission(node: String) = player?.let { hasPermission(it, node) } ?: true

        override fun reply(text: RichText) = source.sendSystemMessage(text.toMinecraft())
    }

    private companion object {
        const val NAME = "ogcloud"
        const val ALIAS = "oc"
        const val ARGUMENTS = "arguments"
    }
}
