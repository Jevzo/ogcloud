package io.ogwars.cloud.domain.privacy

import java.time.Instant

/** Somebody as what is stored names them. */
data class Person(
    val identifier: String,
    /** What they are called now. */
    val names: Set<String> = emptySet(),
    val formerNames: List<FormerName> = emptyList(),
)

/** A name somebody gave up; whoever writes it from [usedUntil] on means somebody else. */
data class FormerName(
    val name: String,
    val usedUntil: Instant,
)
