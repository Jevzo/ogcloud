package io.ogwars.cloud.domain.audit

import java.time.Instant
import java.util.UUID

data class AuditEntry(
    val id: UUID,
    val occurredAt: Instant,
    val actor: Actor,
    val action: String,
    val targetType: String,
    val targetId: String,
    /** What the target does not say, such as the changed fields or the command that was run (D-0330). */
    val metadata: Map<String, String> = emptyMap(),
)
