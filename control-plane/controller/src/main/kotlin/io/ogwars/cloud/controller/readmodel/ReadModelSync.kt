package io.ogwars.cloud.controller.readmodel

import io.ogwars.cloud.contracts.events.v1.GroupUpdated
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.node.v1.ListNpcsResponse
import io.ogwars.cloud.controller.template.TemplateVersions
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.NpcStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PortalStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.allOnline
import io.ogwars.cloud.livestate.ValkeyKeys
import io.ogwars.cloud.text.TextError
import io.ogwars.cloud.text.describe
import com.google.protobuf.Message
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * Writes read models from PostgreSQL and tells the nodes (D-0077). An announced change always broadcasts; a resync
 * broadcasts only what differs from the stored copy, so it can run often without noise (D-0100).
 */
@Component
class ReadModelSync(
    private val groups: GroupStore,
    private val network: NetworkSettingsStore,
    private val permissionGroups: PermissionGroupStore,
    private val npcs: NpcStore,
    private val portals: PortalStore,
    private val punishmentTemplates: PunishmentTemplateStore,
    private val chatRules: ChatRuleStore,
    private val readModels: ReadModelStore,
    private val broadcasts: NodeBroadcasts,
    private val permissions: PlayerPermissions,
    private val sessions: SessionStore,
    private val templates: TemplateVersions,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val reportedTexts = ConcurrentHashMap.newKeySet<Pair<String, String>>()

    fun group(
        id: GroupId,
        deleted: Boolean = false,
        resync: Boolean = false,
    ) {
        writeGroup(id, deleted, resync)
        // A resync writes the list once, after every group.
        if (!resync) groupList()
    }

    private fun writeGroup(
        id: GroupId,
        deleted: Boolean,
        resync: Boolean,
    ) {
        val groupWrite = ReadModelWrite.of(readModels, ReadModelKind.GROUP, id.value, resync)
        val group = if (deleted) null else groups.find(id)
        if (group == null) {
            val changed = readModels.write(ReadModelKind.GROUP, id.value, null, groupWrite)
            templates.publishActive(id)
            if (changed || !resync) {
                broadcasts.group(
                    GroupUpdated
                        .newBuilder()
                        .setGroupId(id.value)
                        .setDeleted(true)
                        .build(),
                )
            }
            return
        }
        val message = ReadModelMessages.group(group)
        val changed = readModels.write(ReadModelKind.GROUP, id.value, message.toByteArray(), groupWrite)
        // A promote or rollback by the API arrives as a group change.
        templates.publishActive(id)
        if (changed || !resync) broadcasts.group(message)
    }

    /** Each invalid stored text is reported once, not on every resync (D-0205); saves refuse new ones. */
    private fun reportInvalid(
        label: String,
        source: String,
        errors: List<TextError>,
    ) {
        if (reportedTexts.add(label to source)) {
            log.warn("The network's {} is shown as written, since it is not valid: {}", label, errors.describe())
        }
    }

    fun networkSettings(resync: Boolean = false) {
        val stored = readModels.get(ReadModelKind.NETWORK_SETTINGS, ValkeyKeys.NETWORK_SETTINGS_ID)
        val iconWrite = ReadModelWrite.of(readModels, ReadModelKind.SERVER_ICON, ValkeyKeys.NETWORK_SETTINGS_ID, resync)
        val settings = network.load()
        // Before the broadcast below, which makes the load balancers read both again.
        val icon = settings.value.serverIcon?.toByteArray()
        readModels.write(ReadModelKind.SERVER_ICON, ValkeyKeys.NETWORK_SETTINGS_ID, icon, iconWrite)
        val message = ReadModelMessages.networkSettings(settings, enabledRules().any { it.punishes }, ::reportInvalid)
        val write = if (resync) ReadModelWrite.Replace(stored) else ReadModelWrite.Overwrite
        if (!readModels.write(
                ReadModelKind.NETWORK_SETTINGS,
                ValkeyKeys.NETWORK_SETTINGS_ID,
                message.toByteArray(),
                write,
            ) &&
            resync
        ) {
            return
        }
        broadcasts.network(message)
        val previous = stored?.let(NetworkSettingsUpdated::parseFrom)
        if (previous?.permissionSystemEnabled == false && message.permissionSystemEnabled) resyncOnlinePlayers()
    }

    fun permissionGroup(
        id: String,
        resync: Boolean = false,
    ) {
        val write = ReadModelWrite.of(readModels, ReadModelKind.PERMISSION_GROUP, id, resync)
        val group = permissionGroups.find(id)
        val encoded = group?.let { ReadModelMessages.permissionGroup(it).toByteArray() }
        val changed = readModels.write(ReadModelKind.PERMISSION_GROUP, id, encoded, write)
        // A resync writes the list once, after every permission group.
        if (!resync) permissionGroupList()
        if (!changed && resync) return
        broadcasts.permissionGroup(id, group?.revision ?: 0, deleted = group == null)
    }

    /** An announced NPC change: the group's list is rewritten and that one NPC is broadcast. */
    fun npc(
        npcId: String,
        groupId: GroupId,
        deleted: Boolean,
    ) {
        readModels.put(
            ReadModelKind.NPCS_BY_GROUP,
            groupId.value,
            ReadModelMessages.npcs(npcsOf(groupId)).toByteArray(),
        )
        broadcasts.npc(npcId, groupId.value, deleted)
    }

    /** The group's portals; its servers load them all again on any change (D-0361). */
    fun portals(
        groupId: GroupId,
        resync: Boolean = false,
    ) {
        val write = ReadModelWrite.of(readModels, ReadModelKind.PORTALS_BY_GROUP, groupId.value, resync)
        val current = ReadModelMessages.portals(portals.findByGroup(groupId).map { it.value })
        val changed =
            readModels.write(ReadModelKind.PORTALS_BY_GROUP, groupId.value, current.toByteArray(), write)
        if (changed || !resync) broadcasts.portals(groupId.value)
    }

    /**
     * The chat rules that are on, which every backend loads again on any change (D-0366). Whether the chat is kept hangs
     * on them too, and stands in the network settings.
     */
    fun chatRules(resync: Boolean = false) {
        val write = ReadModelWrite.of(readModels, ReadModelKind.CHAT_RULE_LIST, ValkeyKeys.LIST_ID, resync)
        val current = ReadModelMessages.chatRules(enabledRules()).toByteArray()
        val changed = readModels.write(ReadModelKind.CHAT_RULE_LIST, ValkeyKeys.LIST_ID, current, write)
        if (changed || !resync) broadcasts.chatRules()
        networkSettings(resync = true)
    }

    /**
     * Rebuilds the config read models (groups, active templates, NPCs, portals, network, permission groups, punishment
     * templates, chat rules) and the online players' ranks, and broadcasts what differs, e.g. after a lost announcement or a Valkey failover.
     */
    fun resyncAll() {
        val active = groups.findAll().map { it.value.id }
        val activeIds = active.map { it.value }.toSet()
        active.forEach { id ->
            group(id, resync = true)
            resyncNpcs(id)
            portals(id, resync = true)
        }
        (readModels.ids(ReadModelKind.GROUP) - activeIds).forEach { group(GroupId(it), resync = true) }
        groupList()
        // A group restored meanwhile gets its list back on the next resync.
        listOf(ReadModelKind.NPCS_BY_GROUP, ReadModelKind.PORTALS_BY_GROUP).forEach { kind ->
            (readModels.ids(kind) - activeIds).forEach { readModels.delete(kind, it) }
        }
        chatRules(resync = true)
        val permissionGroupIds = permissionGroups.findAll().map { it.value.id }.toSet()
        (
            permissionGroupIds +
                readModels.ids(
                    ReadModelKind.PERMISSION_GROUP,
                )
        ).forEach { permissionGroup(it, resync = true) }
        permissionGroupList()
        punishmentTemplates()
        sessions.allOnline().forEach(permissions::resync)
    }

    /** The templates for the gateway's checks and the in-game list; only queried, so never broadcast. */
    fun punishmentTemplates() =
        writeList(ReadModelKind.PUNISHMENT_TEMPLATE_LIST) {
            ReadModelMessages.punishmentTemplates(punishmentTemplates.findAll().map { it.value })
        }

    /** Every group for the gateway's ListGroups (D-0132); only queried, so never broadcast. */
    private fun groupList() =
        writeList(ReadModelKind.GROUP_LIST) { ReadModelMessages.groupList(groups.findAll().map { it.value }) }

    private fun permissionGroupList() =
        writeList(ReadModelKind.PERMISSION_GROUP_LIST) {
            ReadModelMessages.permissionGroupList(permissionGroups.findAll())
        }

    /** Every change writes the whole list, so a list read before somebody else's change must not come after theirs. */
    private fun writeList(
        kind: ReadModelKind,
        read: () -> Message,
    ) = readModels.keepCurrent(kind, ValkeyKeys.LIST_ID) { read().toByteArray() }

    private fun resyncNpcs(groupId: GroupId) {
        val stored = readModels.get(ReadModelKind.NPCS_BY_GROUP, groupId.value)
        val current = ReadModelMessages.npcs(npcsOf(groupId))
        val write = ReadModelWrite.Replace(stored)
        if (!readModels.write(ReadModelKind.NPCS_BY_GROUP, groupId.value, current.toByteArray(), write)) return
        val before =
            stored
                ?.let(ListNpcsResponse::parseFrom)
                ?.npcsList
                .orEmpty()
                .associateBy { it.npcId }
        current.npcsList.filter { before[it.npcId] != it }.forEach {
            broadcasts.npc(
                it.npcId,
                groupId.value,
                deleted = false,
            )
        }
        (before.keys - current.npcsList.map { it.npcId }.toSet()).forEach {
            broadcasts.npc(
                it,
                groupId.value,
                deleted = true,
            )
        }
    }

    /** The permission system was switched back on: every online player's proxy needs their rank again. */
    private fun resyncOnlinePlayers() {
        sessions.onlinePlayers().forEach(permissions::publish)
    }

    private fun enabledRules() = chatRules.findAll().map { it.value }.filter { it.enabled }

    private fun npcsOf(groupId: GroupId) = npcs.findByGroup(groupId).map { it.value }
}
