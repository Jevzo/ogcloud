package io.ogwars.cloud.examples.lobby.world

import com.destroystokyo.paper.event.block.BlockDestroyEvent
import io.papermc.paper.event.block.BlockPreDispenseEvent
import io.papermc.paper.event.block.DragonEggFormEvent
import io.papermc.paper.event.block.PlayerShearBlockEvent
import io.papermc.paper.event.block.VaultChangeStateEvent
import io.papermc.paper.event.entity.EntityBreakEvent
import io.papermc.paper.event.entity.EntityCompostItemEvent
import io.papermc.paper.event.player.PlayerFlowerPotManipulateEvent
import io.papermc.paper.event.player.PlayerInsertLecternBookEvent
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent
import io.papermc.paper.event.player.PlayerNameEntityEvent
import io.papermc.paper.event.player.PlayerOpenSignEvent
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockDamageEvent
import org.bukkit.event.block.BlockDispenseEvent
import org.bukkit.event.block.BlockDispenseLootEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockFadeEvent
import org.bukkit.event.block.BlockFertilizeEvent
import org.bukkit.event.block.BlockFormEvent
import org.bukkit.event.block.BlockFromToEvent
import org.bukkit.event.block.BlockGrowEvent
import org.bukkit.event.block.BlockIgniteEvent
import org.bukkit.event.block.BlockPhysicsEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.BlockShearEntityEvent
import org.bukkit.event.block.BlockSpreadEvent
import org.bukkit.event.block.CauldronLevelChangeEvent
import org.bukkit.event.block.CrafterCraftEvent
import org.bukkit.event.block.FluidLevelChangeEvent
import org.bukkit.event.block.LeavesDecayEvent
import org.bukkit.event.block.MoistureChangeEvent
import org.bukkit.event.block.SculkBloomEvent
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.block.SpongeAbsorbEvent
import org.bukkit.event.block.TNTPrimeEvent
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.entity.EntityInteractEvent
import org.bukkit.event.entity.EntityMountEvent
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.EntityPlaceEvent
import org.bukkit.event.entity.EntityUnleashEvent
import org.bukkit.event.entity.ExplosionPrimeEvent
import org.bukkit.event.entity.FoodLevelChangeEvent
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.event.entity.PlayerLeashEntityEvent
import org.bukkit.event.hanging.HangingBreakByEntityEvent
import org.bukkit.event.hanging.HangingBreakEvent
import org.bukkit.event.hanging.HangingPlaceEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.player.PlayerArmorStandManipulateEvent
import org.bukkit.event.player.PlayerBedEnterEvent
import org.bukkit.event.player.PlayerBucketEmptyEvent
import org.bukkit.event.player.PlayerBucketEntityEvent
import org.bukkit.event.player.PlayerBucketFillEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerEvent
import org.bukkit.event.player.PlayerFishEvent
import org.bukkit.event.player.PlayerHarvestBlockEvent
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemConsumeEvent
import org.bukkit.event.player.PlayerPortalEvent
import org.bukkit.event.player.PlayerShearEntityEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.event.player.PlayerTakeLecternBookEvent
import org.bukkit.event.player.PlayerUnleashEntityEvent
import org.bukkit.event.raid.RaidTriggerEvent
import org.bukkit.event.vehicle.VehicleDamageEvent
import org.bukkit.event.vehicle.VehicleDestroyEvent
import org.bukkit.event.vehicle.VehicleEnterEvent
import org.bukkit.event.weather.LightningStrikeEvent
import org.bukkit.event.weather.ThunderChangeEvent
import org.bukkit.event.weather.WeatherChangeEvent
import org.bukkit.event.world.PortalCreateEvent
import org.bukkit.event.world.StructureGrowEvent
import org.bukkit.plugin.Plugin

/** Keeps the map as it is: whatever would change it is refused, whoever or whatever does it, unless a builder does. */
internal class Protection(
    private val builders: Builders,
) : Listener {
    /** Whether players may walk into houses. A door changes no other block, and closes as it opened. */
    var opensDoors = false

    fun register(plugin: Plugin) {
        EVENTS.forEach { kind ->
            // The last to have a say, so that no other plugin allows it again.
            plugin.server.pluginManager.registerEvent(kind, this, EventPriority.HIGHEST, { _, event ->
                if (kind.isInstance(event)) judge(event)
            }, plugin)
        }
    }

    fun judge(event: Event) {
        if (!allowed(event)) (event as Cancellable).isCancelled = true
    }

    private fun allowed(event: Event): Boolean =
        when (event) {
            is WeatherChangeEvent -> !event.toWeatherState()

            is ThunderChangeEvent -> !event.toThunderState()

            is CreatureSpawnEvent -> event.spawnReason in SUMMONED

            is PlayerInteractEvent -> opensDoor(event) || cause(event) in builders

            is BlockPhysicsEvent -> opensDoors && event.block.isDoor()

            // Its other half follows.
            is EntityDamageEvent -> event.entity !is Player && (event.cause in REMOVED || cause(event) in builders)

            else -> cause(event) in builders
        }

    private fun opensDoor(event: PlayerInteractEvent) =
        opensDoors && event.action == Action.RIGHT_CLICK_BLOCK && event.clickedBlock?.isDoor() == true

    private fun Block.isDoor() = Tag.MOB_INTERACTABLE_DOORS.isTagged(type)

    /** Who is behind it, if anybody is. */
    private fun cause(event: Event): Entity? =
        when (event) {
            is PlayerEvent -> event.player
            is BlockBreakEvent -> event.player
            is BlockPlaceEvent -> event.player
            is BlockDamageEvent -> event.player
            is BlockFertilizeEvent -> event.player
            is BlockIgniteEvent -> event.player
            is CauldronLevelChangeEvent -> event.entity
            is SignChangeEvent -> event.player
            is TNTPrimeEvent -> event.primingEntity
            is StructureGrowEvent -> event.player
            is HangingPlaceEvent -> event.player
            is HangingBreakByEntityEvent -> event.remover
            is EntityDamageByEntityEvent -> shooter(event.damager)
            is EntityPlaceEvent -> event.player
            is PlayerLeashEntityEvent -> event.player
            is VehicleDamageEvent -> event.attacker?.let(::shooter)
            is VehicleDestroyEvent -> event.attacker?.let(::shooter)
            is VehicleEnterEvent -> event.entered
            is InventoryClickEvent -> event.whoClicked
            is InventoryDragEvent -> event.whoClicked
            is EntityEvent -> event.entity
            else -> null
        }

    private fun shooter(entity: Entity): Entity? = (entity as? Projectile)?.shooter as? Entity ?: entity

    companion object {
        /** A plugin's creatures, such as pets, and those of an admin's command. */
        private val SUMMONED =
            setOf(CreatureSpawnEvent.SpawnReason.CUSTOM, CreatureSpawnEvent.SpawnReason.COMMAND)

        /** What `/kill` removes, and what fell out of the world. */
        private val REMOVED = setOf(EntityDamageEvent.DamageCause.KILL, EntityDamageEvent.DamageCause.VOID)

        /** Everything that changes blocks or what stands between them, and what players could do to each other. */
        val EVENTS: List<Class<out Event>> =
            listOf(
                BlockBreakEvent::class.java,
                BlockBurnEvent::class.java,
                BlockDamageEvent::class.java,
                BlockDestroyEvent::class.java,
                BlockDispenseEvent::class.java,
                BlockDispenseLootEvent::class.java,
                BlockExplodeEvent::class.java,
                BlockFadeEvent::class.java,
                BlockFertilizeEvent::class.java,
                BlockFormEvent::class.java,
                BlockFromToEvent::class.java,
                BlockGrowEvent::class.java,
                BlockIgniteEvent::class.java,
                BlockPhysicsEvent::class.java,
                BlockPistonExtendEvent::class.java,
                BlockPistonRetractEvent::class.java,
                BlockPlaceEvent::class.java,
                BlockPreDispenseEvent::class.java,
                BlockShearEntityEvent::class.java,
                BlockSpreadEvent::class.java,
                CauldronLevelChangeEvent::class.java,
                CrafterCraftEvent::class.java,
                CreatureSpawnEvent::class.java,
                DragonEggFormEvent::class.java,
                EntityBreakEvent::class.java,
                EntityChangeBlockEvent::class.java,
                EntityCompostItemEvent::class.java,
                EntityDamageEvent::class.java,
                EntityExplodeEvent::class.java,
                EntityInteractEvent::class.java,
                EntityMountEvent::class.java,
                EntityPickupItemEvent::class.java,
                EntityPlaceEvent::class.java,
                EntityUnleashEvent::class.java,
                ExplosionPrimeEvent::class.java,
                FluidLevelChangeEvent::class.java,
                FoodLevelChangeEvent::class.java,
                HangingBreakEvent::class.java,
                HangingPlaceEvent::class.java,
                InventoryClickEvent::class.java,
                InventoryDragEvent::class.java,
                InventoryMoveItemEvent::class.java,
                ItemSpawnEvent::class.java,
                LeavesDecayEvent::class.java,
                LightningStrikeEvent::class.java,
                MoistureChangeEvent::class.java,
                PlayerArmorStandManipulateEvent::class.java,
                PlayerBedEnterEvent::class.java,
                PlayerBucketEmptyEvent::class.java,
                PlayerBucketEntityEvent::class.java,
                PlayerBucketFillEvent::class.java,
                PlayerDropItemEvent::class.java,
                PlayerFishEvent::class.java,
                PlayerFlowerPotManipulateEvent::class.java,
                PlayerHarvestBlockEvent::class.java,
                PlayerInsertLecternBookEvent::class.java,
                PlayerInteractAtEntityEvent::class.java,
                PlayerInteractEntityEvent::class.java,
                PlayerInteractEvent::class.java,
                PlayerItemConsumeEvent::class.java,
                PlayerItemFrameChangeEvent::class.java,
                PlayerLeashEntityEvent::class.java,
                PlayerNameEntityEvent::class.java,
                PlayerOpenSignEvent::class.java,
                PlayerPortalEvent::class.java,
                PlayerShearBlockEvent::class.java,
                PlayerShearEntityEvent::class.java,
                PlayerSwapHandItemsEvent::class.java,
                PlayerTakeLecternBookEvent::class.java,
                PlayerUnleashEntityEvent::class.java,
                PortalCreateEvent::class.java,
                RaidTriggerEvent::class.java,
                SculkBloomEvent::class.java,
                SignChangeEvent::class.java,
                SpongeAbsorbEvent::class.java,
                StructureGrowEvent::class.java,
                ThunderChangeEvent::class.java,
                TNTPrimeEvent::class.java,
                VaultChangeStateEvent::class.java,
                VehicleDamageEvent::class.java,
                VehicleDestroyEvent::class.java,
                VehicleEnterEvent::class.java,
                WeatherChangeEvent::class.java,
            )
    }
}
