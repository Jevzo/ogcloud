package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.DateFormat
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.network.moderationSettings
import io.ogwars.cloud.domain.permission.PermissionGroup
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.permission.RankDisplay
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID
import java.util.concurrent.CompletableFuture

@PersistenceTest
class SettingsAndPermissionsTest(
    @Autowired private val settings: NetworkSettingsStore,
    @Autowired private val permissionGroups: PermissionGroupStore,
    @Autowired private val players: PlayerStore,
    @Autowired private val transactions: TransactionTemplate,
) {
    @Test
    fun `network settings start from the seeded defaults and save changes`() {
        val seeded = settings.load()
        seeded.value.defaultGroupId shouldBe GroupId("lobby")
        seeded.value.eulaAccepted shouldBe false
        seeded.value.serverIcon shouldBe null
        // Whoever changes something else must be able to save them.
        shouldNotThrowAny { seeded.value.requireValid() }

        val changed =
            seeded.value.copy(
                maintenance = true,
                routingStrategy = RoutingStrategy.ROUND_ROBIN,
                eulaAcceptedAt = NOW,
                serverIcon = "aWNvbg==",
                timeZone = "Europe/Vienna",
                dateFormat = DateFormat.MONTH_DAY_YEAR,
                moderation = moderationSettings(mutedCommands = listOf("r", "party")),
            )
        settings.save(seeded.revision, changed)

        settings.load().value shouldBe changed
        shouldThrow<StaleUpdateException> { settings.save(seeded.revision, changed.copy(maxPlayers = 10)) }
    }

    @Test
    fun `a new default group must exist, the seeded one need not`() {
        val seeded = settings.load()

        shouldThrow<IllegalArgumentException> {
            settings.save(seeded.revision, seeded.value.copy(defaultGroupId = GroupId("missing")))
        }
        settings.save(seeded.revision, seeded.value.copy(maxPlayers = 10))
    }

    @Test
    fun `permission groups keep their nodes and descriptions`() {
        val vip = rank("vip", weight = 200, permissions = mapOf("ogcloud.fly" to "Fly in lobbies"))
        permissionGroups.create(vip)

        permissionGroups.find("vip")?.value shouldBe vip
        permissionGroups.findAll().map { it.value.id } shouldContainExactly listOf("vip", "default")
    }

    @Test
    fun `the seeded default group can be updated`() {
        val seeded = permissionGroups.findDefault()
        val renamed = seeded.value.copy(name = "Member")

        permissionGroups.update(seeded.revision, renamed)

        permissionGroups.findDefault().value shouldBe renamed
        shouldThrow<StaleUpdateException> { permissionGroups.update(seeded.revision, renamed.copy(weight = 1)) }
        shouldThrow<ConflictException> { permissionGroups.update(seeded.revision + 1, renamed.copy(isDefault = false)) }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `two groups made the default at once take turns`() {
        val seeded = permissionGroups.findDefault().value
        try {
            lateinit var other: CompletableFuture<Unit>
            transactions.executeWithoutResult {
                permissionGroups.create(rank("first", weight = 50, isDefault = true))
                // Runs while this transaction holds the lock, so it waits for the commit below.
                other =
                    CompletableFuture.supplyAsync {
                        permissionGroups.create(rank("second", weight = 60, isDefault = true))
                    }
            }

            other.get()
            permissionGroups.findDefault().value.id shouldBe "second"
        } finally {
            permissionGroups.update(checkNotNull(permissionGroups.find(seeded.id)).revision, seeded)
            listOf("first", "second").forEach { if (permissionGroups.find(it) != null) permissionGroups.delete(it) }
        }
    }

    @Test
    fun `making a group the default demotes the previous default`() {
        permissionGroups.create(rank("member", weight = 50, isDefault = true))

        permissionGroups.findDefault().value.id shouldBe "member"
        permissionGroups.find("default")?.value?.isDefault shouldBe false
    }

    @Test
    fun `deleting a group moves its holders to the default group`() {
        val holder = UUID(5, 1)
        permissionGroups.create(rank("vip", weight = 200))
        players.recordSeen(holder, "Holder", NOW, PlayerRank(holder, "vip", NOW.plusSeconds(3600)))

        permissionGroups.delete("vip") shouldContainExactly listOf(holder)

        players.find(holder)?.rank shouldBe PlayerRank(holder, "default", null)
        permissionGroups.find("vip") shouldBe null
        shouldThrow<ConflictException> { permissionGroups.delete("default") }
        shouldThrow<ConflictException> { permissionGroups.create(rank("default", weight = 1)) }
    }

    private fun rank(
        id: String,
        weight: Int,
        permissions: Map<String, String> = emptyMap(),
        isDefault: Boolean = false,
    ) = PermissionGroup(
        id,
        id.replaceFirstChar(Char::uppercase),
        weight,
        permissions,
        RankDisplay(chatPrefix = "<gold>[$id] "),
        isDefault,
    )
}
