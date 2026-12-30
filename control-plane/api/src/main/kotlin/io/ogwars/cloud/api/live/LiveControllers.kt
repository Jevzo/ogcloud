package io.ogwars.cloud.api.live

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.templates.STATIC_ACTIVATES
import io.ogwars.cloud.api.web.AnyCaller
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Cursors
import io.ogwars.cloud.api.web.Page
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.orLeftOut
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.session.OnlineFilter
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.util.UUID

const val SERVERS_PATH = "/api/v1/servers"
const val COMMANDS_PATH = "/api/v1/commands"
const val PLAYERS_PATH = "/api/v1/players"

@Tag(name = ApiArea.SERVERS)
@RestController
@RequestMapping(SERVERS_PATH)
class ServerController(
    private val servers: LiveServers,
    private val transfers: Transfers,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
    private val clock: Clock,
) {
    @Operation(
        summary = "List the servers",
        description = "Every one there is, proxies and those that still start or already stop included.",
    )
    @Requires(ApiPermission.SERVERS_READ)
    @GetMapping
    fun list(
        @RequestParam groupId: String?,
        @RequestParam state: ServerState?,
    ): List<ServerView> = servers.list(groupId.orLeftOut()?.let(::GroupId), state).map { it.toView(clock.instant()) }

    @Operation(summary = "Get a server")
    @Requires(ApiPermission.SERVERS_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): ServerView = servers.get(id).toView(clock.instant())

    @Operation(summary = "Start another server of a group")
    @Requires(ApiPermission.SERVERS_COMMAND)
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun request(
        @RequestBody request: RequestServerRequest,
    ): RequestedServer {
        val id = servers.request(actors.current(), GroupId(request.groupId))
        notes.target(id)
        notes.details(mapOf("groupId" to request.groupId))
        return RequestedServer(id)
    }

    /** Graceful: a running server drains first. */
    @Operation(
        summary = "Stop a server once its players are gone",
        description = "They have the group's drain timeout to leave.",
    )
    @Requires(ApiPermission.SERVERS_COMMAND)
    @PostMapping("/{id}/stop")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun stop(
        @PathVariable id: UUID,
    ) = servers.stop(actors.current(), id)

    @Operation(summary = "End a server at once")
    @Requires(ApiPermission.SERVERS_COMMAND)
    @PostMapping("/{id}/kill")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun kill(
        @PathVariable id: UUID,
    ) = servers.kill(actors.current(), id)

    @Operation(summary = "Save a server's files as a new template version", description = STATIC_ACTIVATES)
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @PostMapping("/{id}/template-push")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun pushTemplate(
        @PathVariable id: UUID,
    ) = servers.pushTemplate(actors.current(), id)

    @Operation(summary = "Move or kick everybody on a server")
    @Requires(ApiPermission.PLAYERS_WRITE)
    @PostMapping("/{id}/transfer-all")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun transferAll(
        @PathVariable id: UUID,
        @RequestBody request: TransferAllRequest,
    ) {
        notes.details(request.auditDetails())
        transfers.everyoneOn(actors.current(), id, request)
    }
}

@Tag(name = ApiArea.SERVERS)
@RestController
@RequestMapping(COMMANDS_PATH)
class CommandController(
    private val servers: LiveServers,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "Run a console command", description = "The answer stands in the server's log.")
    @Requires(ApiPermission.SERVERS_COMMAND)
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun run(
        @RequestBody request: ConsoleCommandRequest,
    ) {
        val line = servers.console(actors.current(), request.target, request.id, request.command)
        when (request.target) {
            CommandTarget.ALL -> notes.target("all")
            CommandTarget.SERVER -> notes.target(request.id.orEmpty(), "servers")
            CommandTarget.GROUP -> notes.target(request.id.orEmpty(), "groups")
        }
        notes.details(mapOf("command" to line))
    }
}

@Tag(name = ApiArea.PLAYERS)
@RestController
@RequestMapping(PLAYERS_PATH)
class PlayerController(
    private val players: LivePlayers,
    private val transfers: Transfers,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    /**
     * Online players, ordered by uuid so the cursor stays valid while people come and go; [name] narrows by prefix,
     * [serverId] to one server's players, or a proxy's (D-0232).
     */
    @Operation(summary = "List the players online")
    @Requires(ApiPermission.PLAYERS_READ)
    @GetMapping
    fun online(
        @Parameter(description = "Only players whose name starts with this, ignoring case.")
        @RequestParam name: String?,
        @Parameter(
            description =
                "Only one server's players: a backend's id keeps the players on it, a proxy's id the players " +
                    "connected through it.",
        )
        @RequestParam serverId: UUID?,
        @RequestParam cursor: String?,
        @RequestParam limit: Int?,
    ): Page<OnlinePlayerView> {
        val filter = OnlineFilter(name?.ifBlank { null }, serverId)
        val page = players.online(filter, cursor?.let(Cursors::decode), Cursors.limit(limit))
        return Page(page.items.map { it.toView() }, page.nextCursor)
    }

    /** Everyone ever seen; [name] narrows by prefix, [permissionGroupId] to who holds that rank. */
    @Operation(summary = "List everybody who ever joined")
    @Requires(ApiPermission.PLAYERS_READ)
    @GetMapping("/known")
    fun known(
        @RequestParam name: String?,
        @Parameter(description = "Only those who hold this rank.")
        @RequestParam permissionGroupId: String?,
        @RequestParam cursor: String?,
        @RequestParam limit: Int?,
    ): Page<PlayerView> {
        val rank = permissionGroupId.orLeftOut()
        val page = players.known(name, rank, cursor?.let(Cursors::decode), Cursors.limit(limit))
        return Page(page.items.map { (player, session) -> player.toView(session) }, page.nextCursor)
    }

    @Operation(summary = "Get a player")
    @Requires(ApiPermission.PLAYERS_READ)
    @GetMapping("/{uuid}")
    fun get(
        @PathVariable uuid: UUID,
    ): PlayerView = players.get(uuid).let { (player, session) -> player.toView(session) }

    @Operation(summary = "Move a player")
    @Requires(ApiPermission.PLAYERS_WRITE)
    @PostMapping("/{uuid}/transfer")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun transfer(
        @PathVariable uuid: UUID,
        @RequestBody request: TransferRequest,
    ) {
        notes.details(request.auditDetails())
        transfers.player(actors.current(), uuid, request)
    }
}

@Tag(name = ApiArea.OVERVIEW)
@RestController
@RequestMapping("/api/v1/search")
class SearchController(
    private val search: Search,
) {
    @Operation(
        summary = "Search servers, groups and players",
        description = "What the token may not read is `null`. It takes at least 2 characters.",
    )
    @AnyCaller
    @GetMapping
    fun find(
        @RequestParam q: String,
    ): SearchResult = search.find(q)
}

/** A group's crash-loop breaker, whose pause the overview shows. */
@Tag(name = ApiArea.GROUPS)
@RestController
@RequestMapping("/api/v1/groups/{id}/crash-loop")
class CrashLoopController(
    private val failures: CrashFailureStore,
    private val groups: GroupStore,
) {
    /** Clears the pause and the failures that led to it (D-0069). */
    @Operation(summary = "Let a paused group start servers again")
    @Requires(ApiPermission.GROUPS_WRITE)
    @PostMapping("/resume")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun resume(
        @PathVariable id: String,
    ) {
        val group = GroupId(id)
        groups.find(group) ?: throw NoSuchElementException("Group $group does not exist")
        failures.clear(group)
    }
}
