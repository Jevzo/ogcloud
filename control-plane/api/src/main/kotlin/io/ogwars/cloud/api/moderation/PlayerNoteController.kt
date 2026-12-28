package io.ogwars.cloud.api.moderation

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.live.PLAYERS_PATH
import io.ogwars.cloud.api.punishments.ActingModerators
import io.ogwars.cloud.api.punishments.ModeratorView
import io.ogwars.cloud.api.punishments.toView
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.moderation.PlayerNote
import io.ogwars.cloud.domain.moderation.TeamText
import io.ogwars.cloud.domain.store.PlayerNoteStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class PlayerNoteView(
    val id: UUID,
    val playerUuid: UUID,
    val text: String,
    val writtenBy: ModeratorView,
    val writtenAt: Instant,
)

fun PlayerNote.toView() = PlayerNoteView(id, playerUuid, text, writtenBy.toView(), writtenAt)

data class CreatePlayerNoteRequest(
    @field:Schema(minLength = 1, maxLength = TeamText.MAX_LENGTH)
    val text: String,
)

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping("$PLAYERS_PATH/{uuid}/notes")
class PlayerNoteController(
    private val notes: PlayerNoteStore,
    private val moderators: ActingModerators,
    private val actors: CurrentActor,
    private val audit: AuditNotes,
    private val ids: IdGenerator,
    private val clock: Clock,
) {
    @Operation(
        summary = "List the notes about a player",
        description = "What moderators wrote for each other, the newest first. The player is not told of them.",
    )
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping
    fun list(
        @PathVariable uuid: UUID,
    ): List<PlayerNoteView> = notes.list(uuid).map(PlayerNote::toView)

    @Operation(summary = "Write a note about a player")
    @Requires(ApiPermission.MODERATION_WRITE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @PathVariable uuid: UUID,
        @RequestBody request: CreatePlayerNoteRequest,
    ): PlayerNoteView {
        val author = moderators.caller(actors.current()).who
        val text = TeamText.of(request.text).also(TeamText::requireValid)
        val note = PlayerNote(ids.next(), uuid, text, author, clock.instant())
        audit.details(mapOf("id" to note.id.toString()))
        return notes.add(note).toView()
    }

    @Operation(summary = "Delete a note about a player")
    @Requires(ApiPermission.MODERATION_WRITE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable uuid: UUID,
        @PathVariable id: UUID,
    ) {
        if (!notes.delete(uuid, id)) throw NoSuchElementException("Note $id does not exist")
    }
}
