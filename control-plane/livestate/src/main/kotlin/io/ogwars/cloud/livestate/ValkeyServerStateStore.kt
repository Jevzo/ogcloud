package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.ServerStateStore
import org.slf4j.LoggerFactory
import java.util.UUID

class ValkeyServerStateStore(
    private val valkey: ValkeyConnection,
) : ServerStateStore {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun create(server: Server): Boolean = create(server, alone = false)

    override fun createAlone(server: Server): Boolean = create(server, alone = true)

    private fun create(
        server: Server,
        alone: Boolean,
    ): Boolean =
        valkey.evalLong(
            LuaScripts.CREATE,
            listOf(ValkeyKeys.server(server.id), ValkeyKeys.SERVERS, ValkeyKeys.serversOfGroup(server.groupId)),
            RecordCodec.encode(server),
            ValkeyKeys.SERVER_TTL.millisArg(),
            server.id.toString().utf8(),
            ValkeyKeys.SERVER_PREFIX.utf8(),
            (if (alone) "1" else "0").utf8(),
        ) == 1L

    override fun get(id: UUID): Revisioned<Server>? =
        valkey.readRecords(listOf(ValkeyKeys.server(id))).single()?.let { decode(ValkeyKeys.server(id), it) }

    override fun listAll(): List<Revisioned<Server>> = list(ValkeyKeys.SERVERS)

    override fun listByGroup(groupId: GroupId): List<Revisioned<Server>> = list(ValkeyKeys.serversOfGroup(groupId))

    override fun compareAndSet(
        expectedRevision: Long,
        updated: Server,
    ): Boolean =
        valkey.evalLong(
            LuaScripts.COMPARE_AND_SET,
            listOf(ValkeyKeys.server(updated.id)),
            expectedRevision.toString().utf8(),
            RecordCodec.encode(updated),
            ValkeyKeys.SERVER_TTL.millisArg(),
        ) == 1L

    override fun keepAlive(servers: Collection<Server>) {
        val pending = servers.map { valkey.async().pexpire(ValkeyKeys.server(it.id), ValkeyKeys.SERVER_TTL) }
        pending.forEach { it.get() }
    }

    override fun delete(server: Server) {
        val member = server.id.toString().utf8()
        valkey.sync().del(ValkeyKeys.server(server.id))
        valkey.sync().srem(ValkeyKeys.SERVERS, member)
        valkey.sync().srem(ValkeyKeys.serversOfGroup(server.groupId), member)
    }

    private fun list(setKey: String): List<Revisioned<Server>> {
        val ids = valkey.sync().smembers(setKey).map { it.utf8().storedUuid() }
        val records = valkey.readRecords(ids.map(ValkeyKeys::server))
        // Ids whose record expired are dropped from the index on the way.
        valkey.prune(setKey, ids.zip(records).filter { it.second == null }.map { it.first }, ValkeyKeys::server)
        return ids.zip(records).mapNotNull { (id, record) ->
            val key = ValkeyKeys.server(id)
            record?.let { log.skipUnreadable(key) { decode(key, it) } }
        }
    }

    private fun decode(
        key: String,
        record: Pair<Long, ByteArray>,
    ) = Revisioned(RecordCodec.decodeServer(key, record.second), record.first)
}
