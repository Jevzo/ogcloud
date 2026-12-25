package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.common.OutageDetector
import org.springframework.stereotype.Component
import java.sql.SQLException
import java.sql.SQLNonTransientConnectionException
import java.sql.SQLRecoverableException
import java.sql.SQLTransientConnectionException

/** PostgreSQL cannot be reached, is shutting down or full, or answers from an instance that is no longer the primary. */
@Component
class PostgresOutages : OutageDetector {
    override fun isOutage(error: Throwable): Boolean =
        when (error) {
            is SQLTransientConnectionException -> true
            is SQLNonTransientConnectionException -> true
            is SQLRecoverableException -> true
            is SQLException -> error.sqlState == READ_ONLY || error.sqlState.orEmpty().take(CLASS_LENGTH) in OUTAGES
            else -> false
        }

    private companion object {
        const val CLASS_LENGTH = 2
        const val READ_ONLY = "25006"

        /** Connection failures, too few resources, an operator's intervention (a shutdown) and system errors. */
        val OUTAGES = setOf("08", "53", "57", "58")
    }
}
