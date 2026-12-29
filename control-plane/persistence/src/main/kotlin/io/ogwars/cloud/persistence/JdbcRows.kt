package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.punishment.Moderator
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

// Small ResultSet helpers shared by the JdbcClient-based stores.

internal fun ResultSet.uuid(column: String): UUID = getObject(column, UUID::class.java)

internal fun ResultSet.uuidOrNull(column: String): UUID? = getObject(column, UUID::class.java)

internal fun ResultSet.instant(column: String): Instant = getTimestamp(column).toInstant()

internal fun ResultSet.instantOrNull(column: String): Instant? = getTimestamp(column)?.toInstant()

internal fun Instant.toTimestamp(): Timestamp = Timestamp.from(this)

/** Whom [column] names as audit entries do, with what they were called beside it. */
internal fun ResultSet.moderator(column: String) =
    Moderator(Actor.parse(getString(column)), getString("${column}_name"))

/** `abc%` for a `like … escape '\'`, with the caller's own wildcards taken literally. */
internal fun likePrefix(prefix: String) = prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

/** Holds the player's row until the transaction ends, so what is decided about them takes turns. */
internal fun lockPlayer(
    jdbc: JdbcClient,
    uuid: UUID,
) = jdbc
    .sql("select uuid from players where uuid = ? for update")
    .param(uuid)
    .query(UUID::class.java)
    .optional()
    .orElseThrow { NoSuchElementException("Player $uuid was never seen") }

/** For the statements a login waits for (D-0181): read in a query, it holds for the enclosing transaction. */
internal const val ASYNC_COMMIT = "async_commit as materialized (select set_config('synchronous_commit', 'off', true))"

/** Sorts before every UUID, so an ascending first page starts at the first row. */
internal val MIN_ID = UUID(0, 0)

/** Sorts after every UUID, so a descending first page starts at the newest row. */
internal val MAX_ID = UUID(-1L, -1L)
