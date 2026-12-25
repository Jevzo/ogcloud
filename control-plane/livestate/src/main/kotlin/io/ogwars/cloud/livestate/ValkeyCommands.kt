package io.ogwars.cloud.livestate

import io.lettuce.core.ScriptOutputType
import org.slf4j.Logger
import java.time.Duration
import java.util.UUID

internal fun String.utf8(): ByteArray = toByteArray(Charsets.UTF_8)

internal fun ByteArray.utf8(): String = toString(Charsets.UTF_8)

internal fun Duration.millisArg(): ByteArray = toMillis().toString().utf8()

/** An id read back from Valkey; a malformed one is corrupt state, not a caller's mistake. */
internal fun String.storedUuid(): UUID =
    try {
        UUID.fromString(this)
    } catch (e: IllegalArgumentException) {
        throw IllegalStateException("Corrupt id '$this' in Valkey", e)
    }

/** Runs a script that returns an integer. */
internal fun ValkeyConnection.evalLong(
    script: String,
    keys: List<String>,
    vararg args: ByteArray,
): Long = sync().eval<Long>(script.trimIndent(), ScriptOutputType.INTEGER, keys.toTypedArray(), *args)

/** Runs a script that returns a record's data, null when it returns false. */
internal fun ValkeyConnection.evalData(
    script: String,
    keys: List<String>,
    vararg args: ByteArray,
): ByteArray? = sync().eval<ByteArray?>(script.trimIndent(), ScriptOutputType.VALUE, keys.toTypedArray(), *args)

/** Drops [members] of the index [indexKey] whose records are gone. */
internal fun ValkeyConnection.prune(
    indexKey: String,
    members: Collection<UUID>,
    recordKey: (UUID) -> String,
) = members.forEach { evalLong(LuaScripts.PRUNE, listOf(indexKey, recordKey(it)), it.toString().utf8()) }

/** One unreadable record must not stall everything that lists them; it is reported and skipped. */
internal fun <T> Logger.skipUnreadable(
    key: String,
    decode: () -> T,
): T? = runCatching(decode).onFailure { error("Skipping unreadable record {}", key, it) }.getOrNull()

/** Loads `rev` and `data` of many hashes in one pipelined round trip; missing records map to null. */
internal fun ValkeyConnection.readRecords(keys: List<String>): List<Pair<Long, ByteArray>?> {
    val pending = keys.map { async().hmget(it, ValkeyKeys.FIELD_REVISION, ValkeyKeys.FIELD_DATA) }
    return pending.map { future ->
        val (revision, data) = future.get().map { it.getValueOrElse(null) }
        if (revision == null || data == null) null else revision.utf8().toLong() to data
    }
}
