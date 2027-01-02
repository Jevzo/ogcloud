package io.ogwars.cloud.examples.lobby.cosmetic

import io.ogwars.cloud.examples.lobby.Hotbar
import io.ogwars.cloud.examples.lobby.Lobby
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.inventory.EquipmentSlot
import java.util.UUID
import java.util.random.RandomGenerator

/** Puts on players what they wear and keeps it moving: trails behind them, balloons above them, pets beside them. */
internal class Dresser(
    private val lobby: Lobby,
    private val catalog: Catalog,
    private val hotbar: Hotbar,
    random: RandomGenerator,
) {
    private val companions = Companions(lobby.plugin)
    private val balloons = Balloons(companions)
    private val pets = Pets(lobby.server, companions)
    private val gadgets = Gadgets(companions, random)
    private val wardrobe = Wardrobe()
    private val closets = mutableMapOf<UUID, Closet>()
    private val trails = mutableMapOf<UUID, Trace>()
    private var tick = 0

    fun closet(player: Player): Closet = closets[player.uniqueId] ?: Closet()

    fun owns(
        player: Player,
        cosmetic: Cosmetic,
    ) = cosmetic.price == 0L || cosmetic.id in closet(player).owned || player.hasPermission("lobby.cosmetics.all")

    fun worn(
        player: Player,
        kind: Kind,
    ): Cosmetic? = closet(player).worn[kind.key]?.let(catalog::get)?.takeIf { it.kind == kind && owns(player, it) }

    fun arrived(player: Player) =
        lobby.quietly(player, lobby.database.run { wardrobe.of(it, player.uniqueId) }) {
            closets[player.uniqueId] = it
            dress(player)
        }

    fun left(player: UUID) {
        undress(player)
        closets -= player
    }

    fun dress(player: Player) = Kind.entries.forEach { dress(player, it, worn(player, it)) }

    /** Of what stands in the world; the rest goes with the inventory. */
    fun undress(player: UUID) {
        trails -= player
        balloons.take(player)
        pets.take(player)
    }

    /** Buys [cosmetic] and puts it on, or goes on with false when the coins do not reach. */
    fun buy(
        player: Player,
        cosmetic: Cosmetic,
        next: (Boolean) -> Unit,
    ) = lobby.then(player, lobby.database.run { wardrobe.buy(it, player.uniqueId, cosmetic) }) { bought ->
        if (bought) {
            val closet = closet(player)
            closets[player.uniqueId] = closet.copy(owned = closet.owned + cosmetic.id)
            wear(player, cosmetic.kind, cosmetic)
        }
        next(bought)
    }

    fun wear(
        player: Player,
        kind: Kind,
        cosmetic: Cosmetic?,
    ) {
        val closet = closet(player)
        val worn = if (cosmetic == null) closet.worn - kind.key else closet.worn + (kind.key to cosmetic.id)
        closets[player.uniqueId] = closet.copy(worn = worn)
        dress(player, kind, cosmetic)
        lobby.then(player, lobby.database.run { wardrobe.wear(it, player.uniqueId, kind, cosmetic) }) {}
    }

    /** Uses the gadget in a player's hand, unless it has to rest. */
    fun useGadget(player: Player) {
        val gadget = worn(player, Kind.GADGETS) ?: return
        val effect = gadget.effect as Effect.Gadget
        val item = gadget.item
        if (player.hasCooldown(item)) return
        player.setCooldown(item, effect.wait.toSeconds().toInt() * Lobby.SECOND.toInt())
        gadgets.use(player, effect.trick)
    }

    /** Every other tick. */
    fun move() {
        tick += STEP
        val players = lobby.server.onlinePlayers
        players.forEach(::leaveTrail)
        balloons.float(players, tick)
        if (tick % PET_STEP == 0) pets.follow(players)
        if (tick % Lobby.SECOND.toInt() == 0) companions.refresh()
    }

    private fun dress(
        player: Player,
        kind: Kind,
        cosmetic: Cosmetic?,
    ) {
        val effect = cosmetic?.effect
        when (kind) {
            Kind.BOOTS -> {
                player.inventory.setItem(EquipmentSlot.FEET, cosmetic?.item)
                trails -= player.uniqueId
                if (effect is Effect.Trail) trails[player.uniqueId] = Trace(effect, player.location)
            }

            Kind.HATS -> {
                player.inventory.setItem(EquipmentSlot.HEAD, cosmetic?.item)
            }

            Kind.BALLOONS -> {
                balloons.take(player.uniqueId)
                if (cosmetic != null) balloons.give(player, cosmetic.item)
            }

            Kind.PETS -> {
                pets.take(player.uniqueId)
                if (effect is Effect.Pet) pets.give(player, effect)
            }

            Kind.GADGETS -> {
                hotbar.gadget(player, cosmetic?.item)
            }
        }
    }

    private fun leaveTrail(player: Player) {
        val trace = trails[player.uniqueId] ?: return
        val now = player.location
        val walked = now.world != trace.last.world || now.distanceSquared(trace.last) > STILL
        trace.last = now
        if (!walked) return
        val trail = trace.trail
        trail.particle
            .builder()
            .location(now.add(0.0, ABOVE_GROUND, 0.0))
            .count(trail.amount)
            .offset(SPREAD, ABOVE_GROUND, SPREAD)
            .speed(0.0)
            .apply { trail.colour?.let(::color) }
            .receivers(player.witnesses())
            .spawn()
    }

    private class Trace(
        val trail: Effect.Trail,
        var last: Location,
    )

    companion object {
        const val STEP = 2
        private const val PET_STEP = 6
        private const val STILL = 0.01
        private const val ABOVE_GROUND = 0.1
        private const val SPREAD = 0.2
    }
}
