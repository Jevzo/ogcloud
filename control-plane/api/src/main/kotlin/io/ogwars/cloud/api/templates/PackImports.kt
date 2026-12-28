package io.ogwars.cloud.api.templates

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.jobs.JobManagement
import io.ogwars.cloud.api.jobs.JobView
import io.ogwars.cloud.api.jobs.toView
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.Uploads
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.template.PackKeys
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.io.InputStream
import io.swagger.v3.oas.annotations.parameters.RequestBody as ApiRequestBody

data class ModrinthImportRequest(
    @field:Schema(
        description = "The id Modrinth gives to one version of a modpack, not that version's number",
        examples = ["uim1dISX"],
    )
    val versionId: String,
)

/** Starts modpack imports (D-0273); the controller reads the pack and builds the template. */
@Service
class PackImports(
    private val groups: GroupStore,
    private val uploads: Uploads,
    private val properties: TemplateProperties,
    private val jobs: JobManagement,
    private val ids: IdGenerator,
) {
    fun modrinthPack(
        actor: Actor,
        groupId: GroupId,
        body: InputStream,
        declaredLength: Long,
    ): Job = upload(actor, groupId, JobKinds.MODRINTH_PACK, UploadType.MODRINTH_PACK, body, declaredLength)

    fun serverPack(
        actor: Actor,
        groupId: GroupId,
        body: InputStream,
        declaredLength: Long,
    ): Job = upload(actor, groupId, JobKinds.SERVER_PACK, UploadType.SERVER_PACK, body, declaredLength)

    /** The pack is stored before the job exists, so the job never misses it; one without a job is cleaned up. */
    private fun upload(
        actor: Actor,
        groupId: GroupId,
        format: String,
        type: UploadType,
        body: InputStream,
        declaredLength: Long,
    ): Job {
        requireLoader(groupId)
        val id = ids.next()
        uploads.store(PackKeys.of(id), type, body, declaredLength, properties)
        val job = jobs.create(actor, JobKinds.TEMPLATE_IMPORT, payload(groupId, format), id)
        return jobs.announce(actor, job)
    }

    fun modrinth(
        actor: Actor,
        groupId: GroupId,
        versionId: String,
    ): Job {
        requireLoader(groupId)
        require(MODRINTH_ID.matches(versionId)) { "A Modrinth version id consists of letters and digits" }
        val payload = payload(groupId, JobKinds.MODRINTH_PACK) + (JobKinds.MODRINTH_VERSION to versionId)
        return jobs.start(actor, JobKinds.TEMPLATE_IMPORT, payload)
    }

    private fun payload(
        groupId: GroupId,
        format: String,
    ) = mapOf(JobKinds.GROUP_ID to groupId.value, JobKinds.PACK_FORMAT to format)

    private fun requireLoader(groupId: GroupId) {
        val group = groups.find(groupId)?.value ?: throw NoSuchElementException("Group $groupId does not exist")
        requireNotNull(RuntimeProfile.find(group.profileId)?.loader) {
            "Modpacks need a mod loader, and $groupId runs ${group.profileId}"
        }
    }

    private companion object {
        val MODRINTH_ID = Regex("[A-Za-z0-9]{1,32}")
    }
}

@Tag(name = ApiArea.TEMPLATES)
@RestController
@RequestMapping("/api/v1/groups/{groupId}/templates/imports")
class PackImportController(
    private val imports: PackImports,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(
        summary = "Import a Modrinth pack from a file",
        description = "The body is the `.mrpack` itself. $IMPORTED",
    )
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @PostMapping(consumes = [MRPACK])
    @ResponseStatus(HttpStatus.ACCEPTED)
    @ApiRequestBody(content = [Content(mediaType = MRPACK, schema = Schema(type = "string", format = "binary"))])
    fun upload(
        @PathVariable groupId: String,
        request: HttpServletRequest,
    ): JobView =
        started(
            imports.modrinthPack(actors.current(), GroupId(groupId), request.inputStream, request.contentLengthLong),
        )

    /** The raw `.zip` of a server pack, as CurseForge offers them (D-0265, D-0280). */
    @Operation(
        summary = "Import a CurseForge server pack",
        description = "The body is the `.zip` itself. $IMPORTED",
    )
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @PostMapping("/server-pack", consumes = [ZIP])
    @ResponseStatus(HttpStatus.ACCEPTED)
    @ApiRequestBody(content = [Content(mediaType = ZIP, schema = Schema(type = "string", format = "binary"))])
    fun serverPack(
        @PathVariable groupId: String,
        request: HttpServletRequest,
    ): JobView =
        started(
            imports.serverPack(actors.current(), GroupId(groupId), request.inputStream, request.contentLengthLong),
        )

    /** A pack from Modrinth, which the controller downloads (D-0266). */
    @Operation(summary = "Import a pack from Modrinth", description = IMPORTED)
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @PostMapping("/modrinth")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun modrinth(
        @PathVariable groupId: String,
        @RequestBody request: ModrinthImportRequest,
    ): JobView = started(imports.modrinth(actors.current(), GroupId(groupId), request.versionId))

    private fun started(job: Job): JobView {
        notes.details(mapOf(VERSION_ID to job.id.toString()))
        return job.toView()
    }

    private companion object {
        const val MRPACK = "application/x-modrinth-modpack+zip"
        const val ZIP = "application/zip"
        const val IMPORTED = "The new version gets the id of the job. $STATIC_ACTIVATES_FOR_NOW"
    }
}
