package io.ogwars.cloud.examples.proxy.party

import io.ogwars.cloud.examples.api.Party
import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.party.Parting
import io.ogwars.cloud.examples.proxy.Hub
import java.util.UUID

/** Tells the members of a party what happens in it, and every proxy that it is not what it was. */
internal class PartyNews(
    private val hub: Hub,
) {
    fun tell(
        members: Collection<UUID>,
        key: String,
        about: Person,
        vararg values: Pair<String, Any>,
    ) {
        hub.names.of(about).thenAccept { hub.voice.say(members, key, "player" to it, *values) }
    }

    fun changed(party: Party) = hub.signals.partyChanged(party.ids)

    /** Somebody is gone, for the reason that [key] gives those who stay. */
    fun parted(
        parting: Parting,
        key: String,
    ) {
        changed(parting.before)
        val after = parting.after ?: return
        tell(after.ids, key, parting.gone)
        if (after.owner != parting.before.owner) owns(after)
    }

    /** Everybody hears whose party it is now. */
    fun owns(party: Party) = tell(party.ids, "party.owner", party.members.first { it.id == party.owner })
}

internal val Party.ids get() = members.map(Person::id)
