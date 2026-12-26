package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.UnsavedWorldStore
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Tells the dashboard of STATIC servers that ended without saving their files. The files stay on the group's volume,
 * which takes no other template until a push has saved them (D-0320).
 */
@Component
class UnsavedWorlds(
    private val unsaved: UnsavedWorldStore,
    private val events: ServerEvents,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** A pod is seen ending several times; each server is reported once. */
    fun ended(
        groupId: GroupId,
        serverId: UUID,
        reason: String,
    ) {
        if (!unsaved.mark(groupId, serverId)) return
        log.warn("Server {} of group {} ended without saving its files: {}", serverId, groupId, reason)
        events.saveFailed(groupId, serverId, reason)
    }
}
