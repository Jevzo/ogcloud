package io.ogwars.cloud.velocity

import io.ogwars.cloud.node.core.command.ReportCommand
import com.velocitypowered.api.command.SimpleCommand
import java.util.concurrent.CompletableFuture

/** `/report`, for every player while the owner configured reasons; until then the servers' plugins may have it (D-0363). */
internal class ReportSlashCommand(
    private val reports: ReportCommand,
) : SimpleCommand {
    // Velocity passes a command on to the player's server when they may not run it here.
    override fun hasPermission(invocation: SimpleCommand.Invocation): Boolean = reports.isOffered

    override fun execute(invocation: SimpleCommand.Invocation) =
        reports.execute(VelocitySender(invocation.source()), invocation.arguments().toList())

    override fun suggestAsync(invocation: SimpleCommand.Invocation): CompletableFuture<List<String>> =
        CompletableFuture.completedFuture(
            reports.complete(VelocitySender(invocation.source()), OgCloudCommand.words(invocation.arguments())),
        )
}
