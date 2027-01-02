package io.ogwars.cloud.examples.core.data

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Runs [sql], with [values] in place of its question marks, and returns how many rows it touched. A collection stands for
 * ids, an array for texts.
 */
fun Connection.update(
    sql: String,
    vararg values: Any?,
): Int = prepareStatement(sql).use { it.fill(values).executeUpdate() }

/** Every row [sql] finds, as [read] makes them out. */
fun <T> Connection.query(
    sql: String,
    vararg values: Any?,
    read: ResultSet.() -> T,
): List<T> =
    prepareStatement(sql).use { statement ->
        statement.fill(values).executeQuery().use { rows ->
            buildList { while (rows.next()) add(rows.read()) }
        }
    }

private fun PreparedStatement.fill(values: Array<out Any?>): PreparedStatement {
    values.forEachIndexed { index, value ->
        when (value) {
            is Instant -> setObject(index + 1, value.atOffset(ZoneOffset.UTC))
            is Collection<*> -> setArray(index + 1, connection.createArrayOf("uuid", value.toTypedArray()))
            is Array<*> -> setArray(index + 1, connection.createArrayOf("text", value))
            else -> setObject(index + 1, value)
        }
    }
    return this
}

fun ResultSet.uuid(column: String): UUID = getObject(column, UUID::class.java)

fun ResultSet.instant(column: String): Instant = getObject(column, OffsetDateTime::class.java).toInstant()
