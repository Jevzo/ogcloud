package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.domain.group.GroupId
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/** Why Kubernetes last refused a group's pod, until it takes one: what its waiting servers end with. */
@Component
class PodRefusals {
    private val reasons = ConcurrentHashMap<GroupId, String>()

    /** Records the refusal and says whether it is a new one, so a repeated one is logged once. */
    fun refused(
        group: GroupId,
        reason: String,
    ): Boolean = reasons.put(group, reason) != reason

    fun taken(group: GroupId) {
        reasons.remove(group)
    }

    fun of(group: GroupId): String? = reasons[group]
}
