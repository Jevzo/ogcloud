package io.ogwars.cloud.api.punishments

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.REPLACES_ALL
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.contracts.TypedDurations
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.punishment.MAX_REASON
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.util.UUID

/** As text, which the contract takes. */
internal const val LONGEST_SECONDS = "${TypedDurations.MAX_SECONDS}"

data class PunishmentStep(
    @field:Schema(description = "`null` for one that never ends", minimum = "1", maximum = LONGEST_SECONDS)
    val durationSeconds: Long?,
)

data class PunishmentTemplateSettings(
    /** One per network, whatever its case; also the reason players read. */
    @field:Schema(minLength = 1, maxLength = MAX_REASON)
    val name: String,
    val kind: PunishmentKind,
    @field:Schema(description = "An in-game text of its own; `null` shows the one of its kind")
    val message: String?,
    @field:Schema(
        description = "How long it lasts the first time, the second and so on; the last one repeats. Empty for a kick",
    )
    val steps: List<PunishmentStep>,
) {
    fun toDomain(id: UUID) =
        PunishmentTemplate(id, name.trim(), kind, message, steps.map { it.durationSeconds?.let(Duration::ofSeconds) })
}

data class PunishmentTemplateView(
    val id: UUID,
    val settings: PunishmentTemplateSettings,
    val version: Long,
)

data class CreatePunishmentTemplateRequest(
    val settings: PunishmentTemplateSettings,
)

data class UpdatePunishmentTemplateRequest(
    val settings: PunishmentTemplateSettings,
    /** The version read; a stale one is refused with 409 (D-0069). */
    val version: Long,
)

private fun Revisioned<PunishmentTemplate>.toView() =
    PunishmentTemplateView(
        value.id,
        PunishmentTemplateSettings(
            value.name,
            value.kind,
            value.message,
            value.steps.map { PunishmentStep(it?.toSeconds()) },
        ),
        revision,
    )

/** A template as the audit log compares it, with lengths people can read. */
private data class AuditedTemplate(
    val name: String,
    val kind: PunishmentKind,
    val message: String?,
    val steps: String,
)

private fun PunishmentTemplate.audited() =
    AuditedTemplate(name, kind, message, steps.joinToString { it?.let(TypedDurations::format) ?: "never ends" })

/** What moderators punish with; every change reaches the proxies, which list them in game (D-0364). */
@Service
class PunishmentTemplates(
    private val templates: PunishmentTemplateStore,
    private val rules: ChatRuleStore,
    private val announcements: Announcements,
    private val ids: IdGenerator,
) {
    fun list(): List<Revisioned<PunishmentTemplate>> = templates.findAll()

    fun get(id: UUID): Revisioned<PunishmentTemplate> =
        templates.find(id) ?: throw NoSuchElementException("Punishment template $id does not exist")

    fun create(
        actor: Actor,
        template: (UUID) -> PunishmentTemplate,
    ): Revisioned<PunishmentTemplate> {
        val created = validated(template(ids.next()))
        templates.create(created)
        announcements.punishmentTemplate(actor, created.id)
        return get(created.id)
    }

    fun update(
        actor: Actor,
        expectedVersion: Long,
        template: PunishmentTemplate,
    ): Revisioned<PunishmentTemplate> {
        get(template.id)
        templates.update(expectedVersion, validated(template))
        announcements.punishmentTemplate(actor, template.id)
        return get(template.id)
    }

    fun delete(
        actor: Actor,
        id: UUID,
    ) {
        get(id)
        val punishing = rules.findAll().filter { it.value.punishment?.templateId == id }
        templates.delete(id)
        announcements.punishmentTemplate(actor, id, deleted = true)
        punishing.forEach { announcements.chatRule(actor, it.value.id) }
    }

    private fun validated(template: PunishmentTemplate) =
        template.apply {
            requireValid()
            steps.forEach { it?.let(TypedDurations::requireSensible) }
        }
}

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping("/api/v1/punishment-templates")
class PunishmentTemplateController(
    private val templates: PunishmentTemplates,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List the punishment templates")
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping
    fun list(): List<PunishmentTemplateView> = templates.list().map { it.toView() }

    @Operation(summary = "Get a punishment template")
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): PunishmentTemplateView = templates.get(id).toView()

    @Operation(summary = "Create a punishment template")
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody request: CreatePunishmentTemplateRequest,
    ): PunishmentTemplateView {
        val created = templates.create(actors.current(), request.settings::toDomain)
        notes.target(created.value.id)
        notes.details(mapOf("name" to created.value.name))
        return created.toView()
    }

    @Operation(summary = "Change a punishment template", description = REPLACES_ALL)
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @PutMapping("/{id}")
    fun update(
        @PathVariable id: UUID,
        @RequestBody request: UpdatePunishmentTemplateRequest,
    ): PunishmentTemplateView {
        val before = templates.get(id).value
        val after = templates.update(actors.current(), request.version, request.settings.toDomain(id))
        notes.changed(before.audited(), after.value.audited())
        return after.toView()
    }

    @Operation(
        summary = "Delete a punishment template",
        description =
            "What it was used for stays, with the text of its kind. Chat rules that punished by it only hold back.",
    )
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) {
        notes.details(mapOf("name" to templates.get(id).value.name))
        templates.delete(actors.current(), id)
    }
}
