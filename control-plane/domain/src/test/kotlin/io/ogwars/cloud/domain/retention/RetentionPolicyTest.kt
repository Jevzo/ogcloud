package io.ogwars.cloud.domain.retention

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class RetentionPolicyTest {
    private val policy = RetentionPolicy()

    private fun version(
        n: Int,
        daysAgo: Long,
        source: TemplateSource = TemplateSource.PUSH,
    ) = TemplateVersion(
        id = UUID(0, n.toLong()),
        groupId = GroupId("lobby"),
        objectKey = "templates/lobby/$n.tar.gz",
        sha256 = "0".repeat(64),
        sizeBytes = 1,
        source = source,
        createdBy = Actor.system("test"),
        createdAt = T0.minus(Duration.ofDays(daysAgo)),
    )

    @Test
    fun `keeps the active version plus the three newest others`() {
        val versions = (1..6).map { version(it, daysAgo = it.toLong()) }
        val active = versions.last()

        policy.templateVersionsToDelete(versions, active.id) shouldContainExactly listOf(versions[3], versions[4])
    }

    @Test
    fun `of the saves nobody asked for only the newest stays, and none of the others goes for it`() {
        val asked = (1..4).map { version(it, daysAgo = it.toLong() * 10) }
        val background = (5..7).map { version(it, daysAgo = it.toLong() - 4, TemplateSource.BACKGROUND) }

        policy.templateVersionsToDelete(asked + background, background.first().id) shouldContainExactly
            background.drop(1) + asked.last()
        // Rolled back to an older one: it stays with the newest.
        policy.templateVersionsToDelete(asked + background, background.last().id) shouldContainExactly
            listOf(background[1], asked.last())
    }

    @Test
    fun `nothing is deleted while there are few versions`() {
        policy.templateVersionsToDelete(listOf(version(1, 1), version(2, 2)), activeVersionId = null) shouldBe
            emptyList()
    }

    @Test
    fun `cutoffs follow the configured ages`() {
        policy.cutoff(RetentionKind.AUDIT_LOG, T0) shouldBe T0.minus(Duration.ofDays(90))
        policy.cutoff(RetentionKind.SCALING_LOG, T0) shouldBe T0.minus(Duration.ofDays(30))
    }
}
