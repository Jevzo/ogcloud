package io.ogwars.cloud.livestate

import io.ogwars.cloud.contracts.events.v1.SaidLine
import io.ogwars.cloud.contracts.internal.v1.RememberedLine
import io.ogwars.cloud.contracts.internal.v1.ServerRecord
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.overview.GroupLoad
import io.ogwars.cloud.domain.overview.LoadSample
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerVitals
import io.ogwars.cloud.domain.session.PlayerSession
import java.util.UUID
import io.ogwars.cloud.contracts.internal.v1.GroupLoad as GroupLoadRecord
import io.ogwars.cloud.contracts.internal.v1.LoadSample as LoadSampleRecord
import io.ogwars.cloud.contracts.internal.v1.PlayerSession as PlayerSessionRecord
import io.ogwars.cloud.contracts.internal.v1.ServerVitals as ServerVitalsRecord

/** Maps domain objects to the Protobuf records shared with the Go gateway. */
internal object RecordCodec {
    fun encode(server: Server): ByteArray =
        ServerRecord
            .newBuilder()
            .setServerId(server.id.toString())
            .setGroupId(server.groupId.value)
            .setGroupType(server.groupType.toProto())
            .setProfileId(server.profileId)
            .setState(server.state.toProto())
            .setStateSince(server.stateSince.toTimestamp())
            .setGameState(server.gameState.toProto())
            .setHost(server.host.orEmpty())
            .setPort(server.port ?: 0)
            .setPlayers(server.players)
            .setMaxPlayers(server.maxPlayers)
            .setDisplayName(server.displayName)
            .setScaledDown(server.scaledDown)
            .apply { server.gameStateAt?.let { setGameStateAt(it.toTimestamp()) } }
            .apply { server.startedAt?.let { setStartedAt(it.toTimestamp()) } }
            .apply { server.lastHeartbeatAt?.let { setLastHeartbeatAt(it.toTimestamp()) } }
            .apply { server.vitals?.let { setVitals(it.toRecord()) } }
            .build()
            .toByteArray()

    fun decodeServer(
        key: String,
        bytes: ByteArray,
    ): Server =
        decoding(key) {
            val record = ServerRecord.parseFrom(bytes)
            Server(
                id = record.serverId.storedUuid(),
                groupId = GroupId(record.groupId),
                groupType = record.groupType.toDomain(),
                profileId = record.profileId,
                state = record.state.toDomain(),
                stateSince = record.stateSince.toInstant(),
                players = record.players,
                maxPlayers = record.maxPlayers,
                gameState = record.gameState.toDomain(),
                gameStateAt = if (record.hasGameStateAt()) record.gameStateAt.toInstant() else null,
                scaledDown = record.scaledDown,
                startedAt = if (record.hasStartedAt()) record.startedAt.toInstant() else null,
                lastHeartbeatAt = if (record.hasLastHeartbeatAt()) record.lastHeartbeatAt.toInstant() else null,
                host = record.host.ifEmpty { null },
                port = record.port.takeIf { it != 0 },
                vitals = if (record.hasVitals()) record.vitals.toDomain() else null,
            )
        }

    private fun ServerVitals.toRecord(): ServerVitalsRecord =
        ServerVitalsRecord
            .newBuilder()
            .setMemoryUsedBytes(memoryUsedBytes)
            .setMemoryMaxBytes(memoryMaxBytes)
            .apply { ticksPerSecond?.let { setTps(it) } }
            .apply { millisPerTick?.let { setMspt(it) } }
            .build()

    private fun ServerVitalsRecord.toDomain() =
        ServerVitals(
            if (hasTps()) tps else null,
            if (hasMspt()) mspt else null,
            memoryUsedBytes,
            memoryMaxBytes,
        )

    fun encode(session: PlayerSession): ByteArray =
        PlayerSessionRecord
            .newBuilder()
            .setPlayerUuid(session.playerUuid.toString())
            .setPlayerName(session.playerName)
            .setProxyId(session.proxyId.toString())
            .setServerId(session.serverId?.toString().orEmpty())
            .setPermissionGroupId(session.permissionGroupId)
            .setRankVersion(session.rankVersion)
            .setConnectedAt(session.connectedAt.toTimestamp())
            .apply { session.serverSince?.let { setServerSince(it.toTimestamp()) } }
            .addAllReplacedProxyIds(session.replacedProxyIds.map(UUID::toString))
            .build()
            .toByteArray()

    fun decodeSession(
        key: String,
        bytes: ByteArray,
    ): PlayerSession =
        decoding(key) {
            val record = PlayerSessionRecord.parseFrom(bytes)
            PlayerSession(
                playerUuid = record.playerUuid.storedUuid(),
                playerName = record.playerName,
                proxyId = record.proxyId.storedUuid(),
                serverId = record.serverId.ifEmpty { null }?.let(UUID::fromString),
                permissionGroupId = record.permissionGroupId,
                rankVersion = record.rankVersion,
                connectedAt = record.connectedAt.toInstant(),
                serverSince = if (record.hasServerSince()) record.serverSince.toInstant() else null,
                replacedProxyIds = record.replacedProxyIdsList.map { it.storedUuid() }.toSet(),
            )
        }

    fun encode(sample: LoadSample): ByteArray =
        LoadSampleRecord
            .newBuilder()
            .setAt(sample.at.toTimestamp())
            .setPlayers(sample.players)
            .addAllGroups(
                sample.groups.map { (groupId, load) ->
                    GroupLoadRecord
                        .newBuilder()
                        .setGroupId(groupId.value)
                        .setRunning(load.running)
                        .setPending(load.pending)
                        .setPlayers(load.players)
                        .build()
                },
            ).build()
            .toByteArray()

    fun decodeLoadSample(
        key: String,
        bytes: ByteArray,
    ): LoadSample =
        decoding(key) {
            val record = LoadSampleRecord.parseFrom(bytes)
            LoadSample(
                at = record.at.toInstant(),
                players = record.players,
                groups =
                    record.groupsList.associate {
                        GroupId(it.groupId) to
                            GroupLoad(running = it.running, pending = it.pending, players = it.players)
                    },
            )
        }

    fun encode(line: ChatLine): ByteArray =
        RememberedLine
            .newBuilder()
            .setId(line.id.toString())
            .setServerName(line.serverName)
            .setSaid(
                SaidLine
                    .newBuilder()
                    .setPlayerUuid(line.playerUuid.toString())
                    .setPlayerName(line.playerName)
                    .setRecipientName(line.recipientName.orEmpty())
                    .setText(line.text)
                    .setSaidAt(line.saidAt.toTimestamp()),
            ).build()
            .toByteArray()

    fun decodeChatLine(
        key: String,
        bytes: ByteArray,
    ): ChatLine =
        decoding(key) {
            val record = RememberedLine.parseFrom(bytes)
            ChatLine(
                id = record.id.storedUuid(),
                serverName = record.serverName,
                playerUuid = record.said.playerUuid.storedUuid(),
                playerName = record.said.playerName,
                recipientName = record.said.recipientName.ifEmpty { null },
                text = record.said.text,
                saidAt = record.said.saidAt.toInstant(),
            )
        }

    private inline fun <T> decoding(
        key: String,
        decode: () -> T,
    ): T =
        try {
            decode()
        } catch (e: Exception) {
            throw IllegalStateException("Unreadable record at $key", e)
        }
}
