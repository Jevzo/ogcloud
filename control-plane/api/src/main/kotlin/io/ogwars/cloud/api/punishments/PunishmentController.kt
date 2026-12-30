package io.ogwars.cloud.api.punishments

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.live.LivePlayers
import io.ogwars.cloud.api.live.PLAYERS_PATH
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Cursors
import io.ogwars.cloud.api.web.Page
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.privacy.Pseudonymizer
import io.ogwars.cloud.domain.punishment.MAX_REASON
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class ModeratorView(
    /** As the audit log names people, e.g. `user:0192…`. */
    val actor: String,
    /** Their name back then; null once they were erased. */
    val name: String?,
)

data class PunishmentView(
    val id: UUID,
    /** What people call it: #1042. */
    val number: Long,
    val playerUuid: UUID,
    /** Null once the player was erased, which a running punishment outlives. */
    val playerName: String?,
    val kind: PunishmentKind,
    val reason: String,
    val templateId: UUID?,
    /** Which time it was with its template, from 1. */
    val step: Int?,
    val issuedAt: Instant,
    val issuedBy: ModeratorView,
    /** Null for one that never ends, and for kicks. */
    val endsAt: Instant?,
    /** Set when it was ended before its time. */
    val liftedAt: Instant?,
    val liftedBy: ModeratorView?,
    val running: Boolean,
    /** Set when whoever gave it worked on a case about the player; kept from the player themselves. */
    val caseId: UUID?,
)

fun Moderator.toView() = ModeratorView(actor.toString(), name)

/** [viewer] is the account the caller plays with, since nobody learns of a case about themselves (D-0363). */
fun Punishment.toView(
    now: Instant,
    viewer: UUID?,
) = PunishmentView(
    id,
    number,
    playerUuid,
    playerName,
    kind,
    reason,
    template?.templateId,
    template?.step,
    issuedAt,
    issuedBy.toView(),
    endsAt,
    lift?.at,
    lift?.by?.toView(),
    isRunning(now),
    caseId.takeIf { playerUuid != viewer },
)

data class CustomPunishment(
    val kind: PunishmentKind,
    @field:Schema(description = "What the player reads", minLength = 1, maxLength = MAX_REASON)
    val reason: String,
    @field:Schema(
        description = "`null` or left out for one that never ends, and for a kick",
        minimum = "1",
        maximum = LONGEST_SECONDS,
    )
    val durationSeconds: Long?,
) {
    fun toDomain() = Sentence(kind, reason, durationSeconds?.let(Duration::ofSeconds))
}

@Schema(
    description = "Exactly one of `templateId` and `custom`.",
    examples = ["""{"custom": {"kind": "BAN", "reason": "Cheating", "durationSeconds": 604800}}"""],
)
data class PunishRequest(
    @field:Schema(description = "It knows the reason, and the length from how often the player had it before")
    val templateId: UUID?,
    val custom: CustomPunishment?,
)

/** What a template would give a player right now. */
data class PunishmentChoiceView(
    val templateId: UUID,
    /** Also the reason the player reads. */
    val name: String,
    val kind: PunishmentKind,
    /** Which time it would be, from 1. */
    val step: Int,
    /** Null for one that never ends, and for a kick. */
    val durationSeconds: Long?,
    @field:Schema(description = "The last one still runs, so it is refused for now")
    val running: Boolean,
)

data class LiftRequest(
    @field:Schema(description = "Every running one of this kind ends", allowableValues = ["MUTE", "BAN"])
    val kind: PunishmentKind,
)

data class ShortenRequest(
    val endsAt: Instant,
)

const val PLAYER_PUNISHMENTS_PATH = "$PLAYERS_PATH/{uuid}/punishments"

/** Of what somebody got, for the audit log. */
fun Punishment.auditDetails(): Map<String, String> {
    val end = if (kind == PunishmentKind.KICK) emptyMap() else mapOf("endsAt" to (endsAt?.toString() ?: "never"))
    // Without its number: a running ban outlives its player's erasure and would tell whom a pseudonym stands for.
    return mapOf("kind" to kind.name, "reason" to reason) + end
}

/** Names a punished player in the audit log as their erasure did, if there was one: a running ban outlives it (D-0365). */
@Component
class PunishedInAudit(
    private val players: PlayerStore,
    private val pseudonymizer: Pseudonymizer,
    private val notes: AuditNotes,
) {
    fun note(
        playerUuid: UUID,
        details: Map<String, String>,
    ) {
        val id = playerUuid.toString()
        notes.target(if (players.find(playerUuid) == null) pseudonymizer.pseudonym(id) else id, "players")
        notes.details(details)
    }
}

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping(PLAYER_PUNISHMENTS_PATH)
class PlayerPunishmentController(
    private val punishments: Punishments,
    private val templates: PunishmentTemplates,
    private val players: LivePlayers,
    private val moderators: ActingModerators,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
    private val punished: PunishedInAudit,
    private val clock: Clock,
) {
    @Operation(
        summary = "Mute, kick or ban a player",
        description =
            "It needs the permission for its kind. A reason of your own needs `punishments:custom` too, and a player " +
                "whose rank protects them `punishments:override`. Only somebody online can be kicked.",
    )
    @Requires(ApiPermission.PUNISHMENTS_MUTE, ApiPermission.PUNISHMENTS_KICK, ApiPermission.PUNISHMENTS_BAN)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @PathVariable uuid: UUID,
        @RequestBody request: PunishRequest,
    ): PunishmentView {
        val (player) = players.get(uuid)
        val moderator = moderators.caller(actors.current())
        val given = punishments.punish(moderator, player, orderOf(request))
        notes.details(given.auditDetails())
        return given.toView(clock.instant(), moderator.player)
    }

    private fun orderOf(request: PunishRequest): Order {
        require((request.templateId == null) != (request.custom == null)) {
            "Give exactly one of templateId and custom"
        }
        return request.custom?.let { Order.Custom(it.toDomain()) }
            ?: Order.ByTemplate(templates.get(requireNotNull(request.templateId)).value)
    }

    @Operation(
        summary = "List what each template would give a player now",
        description =
            "Only templates of the kinds you may give. How often the player had one already decides the length; " +
                "punishments somebody lifted do not count.",
    )
    @Requires(ApiPermission.PUNISHMENTS_MUTE, ApiPermission.PUNISHMENTS_KICK, ApiPermission.PUNISHMENTS_BAN)
    @GetMapping("/choices")
    fun choices(
        @PathVariable uuid: UUID,
    ): List<PunishmentChoiceView> {
        val (player) = players.get(uuid)
        val choices =
            punishments.choices(
                moderators.caller(actors.current()),
                player,
                templates.list().map { it.value },
            )
        return choices.map { (template, sentence, running) ->
            PunishmentChoiceView(
                template.id,
                template.name,
                template.kind,
                requireNotNull(sentence.template).step,
                sentence.duration?.toSeconds(),
                running,
            )
        }
    }

    @Operation(summary = "End a player's mutes or bans")
    @Requires(ApiPermission.PUNISHMENTS_LIFT)
    @PostMapping("/lift")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun lift(
        @PathVariable uuid: UUID,
        @RequestBody request: LiftRequest,
    ) {
        punishments.lift(moderators.caller(actors.current()), uuid, request.kind)
        punished.note(uuid, mapOf("kind" to request.kind.name))
    }
}

const val PUNISHMENTS_PATH = "/api/v1/punishments"

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping(PUNISHMENTS_PATH)
class PunishmentController(
    private val punishments: Punishments,
    private val moderators: ActingModerators,
    private val actors: CurrentActor,
    private val punished: PunishedInAudit,
    private val clock: Clock,
) {
    @Operation(summary = "List the punishments", description = "The newest first.")
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping
    fun list(
        @RequestParam playerUuid: UUID?,
        @Parameter(description = "How the player's name begins")
        @RequestParam name: String?,
        @RequestParam kind: PunishmentKind?,
        @Parameter(description = "`true` for those that still run, `false` for those that are over")
        @RequestParam running: Boolean?,
        @RequestParam cursor: String?,
        @RequestParam limit: Int?,
    ): Page<PunishmentView> {
        val filter =
            PunishmentFilter(playerUuid, kind, running, namePrefix = name?.takeIf(String::isNotBlank))
        val page = punishments.list(filter, cursor?.let(Cursors::decode), Cursors.limit(limit))
        val now = clock.instant()
        val viewer = viewer()
        return Page(page.items.map { it.toView(now, viewer) }, page.nextCursor)
    }

    @Operation(
        summary = "Get a punishment",
        description = "Goes in a later release. List a player's punishments instead.",
        deprecated = true,
    )
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): PunishmentView = punishments.get(id).toView(clock.instant(), viewer())

    @Operation(summary = "Shorten a punishment", description = "To end it at once, lift it.")
    @Requires(ApiPermission.PUNISHMENTS_LIFT)
    @PutMapping("/{id}/end")
    fun shorten(
        @PathVariable id: UUID,
        @RequestBody request: ShortenRequest,
    ): PunishmentView {
        val moderator = moderators.caller(actors.current())
        val shorter = punishments.shorten(moderator, id, request.endsAt)
        punished.note(shorter.playerUuid, shorter.auditDetails())
        return shorter.toView(clock.instant(), moderator.player)
    }

    private fun viewer() = moderators.caller(actors.current()).player
}
