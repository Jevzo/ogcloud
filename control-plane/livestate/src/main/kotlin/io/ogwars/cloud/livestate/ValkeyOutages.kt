package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.common.OutageDetector
import io.lettuce.core.RedisCommandExecutionException
import io.lettuce.core.RedisException
import io.lettuce.core.RedisLoadingException
import io.lettuce.core.RedisReadOnlyException

/** Valkey gives no answer, or one that only a server that is starting or changing roles gives. */
internal object ValkeyOutages : OutageDetector {
    override fun isOutage(error: Throwable): Boolean =
        when (error) {
            is RedisLoadingException, is RedisReadOnlyException -> true
            is RedisCommandExecutionException -> CHANGING_ROLES.any { error.message.orEmpty().startsWith(it) }
            else -> error is RedisException
        }

    private val CHANGING_ROLES = listOf("MASTERDOWN", "NOREPLICAS")
}
