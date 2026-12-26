package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.PodEnv
import io.ogwars.cloud.contracts.events.v1.NodeType
import io.ogwars.cloud.node.client.NodeSettings
import io.ogwars.cloud.node.core.forwarding.ForwardingTokens
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import java.nio.file.Path
import java.time.Clock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/** What every OgCloud plugin builds when it enables, from the environment the controller gave the pod. */
class NodePod(
    nodeType: NodeType,
    integrationVersion: String,
    val environment: Map<String, String> = System.getenv(),
) : AutoCloseable {
    val identity = NodeIdentity.fromEnvironment(environment)
    val messages = Messages.load()
    val texts = StoredTexts()
    val scheduler: ScheduledExecutorService = daemonScheduler("ogcloud")
    val connection =
        GatewayConnection(NodeSettings.fromEnvironment(environment, nodeType, integrationVersion), scheduler)

    /** The tokens a backend takes forwarded logins with (D-0065). */
    fun forwardingTokens(): ForwardingTokens {
        val file =
            environment[PodEnv.FORWARDING_TOKENS_FILE]
                ?: throw IllegalStateException("${PodEnv.FORWARDING_TOKENS_FILE} is not set")
        return ForwardingTokens(Path.of(file), Clock.systemUTC())
    }

    override fun close() {
        connection.close()
        scheduler.shutdown()
    }
}

/** One thread that keeps no server from ending. */
internal fun daemonScheduler(name: String): ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor { Thread(it, name).apply { isDaemon = true } }
