package io.ogwars.cloud.livestate

import io.kotest.matchers.collections.shouldBeEmpty
import io.lettuce.core.RedisCommandExecutionException
import io.lettuce.core.RedisCommandTimeoutException
import io.lettuce.core.RedisConnectionException
import io.lettuce.core.RedisException
import io.lettuce.core.RedisLoadingException
import io.lettuce.core.RedisReadOnlyException
import org.junit.jupiter.api.Test

class ValkeyOutagesTest {
    @Test
    fun `no answer and a failover are outages, an error in a command is not`() {
        val outages =
            listOf(
                RedisConnectionException("Unable to connect to valkey:6379"),
                RedisCommandTimeoutException("Command timed out after 5 second(s)"),
                RedisException("Currently not connected. Commands are rejected."),
                RedisLoadingException("LOADING Valkey is loading the dataset in memory"),
                RedisReadOnlyException("READONLY You can't write against a read only replica."),
                RedisCommandExecutionException("MASTERDOWN Link with MASTER is down"),
            )
        val bugs =
            listOf(
                RedisCommandExecutionException("WRONGTYPE Operation against a key holding the wrong kind of value"),
                RedisCommandExecutionException("NOPERM User api has no permissions to run the 'config' command"),
                IllegalStateException("something else"),
            )

        outages.filterNot(ValkeyOutages::isOutage).shouldBeEmpty()
        bugs.filter(ValkeyOutages::isOutage).shouldBeEmpty()
    }
}
