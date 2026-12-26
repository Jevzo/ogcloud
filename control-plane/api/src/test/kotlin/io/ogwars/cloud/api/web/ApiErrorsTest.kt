package io.ogwars.cloud.api.web

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException
import java.sql.SQLException

class ApiErrorsTest {
    private val errors = ApiErrors()

    @Test
    fun `a value PostgreSQL cannot store is the caller's mistake, not a conflict to try again`() {
        refused("22021").status shouldBe 400
        refused("23503").status shouldBe 409
    }

    private fun refused(sqlState: String) =
        errors.contradicted(DataIntegrityViolationException("refused", SQLException("refused", sqlState)))
}
