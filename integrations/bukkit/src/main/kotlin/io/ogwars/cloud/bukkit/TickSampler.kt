package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.runtime.TickWindow
import com.destroystokyo.paper.event.server.ServerTickEndEvent
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin

/** A server's tick rate and time per tick, for heartbeats. */
interface TickSource {
    /** Whether the server has ticked, so that players can join. */
    val started: Boolean

    fun tps(): Double

    fun mspt(): Double

    /** Starts measuring for [plugin]; the server stops whatever it registered when the plugin is disabled. */
    fun start(plugin: Plugin)
}

/** Paper and PandaSpigot fire [ServerTickEndEvent] for their one main thread, so one window serves both. */
class TickSampler(
    private val window: TickWindow = TickWindow(),
) : Listener,
    TickSource {
    override fun start(plugin: Plugin) = plugin.server.pluginManager.registerEvents(this, plugin)

    @EventHandler(priority = EventPriority.MONITOR)
    fun onTickEnd(event: ServerTickEndEvent) = window.record(event.tickDuration)

    override val started get() = window.started

    override fun tps() = window.tps()

    override fun mspt() = window.mspt()
}
