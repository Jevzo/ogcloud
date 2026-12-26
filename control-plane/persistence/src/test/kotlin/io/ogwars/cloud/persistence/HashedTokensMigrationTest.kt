package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.common.sha256Hex
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient

/** V9 replaces the stored tokens by their hashes, which the API looks them up by (D-0329). */
class HashedTokensMigrationTest {
    @Test
    fun `logins keep working and sign-ins still in progress stay without tokens`() {
        PostgresContainerConfiguration.postgresContainer().use { container ->
            container.start()
            val dataSource = container.dataSource()
            val jdbc = JdbcClient.create(dataSource)
            migrate(dataSource, target = "8")
            jdbc
                .sql(
                    """
                    insert into oauth2_authorization (id, registered_client_id, principal_name,
                        authorization_grant_type, access_token_value, refresh_token_value)
                    values ('login', 'ogcloud-web', 'someone', 'authorization_code', 'access', 'refresh'),
                        ('in-progress', 'ogcloud-web', 'someone', 'authorization_code', null, null)
                    """.trimIndent(),
                ).update()

            migrate(dataSource)

            jdbc
                .sql("select access_token_value, refresh_token_value from oauth2_authorization order by id")
                .query { row, _ -> row.getString(1) to row.getString(2) }
                .list() shouldBe
                listOf(null to null, "sha256:${sha256Hex("access")}" to "sha256:${sha256Hex("refresh")}")
        }
    }
}
