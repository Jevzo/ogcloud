package io.ogwars.cloud.domain.group

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class GroupRulesTest {
    private val rules = GroupRules(listOf("registry.example.com/"), setOf("registry-login"))

    @Test
    fun `a group runs a known profile of its own kind`() {
        rules.check(group())
        rules.check(group(GroupType.PROXY))

        refused(group(profileId = "paper-0.1")) shouldContain "Unknown runtime profile"
        refused(group(profileId = "velocity")) shouldContain "cannot run the PROXY profile"
        refused(group(GroupType.PROXY, profileId = "paper-26.3")) shouldContain "cannot run the BACKEND profile"
    }

    @Test
    fun `an own image needs an allowed place, and an allowed secret to pull it with (D-0327)`() {
        val image = "registry.example.com/paper:custom"
        listOf("registry-login", null).forEach { rules.check(group().copy(imageOverride = ImageOverride(image, it))) }

        refused(group().copy(imageOverride = ImageOverride("docker.io/evil/paper:latest", null))) shouldContain
            "is not allowed; allowed prefixes"
        refused(group().copy(imageOverride = ImageOverride(image, "ogcloud-forwarding"))) shouldContain
            "Pull secret ogcloud-forwarding is not allowed"
    }

    @Test
    fun `a group needs its platform's minimum memory (D-0177)`() {
        listOf("1536Mi", "2G").forEach { rules.check(group().with(memoryLimit = it)) }
        rules.check(group(GroupType.PROXY).with(memoryRequest = "768Mi", memoryLimit = "768Mi"))

        refused(group().with(memoryLimit = "1Gi")) shouldContain "at least 1536Mi"
        refused(group(GroupType.PROXY).with(memoryRequest = "512Mi", memoryLimit = "512Mi")) shouldContain
            "at least 768Mi"
    }

    // Such a group saved without a word, and its servers never started (D-0301).
    @Test
    fun `what Kubernetes cannot use is refused by name`() {
        rules.check(group().with(cpuRequest = "0.5", cpuLimit = "1500m"))

        mapOf(
            group().with(memoryLimit = "lots") to "memoryLimit 'lots'",
            group().with(memoryRequest = "lots") to "memoryRequest 'lots'",
            group().with(memoryRequest = "3Gi") to "memoryRequest must not exceed memoryLimit",
            group().with(cpuRequest = "half") to "cpuRequest 'half'",
            group().with(cpuLimit = "2 cores") to "cpuLimit '2 cores'",
            group().with(cpuRequest = "2", cpuLimit = "1500m") to "cpuRequest must not exceed cpuLimit",
            group().copy(storageSize = "ten") to "storageSize 'ten'",
            group().copy(storageSize = "0") to "storageSize must be more than zero",
        ).forEach { (group, problem) -> refused(group) shouldContain problem }
    }

    private fun refused(group: Group): String =
        shouldThrow<IllegalArgumentException> {
            rules.check(group)
        }.message.orEmpty()

    private fun Group.with(
        memoryRequest: String = "1Gi",
        memoryLimit: String = "2Gi",
        cpuRequest: String = "500m",
        cpuLimit: String? = null,
    ) = copy(resources = ResourceSpec(memoryRequest, memoryLimit, cpuRequest, cpuLimit))
}
