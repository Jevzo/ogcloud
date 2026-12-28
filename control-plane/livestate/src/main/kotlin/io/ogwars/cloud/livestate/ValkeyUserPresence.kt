package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.store.UserPresence
import io.lettuce.core.SetArgs
import java.util.UUID

class ValkeyUserPresence(
    private val valkey: ValkeyConnection,
) : UserPresence {
    override fun seen(userId: UUID) {
        valkey.sync().set(ValkeyKeys.userSeen(userId), PRESENT, SetArgs.Builder.px(ValkeyKeys.USER_SEEN_TTL))
    }

    override fun isAround(userId: UUID): Boolean = valkey.sync().exists(ValkeyKeys.userSeen(userId)) > 0

    private companion object {
        val PRESENT = "1".utf8()
    }
}
