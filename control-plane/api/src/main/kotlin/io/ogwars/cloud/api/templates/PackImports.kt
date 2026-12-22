package io.ogwars.cloud.api.templates

import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.jobs.JobManagement
import io.ogwars.cloud.api.jobs.JobView
import io.ogwars.cloud.api.jobs.toView
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.template.PackKeys
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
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
    /** The id of a version of a modpack project on Modrinth, e.g. `uim1dISX`. */
    val versionId: String,
)

/** Starts modpack imports (D-0273); the controller reads the pack and builds the template. */
@Service
class PackImports(
    private val groups: GroupStore,
    private val uploads: Uploads,
    private val jobs: JobManagement,
    private val ids: IdGenerator,
) {
    /** The pack is stored before the job exists, so the job never misses it; one without a job is cleaned up. */
    fun upload(
        actor: Actor,
        groupId: GroupId,
        body: InputStream,
        declaredLength: Long,
    ): Job {
        requireLoader(groupId)
        val id = ids.next()
        uploads.store(PackKeys.of(id), UploadType.MODPACK, body, declaredLength)
        val job = jobs.create(actor, JobKinds.TEMPLATE_IMPORT, mapOf(JobKinds.GROUP_ID to groupId.value), id)
        return jobs.announce(actor, job)
    }

    fun modrinth(
        actor: Actor,
        groupId: GroupId,
        versionId: String,
    ): Job {
        requireLoader(groupId)
        require(MODRINTH_ID.matches(versionId)) { "A Modrinth version id consists of letters and digits" }
        val payload = mapOf(JobKinds.GROUP_ID to groupId.value, JobKinds.MODRINTH_VERSION to versionId)
        return jobs.start(actor, JobKinds.TEMPLATE_IMPORT, payload)
    }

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

@RestController
@RequestMapping("/api/v1/groups/{groupId}/templates/imports")
class PackImportController(
    private val imports: PackImports,
    private val actors: CurrentActor,
) {
    /** The raw `.mrpack`; the new template version gets the job's id. STATIC groups activate it at once. */
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @PostMapping(consumes = [MRPACK])
    @ResponseStatus(HttpStatus.ACCEPTED)
    @ApiRequestBody(content = [Content(mediaType = MRPACK, schema = Schema(type = "string", format = "binary"))])
    fun upload(
        @PathVariable groupId: String,
        request: HttpServletRequest,
    ): JobView =
        imports
            .upload(actors.current(), GroupId(groupId), request.inputStream, request.contentLengthLong)
            .toView()

    /** A pack from Modrinth, which the controller downloads (D-0266). */
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @PostMapping("/modrinth")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun modrinth(
        @PathVariable groupId: String,
        @RequestBody request: ModrinthImportRequest,
    ): JobView = imports.modrinth(actors.current(), GroupId(groupId), request.versionId).toView()

    private companion object {
        const val MRPACK = "application/x-modrinth-modpack+zip"
    }
}
