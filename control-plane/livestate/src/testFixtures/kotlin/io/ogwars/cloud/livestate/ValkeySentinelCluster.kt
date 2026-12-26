package io.ogwars.cloud.livestate

import io.ogwars.cloud.service.TestTls
import io.lettuce.core.resource.ClientResources
import io.lettuce.core.resource.DnsResolvers
import io.lettuce.core.resource.MappingSocketAddressResolver
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.MountableFile
import java.time.Duration
import io.lettuce.core.internal.HostAndPort as LettuceHostAndPort

/** A primary, its replica and a Sentinel, set up like the chart's: TLS only, the default user off (D-0041, D-0048). */
class ValkeySentinelCluster : AutoCloseable {
    private val network = Network.newNetwork()
    private val primary = server(PRIMARY).apply { start() }
    private val replica = server(REPLICA, "--replicaof", PRIMARY, "$VALKEY_PORT").apply { start() }
    private val sentinel = sentinel().apply { start() }

    val properties =
        ValkeyProperties(
            sentinel =
                ValkeyProperties.Sentinel(
                    MASTER,
                    listOf("${sentinel.host}:${sentinel.getMappedPort(SENTINEL_PORT)}"),
                ),
            username = USER,
            password = PASSWORD,
            tls = ValkeyTls(TestTls.certificate.toString()),
            timeout = Duration.ofSeconds(2),
        )

    /** Clients see the servers under the names Sentinel gives them; this maps those to the ports Docker exposes. */
    val resources: ClientResources = resources(PRIMARY to primary, REPLICA to replica)

    /** The primary's machine loses its power: its connections stay open and nothing answers on them any more. */
    fun silencePrimary() {
        primary.dockerClient.pauseContainerCmd(primary.containerId).exec()
    }

    /** Clients hear nothing from the Sentinel any more, as while they are cut off from it; it still answers them. */
    fun silenceAnnouncements() {
        val cli = "valkey-cli --tls --insecure -p $SENTINEL_PORT --user $ADMIN --pass $PASSWORD".split(' ')
        val result = sentinel.execInContainer(*cli.toTypedArray(), "ACL", "SETUSER", USER, "resetchannels")
        check(result.stdout.trim() == "OK") { result }
    }

    override fun close() {
        resources.shutdown()
        listOf(sentinel, replica, primary, network).forEach(AutoCloseable::close)
    }

    private fun resources(vararg servers: Pair<String, GenericContainer<*>>): ClientResources {
        val exposed =
            servers.associate { (alias, server) ->
                alias to LettuceHostAndPort.of(server.host, server.getMappedPort(VALKEY_PORT))
            }
        return ValkeyConnections
            .resources(properties.toSettings())
            .socketAddressResolver(
                MappingSocketAddressResolver.create(DnsResolvers.UNRESOLVED) { exposed[it.hostText] ?: it },
            ).build()
    }

    private fun server(
        alias: String,
        vararg arguments: String,
    ): GenericContainer<*> =
        tlsContainer()
            .withNetworkAliases(alias)
            .withExposedPorts(VALKEY_PORT)
            .withCommand(
                "valkey-server",
                *TLS_ARGS,
                "--tls-port",
                "$VALKEY_PORT",
                "--notify-keyspace-events",
                "Egx",
                "--user",
                "default",
                "off",
                "--user",
                USER,
                "on",
                ">$PASSWORD",
                "~*",
                "&*",
                "+@all",
                "--masteruser",
                USER,
                "--masterauth",
                PASSWORD,
                "--replica-announce-ip",
                alias,
                "--repl-diskless-sync-delay",
                "0",
                *arguments,
            )

    private fun sentinel(): GenericContainer<*> =
        tlsContainer()
            .withExposedPorts(SENTINEL_PORT)
            .withCommand(
                "sh",
                "-c",
                "printf '${SENTINEL_CONFIG.joinToString("") { "$it\\n" }}' > /tmp/sentinel.conf && " +
                    "valkey-server /tmp/sentinel.conf --sentinel ${TLS_ARGS.joinToString(" ")} " +
                    "--tls-port $SENTINEL_PORT",
            ).waitingFor(Wait.forLogMessage(".*\\+slave .*", 1))

    private fun tlsContainer(): GenericContainer<*> =
        GenericContainer(VALKEY_IMAGE)
            .withNetwork(network)
            .withCopyToContainer(MountableFile.forHostPath(TestTls.certificate, READABLE), "/tls/tls.crt")
            .withCopyToContainer(MountableFile.forHostPath(TestTls.privateKey, READABLE), "/tls/tls.key")

    private companion object {
        const val PRIMARY = "primary.${TestTls.DOMAIN}"
        const val REPLICA = "replica.${TestTls.DOMAIN}"
        const val MASTER = "ogcloud"
        const val SENTINEL_PORT = 26379
        const val USER = "ogcloud"
        const val ADMIN = "admin"
        const val PASSWORD = "s3cret"
        const val READABLE = 0b110_100_100

        /** What the chart's sentinel-users.sh allows clients on a Sentinel. */
        const val DISCOVERY =
            "allchannels -@all +@connection -@admin -@dangerous +info +role +subscribe +psubscribe +unsubscribe " +
                "+punsubscribe +sentinel|get-master-addr-by-name +sentinel|sentinels +sentinel|replicas " +
                "+sentinel|slaves +sentinel|master +sentinel|masters"
        val SENTINEL_CONFIG =
            listOf(
                "sentinel resolve-hostnames yes",
                "sentinel announce-hostnames yes",
                "sentinel monitor $MASTER $PRIMARY $VALKEY_PORT 1",
                "sentinel down-after-milliseconds $MASTER 1000",
                "sentinel failover-timeout $MASTER 5000",
                "sentinel auth-user $MASTER $USER",
                "sentinel auth-pass $MASTER $PASSWORD",
                "user default off",
                "user $USER on >$PASSWORD $DISCOVERY",
                "user $ADMIN on >$PASSWORD allchannels +@all",
            )
        val TLS_ARGS =
            arrayOf(
                "--port",
                "0",
                "--tls-cert-file",
                "/tls/tls.crt",
                "--tls-key-file",
                "/tls/tls.key",
                "--tls-ca-cert-file",
                "/tls/tls.crt",
                "--tls-auth-clients",
                "no",
                "--tls-replication",
                "yes",
            )
    }
}
