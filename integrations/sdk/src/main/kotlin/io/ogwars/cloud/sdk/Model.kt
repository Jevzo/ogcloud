package io.ogwars.cloud.sdk

import java.util.Optional
import java.util.UUID

interface ServerInfo {
    val serverId: String

    /** Short and readable, such as bedwars-7cd2c8; the dashboard and the commands in game call the server by it. */
    val displayName: String
    val groupId: String
    val groupType: GroupType

    /** The runtime profile, e.g. paper-26.3. */
    val profileId: String
    val state: ServerState
    val gameState: GameState
    val host: String
    val port: Int
    val players: Int
    val maxPlayers: Int

    /** Players without the bypass permission cannot join while the group is in maintenance. */
    val groupMaintenance: Boolean
}

/** What the network's owner set up for everybody of this rank. The texts are in OgCloud's tag format, as `<gold>VIP`. */
interface PlayerRank {
    val id: String
    val name: String

    /** Heavier ranks stand higher in the tablist. */
    val weight: Int

    /** In front of the name in chat; may be empty. */
    val chatPrefix: String

    /** In front of the name in the tablist; may be empty. */
    val tabPrefix: String

    /** The name with its colours, which stands in it as `{name}`; empty when the rank does not change it. */
    val nameFormat: String
}

interface PlayerLocation {
    val player: UUID
    val name: String
    val proxyId: String

    /** Empty until the player reached a server. */
    val serverId: Optional<String>
}
