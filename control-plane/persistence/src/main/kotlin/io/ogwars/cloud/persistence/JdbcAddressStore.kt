package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.JoinedAddress
import io.ogwars.cloud.domain.store.Sharing
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.HexFormat
import java.util.UUID

@Repository
class JdbcAddressStore(
    private val jdbc: JdbcClient,
) : AddressStore {
    // Logins wait for this one too, so its commit does not wait for the disk (D-0181).
    override fun record(
        playerUuid: UUID,
        fingerprint: ByteArray,
        at: Instant,
    ) {
        jdbc
            .sql(
                """
                with $ASYNC_COMMIT
                insert into player_addresses (player_uuid, fingerprint, joined_at)
                select uuid, :fingerprint, :at from players, async_commit where uuid = :player
                on conflict (player_uuid, fingerprint) do update set joined_at = excluded.joined_at
                """.trimIndent(),
            ).param("player", playerUuid)
            .param("fingerprint", fingerprint)
            .param("at", at.toTimestamp())
            .update()
    }

    override fun of(playerUuid: UUID): List<JoinedAddress> =
        jdbc
            .sql("select fingerprint, joined_at from player_addresses where player_uuid = ? order by joined_at desc")
            .param(playerUuid)
            .query { rs, _ ->
                JoinedAddress(HexFormat.of().formatHex(rs.getBytes("fingerprint")), rs.instant("joined_at"))
            }.list()

    override fun sharing(
        playerUuid: UUID,
        maxAccounts: Int,
    ): List<Sharing> =
        jdbc
            .sql(
                """
                select pl.uuid, pl.name, max(other.joined_at) as joined_at
                from player_addresses mine
                join player_addresses other
                    on other.fingerprint = mine.fingerprint and other.player_uuid <> mine.player_uuid
                join players pl on pl.uuid = other.player_uuid
                where mine.player_uuid = :player and
                    (select count(*) from player_addresses every where every.fingerprint = mine.fingerprint) <= :most
                group by pl.uuid, pl.name order by joined_at desc, pl.uuid
                """.trimIndent(),
            ).param("player", playerUuid)
            .param("most", maxAccounts)
            .query { rs, _ -> Sharing(rs.uuid("uuid"), rs.getString("name"), rs.instant("joined_at")) }
            .list()
}
