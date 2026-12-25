package io.ogwars.cloud.persistence

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient

/** V8 moves proxy groups to the profile whose id names no version (D-0338). */
class VelocityProfileMigrationTest {
    @Test
    fun `proxy groups move to the new profile, deleted ones too, and others keep theirs`() {
        PostgresContainerConfiguration.postgresContainer().use { container ->
            container.start()
            val dataSource = container.dataSource()
            val jdbc = JdbcClient.create(dataSource)
            migrate(dataSource, target = "7")
            jdbc
                .sql(
                    """
                    insert into groups (id, type, profile_id, min_online, max_instances, players_per_server,
                        scale_up_threshold, scale_down_threshold, cooldown_seconds, drain_timeout_seconds,
                        memory_request, memory_limit, cpu_request, deleted_at)
                    values ('lobby', 'DYNAMIC', 'paper-26.3', 1, 2, 50, 0.8, 0.3, 60, 60, '2Gi', '2Gi', '500m', null),
                        ('old', 'PROXY', 'velocity-4.3.0', 1, 2, 500, 0.8, 0.3, 60, 60, '1Gi', '1Gi', '500m', now()),
                        ('proxy', 'PROXY', 'velocity-4.3.0', 1, 2, 500, 0.8, 0.3, 60, 60, '1Gi', '1Gi', '500m', null)
                    """.trimIndent(),
                ).update()
            jdbc
                .sql(
                    """
                    insert into runtime_artifacts (profile_id, path, object_key, source_url, sha256, size_bytes)
                    values ('paper-26.3', 'plugins/a.jar', 'runtime/a', 'generated', repeat('a', 64), 1),
                        ('velocity-4.3.0', 'velocity.toml', 'runtime/b', 'generated', repeat('b', 64), 1)
                    """.trimIndent(),
                ).update()

            migrate(dataSource)

            jdbc
                .sql("select id, profile_id from groups order by id")
                .query { row, _ -> row.getString(1) to row.getString(2) }
                .list() shouldBe listOf("lobby" to "paper-26.3", "old" to "velocity", "proxy" to "velocity")
            jdbc.sql("select profile_id from runtime_artifacts").query(String::class.java).list() shouldBe
                listOf("paper-26.3")
        }
    }
}
