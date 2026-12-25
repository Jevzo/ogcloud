package io.ogwars.cloud.vanilla

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component

/**
 * `/ogcloud` and `/oc` on a Fabric or NeoForge backend, as on Paper: node-core's tree behind one greedy argument.
 * Loaders register commands before the server runs, so the [node] is looked up on every use.
 */
object VanillaCommand {
    private const val NAME = "ogcloud"
    private const val ALIAS = "oc"
    private const val ARGUMENTS = "arguments"
    private val notRunning = Component.literal("OgCloud is not running on this server.")

    fun register(
        dispatcher: CommandDispatcher<CommandSourceStack>,
        node: () -> VanillaNode?,
    ) {
        val root =
            dispatcher.register(
                Commands
                    .literal(NAME)
                    .executes { run(it, "", node) }
                    .then(
                        Commands
                            .argument(ARGUMENTS, StringArgumentType.greedyString())
                            .suggests { context, builder ->
                                val typed = builder.remaining
                                val words = if (typed.isEmpty()) listOf("") else typed.split(' ')
                                val start = builder.createOffset(builder.start + typed.lastIndexOf(' ') + 1)
                                node()?.complete(context.source, words)?.forEach(start::suggest)
                                start.buildFuture()
                            }.executes { run(it, StringArgumentType.getString(it, ARGUMENTS), node) },
                    ),
            )
        // Brigadier follows a redirect only when more words come.
        dispatcher.register(Commands.literal(ALIAS).executes { run(it, "", node) }.redirect(root))
    }

    private fun run(
        context: CommandContext<CommandSourceStack>,
        arguments: String,
        node: () -> VanillaNode?,
    ): Int {
        val running = node()
        if (running == null) {
            context.source.sendFailure(notRunning)
        } else {
            running.command(context.source, if (arguments.isBlank()) emptyList() else arguments.trim().split(' '))
        }
        return 1
    }
}
