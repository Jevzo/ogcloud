package io.ogwars.cloud.api.live

import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.api.events.Commands
import io.ogwars.cloud.api.events.TransferDestination
import io.ogwars.cloud.api.web.Cursors
import io.ogwars.cloud.api.web.Page
import io.ogwars.cloud.contracts.KafkaKeys
import io.ogwars.cloud.contracts.events.v1.NodeCommand
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.session.OnlineFilter
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.text.FieldText
import io.ogwars.cloud.domain.text.requireTexts
import io.ogwars.cloud.text.TextField
import org.springframework.stereotype.Service
import java.util.UUID

/** Servers as the controller keeps them in Valkey; changes go to the controller as commands (D-0101). */
@Service
class LiveServers(
    private val servers: ServerStateStore,
    private val groups: GroupStore,
    private val network: NetworkSettingsStore,
    private val commands: Commands,
    private val ids: IdGenerator,
) {
    fun list(
        groupId: GroupId?,
        state: ServerState?,
    ): List<Server> =
        (groupId?.let(servers::listByGroup) ?: servers.listAll())
            .map { it.value }
            .filter { state == null || it.state == state }
            .sortedWith(compareBy({ it.groupId.value }, { it.id }))

    fun get(id: UUID): Server = servers.get(id)?.value ?: throw NoSuchElementException("Server $id does not exist")

    /** Returns the new server's id at once; the controller records and starts it (D-0075). */
    fun request(
        actor: Actor,
        groupId: GroupId,
    ): UUID {
        val group = groups.find(groupId)?.value ?: throw NoSuchElementException("Group $groupId does not exist")
        if (!network.load().value.eulaAccepted) throw ConflictException("An owner must accept the Minecraft EULA first")
        // The controller would drop the request without a word, and the caller would wait for a server that never comes.
        if (group.type == GroupType.STATIC && servers.listByGroup(groupId).isNotEmpty()) {
            throw ConflictException("Group $groupId is STATIC and has its one server already")
        }
        val id = ids.next()
        commands.requestServer(actor, id, groupId)
        return id
    }

    fun stop(
        actor: Actor,
        id: UUID,
    ) = commands.stopServer(actor, get(id).id, REASON)

    fun kill(
        actor: Actor,
        id: UUID,
    ) = commands.killServer(actor, get(id).id, REASON)

    fun pushTemplate(
        actor: Actor,
        id: UUID,
    ) = commands.pushTemplate(actor, get(id).id)

    /** Runs a console command on every node, one server or every server of a group; returns the line as it was sent. */
    fun console(
        actor: Actor,
        target: CommandTarget,
        id: String?,
        command: String,
    ): String {
        val line = command.trim().removePrefix("/")
        require(line.isNotBlank()) { "The command is empty" }
        require(line.length <= AuditTrail.MAX_DETAIL) {
            "The command is longer than ${AuditTrail.MAX_DETAIL} characters"
        }
        require(line.none(Char::isISOControl)) { "The command holds control characters" }
        when (target) {
            CommandTarget.ALL -> {
                commands.console(actor, { setAll(true) }, KafkaKeys.ALL_NODES, line)
            }

            CommandTarget.SERVER -> {
                val server =
                    get(
                        UUID.fromString(id ?: throw IllegalArgumentException("A server command needs the server's id")),
                    )
                commands.console(actor, { setServerId(server.id.toString()) }, server.id.toString(), line)
            }

            CommandTarget.GROUP -> {
                val group = GroupId(id ?: throw IllegalArgumentException("A group command needs the group's id"))
                groups.find(group) ?: throw NoSuchElementException("Group $group does not exist")
                commands.console(actor, { setGroupId(group.value) }, group.value, line)
            }
        }
        return line
    }

    private companion object {
        const val REASON = "Requested through the API"
    }
}

/** Players: who is online (Valkey sessions) and everyone ever seen (PostgreSQL). */
@Service
class LivePlayers(
    private val players: PlayerStore,
    private val sessions: SessionStore,
) {
    fun online(
        filter: OnlineFilter,
        after: UUID?,
        limit: Int,
    ): Page<PlayerSession> = Cursors.page(sessions.listOnline(after, limit + 1, filter), limit) { it.playerUuid }

    fun known(
        namePrefix: String?,
        rank: String?,
        after: UUID?,
        limit: Int,
    ): Page<Pair<Player, PlayerSession?>> {
        val page = Cursors.page(players.list(namePrefix, after, limit + 1, rank), limit) { it.uuid }
        val online = sessions.findAll(page.items.map { it.uuid })
        return Page(page.items.map { it to online[it.uuid] }, page.nextCursor)
    }

    fun get(uuid: UUID): Pair<Player, PlayerSession?> {
        val player = players.find(uuid) ?: throw NoSuchElementException("Player $uuid was never seen")
        return player to sessions.get(uuid)?.value
    }

    fun session(uuid: UUID): PlayerSession =
        sessions.get(uuid)?.value ?: throw ConflictException("Player $uuid is not online")
}

/** Moves players; the proxies carry it out. */
@Service
class Transfers(
    private val servers: LiveServers,
    private val players: LivePlayers,
    private val groups: GroupStore,
    private val commands: Commands,
) {
    fun player(
        actor: Actor,
        uuid: UUID,
        request: TransferRequest,
    ) {
        require(
            listOfNotNull(request.serverId, request.groupId).size == 1,
        ) { "Give exactly one of serverId and groupId" }
        val destination = place(request.serverId, request.groupId, request.routingStrategy)
        commands.transferPlayer(actor, players.session(uuid).playerUuid, destination)
    }

    fun everyoneOn(
        actor: Actor,
        serverId: UUID,
        request: TransferAllRequest,
    ) {
        require(listOfNotNull(request.serverId, request.groupId, request.kickMessage).size == 1) {
            "Give exactly one of serverId, groupId and kickMessage"
        }
        val destination =
            request.kickMessage?.let(::kick) ?: place(request.serverId, request.groupId, request.routingStrategy)
        commands.transferAll(actor, servers.get(serverId).id, destination)
    }

    private fun place(
        serverId: UUID?,
        groupId: String?,
        strategy: RoutingStrategy?,
    ): TransferDestination {
        if (groupId == null) {
            require(strategy == null) { "routingStrategy picks a server of a groupId" }
            val server = servers.get(requireNotNull(serverId))
            group(server.groupId)?.requireBackend()
            return TransferDestination.Server(server.id)
        }
        val id = GroupId(groupId)
        val group = group(id) ?: throw NoSuchElementException("Group $id does not exist")
        group.requireBackend()
        return TransferDestination.Group(id, strategy)
    }

    private fun group(id: GroupId) = groups.find(id)?.value

    private fun kick(message: String): TransferDestination {
        // An empty kick message is the network's shutdown text on the proxies, never an admin's kick.
        require(message.isNotBlank()) { "kickMessage must not be blank" }
        requireTexts(FieldText("kickMessage", TextField.KICK_MESSAGE, message))
        return TransferDestination.Kick(message)
    }
}
