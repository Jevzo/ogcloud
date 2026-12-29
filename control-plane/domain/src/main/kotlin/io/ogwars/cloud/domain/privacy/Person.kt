package io.ogwars.cloud.domain.privacy

import java.time.Instant

/** Somebody as what is stored names them. */
data class Person(
    val identifier: String,
    val names: List<UsedName> = emptyList(),
    /** Players write about each other; in their chat the name of a dashboard user means nobody. */
    val plays: Boolean = true,
) {
    constructor(identifier: String, names: Set<String>) : this(identifier, names.map { UsedName(it) })
}

/** A name while it is somebody's: whoever writes it before [from] or from [until] on means somebody else. */
data class UsedName(
    val name: String,
    val from: Instant? = null,
    val until: Instant? = null,
) {
    fun wasTheirs(at: Instant): Boolean = (from == null || from <= at) && (until == null || at < until)

    companion object {
        /** What somebody was called since [first], one name after the other: the [former] ones, then [current]. */
        fun inTurn(
            first: Instant,
            former: Collection<FormerName>,
            current: String,
        ): List<UsedName> {
            var from = first
            val given =
                former.sortedBy(FormerName::usedUntil).map { (name, until) ->
                    UsedName(name, from, until).also { from = until }
                }
            return given + UsedName(current, from)
        }
    }
}

/** A name somebody gave up. */
data class FormerName(
    val name: String,
    val usedUntil: Instant,
)
