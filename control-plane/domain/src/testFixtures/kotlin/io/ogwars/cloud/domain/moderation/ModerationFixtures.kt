package io.ogwars.cloud.domain.moderation

import java.util.UUID

fun chatRule(
    name: String = "Insults",
    check: ChatCheck = ChatCheck.Words(listOf("idiot")),
    punishment: RulePunishment? = null,
    enabled: Boolean = true,
) = ChatRule(UUID.randomUUID(), name, enabled, check, punishment)
