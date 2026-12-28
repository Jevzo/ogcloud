package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.moderation.PlayerNote
import io.ogwars.cloud.domain.store.PlayerNoteStore
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
class JdbcPlayerNoteStore(
    private val jdbc: JdbcClient,
) : PlayerNoteStore {
    override fun add(note: PlayerNote) {
        val stored =
            jdbc
                .sql(
                    """
                    insert into player_notes (id, player_uuid, text, written_at, written_by, written_by_name)
                    select :id, uuid, :text, :at, :by, :byName from players where uuid = :player
                    """.trimIndent(),
                ).params(
                    mapOf(
                        "id" to note.id,
                        "player" to note.playerUuid,
                        "text" to note.text,
                        "at" to note.writtenAt.toTimestamp(),
                        "by" to note.writtenBy.actor.toString(),
                        "byName" to note.writtenBy.name,
                    ),
                ).update()
        if (stored == 0) throw NoSuchElementException("Player ${note.playerUuid} was never seen")
    }

    override fun list(
        playerUuid: UUID,
        limit: Int,
    ): List<PlayerNote> =
        jdbc
            .sql("select * from player_notes where player_uuid = ? order by id desc limit ?")
            .param(playerUuid)
            .param(limit)
            .query(NOTE)
            .list()

    override fun writtenBy(author: Actor): List<PlayerNote> =
        jdbc
            .sql("select * from player_notes where written_by = ? order by id desc")
            .param(author.toString())
            .query(NOTE)
            .list()

    override fun delete(
        playerUuid: UUID,
        id: UUID,
    ): Boolean =
        jdbc
            .sql("delete from player_notes where player_uuid = ? and id = ?")
            .param(playerUuid)
            .param(id)
            .update() > 0

    private companion object {
        val NOTE =
            RowMapper { rs, _ ->
                PlayerNote(
                    rs.uuid("id"),
                    rs.uuid("player_uuid"),
                    rs.getString("text"),
                    rs.moderator("written_by"),
                    rs.instant("written_at"),
                )
            }
    }
}
