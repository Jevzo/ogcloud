package io.ogwars.cloud.api.punishments

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.network.NetworkManagement
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.REPLACES_ALL
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.network.NetworkSettings
import io.ogwars.cloud.domain.punishment.MAX_REASON
import io.ogwars.cloud.domain.punishment.ModerationSettings
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** What players can report, and how punished ones are told; texts are in OgCloud's tag format (D-0200). */
data class ModerationSettingsFields(
    @field:Schema(description = "What a muted player reads whenever they try to write")
    val muteMessage: String,
    val kickMessage: String,
    @field:Schema(description = "What a banned player reads when they join")
    val banMessage: String,
    @field:Schema(description = "Stands for the end of a punishment that never ends")
    val permanentText: String,
    @field:ArraySchema(
        arraySchema =
            Schema(
                description =
                    "Commands a muted player cannot use, without their slash, beside those every server has for talking",
            ),
        schema = Schema(pattern = ModerationSettings.COMMAND_PATTERN),
    )
    val mutedCommands: List<String>,
    @field:ArraySchema(
        arraySchema =
            Schema(
                description =
                    "For what players can report each other, in the order they read them. Without any there is no " +
                        "`/report`",
            ),
        schema = Schema(minLength = 1, maxLength = MAX_REASON),
        maxItems = ModerationSettings.MAX_REPORT_REASONS,
    )
    val reportReasons: List<String>,
) {
    fun toDomain() =
        ModerationSettings(muteMessage, kickMessage, banMessage, permanentText, mutedCommands, reportReasons)
}

data class ModerationSettingsView(
    val settings: ModerationSettingsFields,
    /** The network settings' own, since they are stored together (D-0069). */
    val version: Long,
)

data class UpdateModerationSettingsRequest(
    val settings: ModerationSettingsFields,
    val version: Long,
)

private fun Revisioned<NetworkSettings>.toView() =
    with(value.moderation) {
        ModerationSettingsView(
            ModerationSettingsFields(
                muteMessage,
                kickMessage,
                banMessage,
                permanentText,
                mutedCommands,
                reportReasons,
            ),
            revision,
        )
    }

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping("/api/v1/moderation-settings")
class ModerationSettingsController(
    private val network: NetworkManagement,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "Get the moderation settings")
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping
    fun get(): ModerationSettingsView = network.get().toView()

    @Operation(summary = "Change the moderation settings", description = REPLACES_ALL)
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @PutMapping
    fun update(
        @RequestBody request: UpdateModerationSettingsRequest,
    ): ModerationSettingsView {
        val before = get().settings
        val moderation = request.settings.toDomain()
        return network.update(actors.current(), request.version) { it.copy(moderation = moderation) }.toView().also {
            notes.changed(before, it.settings)
        }
    }
}
