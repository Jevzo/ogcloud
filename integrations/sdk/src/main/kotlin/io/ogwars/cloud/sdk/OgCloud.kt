package io.ogwars.cloud.sdk

/**
 * Entry point for plugins and mods: `OgCloud.server()` on game servers, `OgCloud.proxy()` on Velocity. Depend on OgCloud
 * (`depend: [OgCloud]` on Paper, Folia and PandaSpigot, the id `ogcloud` on Velocity, Fabric and NeoForge). Call these
 * from your plugin's enable or later, from a mod once the server has started.
 */
object OgCloud {
    @Volatile
    private var node: OgCloudNode? = null

    /** The server this plugin runs on; fails on a proxy or before OgCloud enabled. */
    @JvmStatic
    fun server(): OgCloudServer =
        node as? OgCloudServer ?: throw IllegalStateException("OgCloud is not running on a server here")

    /** The proxy this plugin runs on; fails on a server or before OgCloud enabled. */
    @JvmStatic
    fun proxy(): OgCloudProxy =
        node as? OgCloudProxy ?: throw IllegalStateException("OgCloud is not running on a proxy here")

    /**
     * Called by OgCloud's own plugin; not for other plugins.
     *
     * @suppress
     */
    @OgCloudInternalApi
    @JvmStatic
    fun install(implementation: OgCloudNode?) {
        node = implementation
    }
}

/**
 * Marks what only OgCloud's own plugins call.
 *
 * @suppress
 */
@RequiresOptIn("Only OgCloud's own plugins call this.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class OgCloudInternalApi
