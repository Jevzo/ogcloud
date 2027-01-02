package io.ogwars.cloud.examples.lobby.cosmetic

import io.ogwars.cloud.examples.lobby.Config
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Registry
import org.bukkit.entity.EntityType
import org.bukkit.entity.Mob
import org.bukkit.inventory.ItemStack
import java.time.Duration

/** The kinds of cosmetics, of each of which a player wears one; the name of each is its part of the config. */
internal enum class Kind(
    val icon: Material,
) {
    BOOTS(Material.LEATHER_BOOTS),
    BALLOONS(Material.LEAD),
    PETS(Material.BONE),
    HATS(Material.GOLDEN_HELMET),
    GADGETS(Material.FIREWORK_ROCKET),
    ;

    val key = name.lowercase()
}

/** Something to buy for coins. [id] is unique in the whole catalog, as `boots.frost`. */
internal class Cosmetic(
    val id: String,
    val kind: Kind,
    private val look: ItemStack,
    val price: Long,
    val effect: Effect,
) {
    val item: ItemStack get() = look.clone()
}

/** What a cosmetic does while somebody wears it. */
internal sealed interface Effect {
    /** Worn on the head. */
    data object Hat : Effect

    /** Worn on the feet, with particles behind whoever walks in them. */
    class Trail(
        val particle: Particle,
        val amount: Int,
        val colour: Color?,
    ) : Effect

    /** The item floats above the shoulder, on a lead. */
    data object Balloon : Effect

    /** Walks along. */
    class Pet(
        val type: Class<out Mob>,
        val baby: Boolean,
    ) : Effect

    /** Something to use, again after [wait]. */
    class Gadget(
        val trick: Trick,
        val wait: Duration,
    ) : Effect
}

internal enum class Trick {
    SNOWBALL,
    FIREWORK,
    CONFETTI,
}

/** Every cosmetic of the config, by kind and in its order. */
internal class Catalog(
    config: Config,
) {
    private val all =
        Kind.entries.flatMap { kind ->
            config.parts(kind.key).map { (name, part) -> read(kind, name, part) }
        }
    private val byId = all.associateBy(Cosmetic::id)

    val kinds: List<Kind> = all.map(Cosmetic::kind).distinct()

    operator fun get(kind: Kind): List<Cosmetic> = all.filter { it.kind == kind }

    /** Null for one that is no longer in the config. */
    operator fun get(id: String): Cosmetic? = byId[id]

    private fun read(
        kind: Kind,
        name: String,
        part: Config,
    ) = Cosmetic(
        "${kind.key}.$name",
        kind,
        part.item(),
        part.number("price", 0..Int.MAX_VALUE).toLong(),
        when (kind) {
            Kind.BOOTS -> trail(part)
            Kind.BALLOONS -> Effect.Balloon
            Kind.PETS -> pet(part)
            Kind.HATS -> Effect.Hat
            Kind.GADGETS -> gadget(part)
        },
    )

    private fun trail(part: Config): Effect {
        val particle = part.known("particle", Registry.PARTICLE_TYPE)
        val colour = if (part.has("colour")) part.number("colour", 0..WHITE) else null
        when (particle.dataType) {
            Void::class.java -> if (colour != null) part.wrong("colour", "does nothing for this particle")
            Particle.DustOptions::class.java -> if (colour == null) part.wrong("colour", "is missing for dust")
            else -> part.wrong("particle", "needs more than a colour")
        }
        return Effect.Trail(
            particle,
            part.number("amount-of-particles", 1..MOST_PARTICLES, 1),
            colour?.let(Color::fromRGB),
        )
    }

    private fun pet(part: Config): Effect {
        val type: EntityType = part.known("pet", Registry.ENTITY_TYPE)
        val mob =
            type.entityClass?.takeIf(Mob::class.java::isAssignableFrom)
                ?: part.wrong("pet", "must be a creature that can walk along")
        return Effect.Pet(mob.asSubclass(Mob::class.java), part.switch("baby", true))
    }

    private fun gadget(part: Config) =
        Effect.Gadget(
            part.one("trick", Trick.entries.toTypedArray()),
            Duration.ofSeconds(part.number("wait", 1..LONGEST_WAIT, DEFAULT_WAIT).toLong()),
        )

    private companion object {
        const val WHITE = 0xFFFFFF
        const val MOST_PARTICLES = 20
        const val LONGEST_WAIT = 3_600
        const val DEFAULT_WAIT = 5
    }
}
