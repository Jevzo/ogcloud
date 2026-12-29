package io.ogwars.cloud.velocity

import io.ogwars.cloud.node.core.command.CommandTree
import com.velocitypowered.api.command.SimpleCommand
import java.util.concurrent.CompletableFuture

/** `/ogcloud` and `/oc` on Velocity: node-core's command tree checks each subcommand's node itself. */
internal class OgCloudCommand(
    private val tree: CommandTree,
) : SimpleCommand {
    override fun execute(invocation: SimpleCommand.Invocation) =
        tree.execute(VelocitySender(invocation.source()), invocation.arguments().toList())

    override fun suggestAsync(invocation: SimpleCommand.Invocation): CompletableFuture<List<String>> =
        CompletableFuture.completedFuture(
            tree.complete(VelocitySender(invocation.source()), words(invocation.arguments())),
        )

    companion object {
        /** The typed words; nothing typed after the command means one empty word to complete. */
        fun words(arguments: Array<String>): List<String> = if (arguments.isEmpty()) listOf("") else arguments.toList()
    }
}
