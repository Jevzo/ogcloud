package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.common.isOutage
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.sql.SQLException

class PostgresOutagesTest {
    private val outages = listOf(PostgresOutages())

    @Test
    fun `a database nobody can reach is an outage, a refused statement is not`() {
        val away = JdbcClient.create(DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/ogcloud"))

        val unreachable = shouldThrow<DataAccessException> { away.sql("select 1").query().singleValue() }
        val refused =
            shouldThrow<DataAccessException> {
                TestDatabase.jdbc
                    .sql("select * from nothing")
                    .query()
                    .listOfRows()
            }

        outages.isOutage(unreachable) shouldBe true
        outages.isOutage(refused) shouldBe false
    }

    @Test
    fun `a primary that shuts down or was demoted is an outage`() {
        outages.isOutage(SQLException("terminating connection due to administrator command", "57P01")) shouldBe true
        outages.isOutage(SQLException("cannot execute UPDATE in a read-only transaction", "25006")) shouldBe true
        outages.isOutage(SQLException("duplicate key value violates unique constraint", "23505")) shouldBe false
    }
}
