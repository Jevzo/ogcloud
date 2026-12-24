package io.ogwars.cloud.velocity

import com.velocitypowered.api.proxy.ProxyServer
import com.viaversion.viaversion.api.Via

/**
 * Tells ViaVersion each backend's native protocol as the backend registers (D-0133). ViaVersion drops the ones the
 * proxy no longer has by itself; dropping one here would refuse a player still connecting to it as outdated. Only built
 * when ViaVersion is installed, so its API classes load only then.
 */
internal class ViaProtocols private constructor() {
    fun register(
        server: String,
        protocol: Int,
    ) {
        if (protocol > 0) Via.proxyPlatform().protocolDetectorService().setProtocolVersion(server, protocol)
    }

    companion object {
        private const val VIAVERSION = "viaversion"

        fun ifInstalled(proxy: ProxyServer): ViaProtocols? =
            if (proxy.pluginManager.isLoaded(VIAVERSION)) ViaProtocols() else null
    }
}
