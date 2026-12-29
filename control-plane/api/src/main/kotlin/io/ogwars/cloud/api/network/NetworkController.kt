package io.ogwars.cloud.api.network

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.groups.MaintenanceRequest
import io.ogwars.cloud.api.groups.RestartRequest
import io.ogwars.cloud.api.jobs.JobView
import io.ogwars.cloud.api.jobs.toView
import io.ogwars.cloud.api.web.AnyCaller
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.OwnersOnly
import io.ogwars.cloud.api.web.REPLACES_ALL
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.DateFormat
import io.ogwars.cloud.domain.network.NetworkSettings
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/** The settings an operator edits; texts are in OgCloud's tag format (D-0200). */
data class NetworkSettingsFields(
    val maintenance: Boolean,
    val motd: String,
    val maintenanceMotd: String,
    val maintenanceVersionName: String,
    @field:Schema(minimum = "1")
    val maxPlayers: Int,
    val defaultGroupId: String,
    val routingStrategy: RoutingStrategy,
    val permissionSystemEnabled: Boolean,
    val tablistEnabled: Boolean,
    val tablistHeader: String,
    val tablistFooter: String,
    val maintenanceKickMessage: String,
    @field:Schema(description = "A 64 x 64 PNG in base64, at most 17 KiB; null shows Minecraft's default icon")
    val serverIcon: String?,
    @field:Schema(description = "The zone of dates that players read, by its IANA name", examples = ["Europe/Vienna"])
    val timeZone: String,
    @field:Schema(description = "How dates look that players read")
    val dateFormat: DateFormat,
) {
    /** The EULA acceptance, the Minecraft link requirement (D-0229) and the moderation's part are not edited here. */
    fun applyTo(stored: NetworkSettings) =
        stored.copy(
            maintenance = maintenance,
            motd = motd,
            maintenanceMotd = maintenanceMotd,
            maintenanceVersionName = maintenanceVersionName,
            maxPlayers = maxPlayers,
            defaultGroupId = GroupId(defaultGroupId),
            routingStrategy = routingStrategy,
            permissionSystemEnabled = permissionSystemEnabled,
            tablistEnabled = tablistEnabled,
            tablistHeader = tablistHeader,
            tablistFooter = tablistFooter,
            maintenanceKickMessage = maintenanceKickMessage,
            serverIcon = serverIcon,
            timeZone = timeZone,
            dateFormat = dateFormat,
        )
}

data class NetworkSettingsView(
    val settings: NetworkSettingsFields,
    /** Set by an owner through `POST /api/v1/network/eula` or by the chart (D-0100); servers start only afterwards. */
    val eulaAcceptedAt: Instant?,
    /** Present it when updating; a stale one is refused with 409 (D-0069). */
    val version: Long,
)

data class UpdateNetworkSettingsRequest(
    val settings: NetworkSettingsFields,
    val version: Long,
)

private fun Revisioned<NetworkSettings>.toView() =
    with(value) {
        NetworkSettingsView(
            NetworkSettingsFields(
                maintenance,
                motd,
                maintenanceMotd,
                maintenanceVersionName,
                maxPlayers,
                defaultGroupId.value,
                routingStrategy,
                permissionSystemEnabled,
                tablistEnabled,
                tablistHeader,
                tablistFooter,
                maintenanceKickMessage,
                serverIcon,
                timeZone,
                dateFormat,
            ),
            eulaAcceptedAt,
            revision,
        )
    }

const val NETWORK_PATH = "/api/v1/network"

@Tag(name = ApiArea.NETWORK)
@RestController
@RequestMapping(NETWORK_PATH)
class NetworkController(
    private val network: NetworkManagement,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "Get the network settings")
    @Requires(ApiPermission.NETWORK_READ)
    @GetMapping
    fun get(): NetworkSettingsView = network.get().toView()

    @Operation(summary = "Change the network settings", description = REPLACES_ALL)
    @Requires(ApiPermission.NETWORK_WRITE)
    @PutMapping
    fun update(
        @RequestBody request: UpdateNetworkSettingsRequest,
    ): NetworkSettingsView {
        val before = network.get().toView()
        return network.update(actors.current(), request.version, request.settings::applyTo).toView().also {
            notes.changed(before.settings, it.settings)
        }
    }

    @Operation(summary = "Start or end the network's maintenance")
    @Requires(ApiPermission.NETWORK_WRITE)
    @PutMapping("/maintenance")
    fun setMaintenance(
        @RequestBody request: MaintenanceRequest,
    ): NetworkSettingsView {
        val before = network.get().toView()
        return network.setMaintenance(actors.current(), request.enabled).toView().also {
            notes.changed(before.settings, it.settings)
        }
    }

    /** Owners only, checked in [NetworkManagement.acceptEula]. */
    @Operation(summary = "Accept the Minecraft EULA")
    @OwnersOnly
    @AnyCaller
    @PostMapping("/eula")
    fun acceptEula(): NetworkSettingsView = network.acceptEula(actors.current()).toView()

    @Operation(summary = "Replace every server", description = "The network has to be in maintenance.")
    @Requires(ApiPermission.NETWORK_WRITE)
    @PostMapping("/restart")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun restart(
        @RequestBody request: RestartRequest,
    ): JobView = network.restart(actors.current(), request.batchSize).toView()

    @Operation(summary = "Replace the secret between proxies and servers")
    @Requires(ApiPermission.NETWORK_WRITE)
    @PostMapping("/forwarding/rotate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun rotateForwardingToken(): JobView = network.rotateForwardingToken(actors.current()).toView()
}
