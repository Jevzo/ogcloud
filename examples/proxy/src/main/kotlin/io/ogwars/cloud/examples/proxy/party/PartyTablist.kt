package io.ogwars.cloud.examples.proxy.party

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.proxy.Hub
import com.velocitypowered.api.proxy.Player
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Marks the members of a party in each other's tablist, where nobody else sees it. */
internal class PartyTablist(
    private val hub: Hub,
) {
    /** The others in the party of every player here who has one. */
    private val mates = ConcurrentHashMap<UUID, List<Person>>()

    /** Whose names each player here sees changed. */
    private val marked = ConcurrentHashMap<UUID, Set<UUID>>()

    /** Reads the parties of [players] who are here again. */
    fun reload(players: Collection<UUID>) {
        val here = players.filter { hub.proxy.getPlayer(it).isPresent }
        if (here.isEmpty()) return
        hub.database.run { hub.parties.mates(it, here) }.whenComplete { found, error ->
            if (error != null) {
                log.log(System.Logger.Level.WARNING, "Could not read who is in a party", error)
            } else {
                here.forEach { if (it in found) mates[it] = found.getValue(it) else mates -= it }
            }
        }
    }

    fun left(player: UUID) {
        mates -= player
        marked -= player
    }

    /** Every second, since a server sends its tablist anew whenever it likes to. */
    fun refresh() {
        (mates.keys + marked.keys).forEach { id ->
            val viewer = hub.proxy.getPlayer(id).orElse(null)
            if (viewer == null) left(id) else refresh(viewer)
        }
    }

    private fun refresh(viewer: Player) {
        val now = mates[viewer.uniqueId].orEmpty()
        now.forEach { mate ->
            hub.names.inTablist(mate.id, mate.name).thenAccept { name ->
                mark(viewer, mate.id, hub.texts.of("party.tablist", "player" to name))
            }
        }
        val ids = now.mapTo(HashSet(), Person::id)
        marked.put(viewer.uniqueId, ids)?.minus(ids)?.forEach { mark(viewer, it, null) }
        if (ids.isEmpty()) marked -= viewer.uniqueId
    }

    private fun mark(
        viewer: Player,
        mate: UUID,
        name: Component?,
    ) {
        viewer.tabList.getEntry(mate).ifPresent { entry ->
            if (entry.displayNameComponent.orElse(null) != name) entry.setDisplayName(name)
        }
    }

    private companion object {
        val log: System.Logger = System.getLogger(PartyTablist::class.java.name)
    }
}
