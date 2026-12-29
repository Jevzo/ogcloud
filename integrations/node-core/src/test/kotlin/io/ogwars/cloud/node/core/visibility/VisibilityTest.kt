package io.ogwars.cloud.node.core.visibility

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.node.core.permission.PermissionCache
import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.visibility.TablistClients.News
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.util.UUID

class VisibilityTest {
    private val ranks = mutableMapOf<UUID, Rank>()
    private val permissions = mockk<PermissionCache> { every { rank(any()) } answers { ranks[firstArg()] } }
    private val visibility = Visibility(permissions)
    private val moderator = UUID.randomUUID()
    private val colleague = UUID.randomUUID()
    private val player = UUID.randomUUID()

    init {
        rank(colleague, team = true)
        rank(player, team = false)
    }

    private fun rank(
        player: UUID,
        team: Boolean,
        hidden: Boolean = false,
        version: Long = 1,
        elsewhere: Boolean = false,
    ) {
        val nodes = if (team) listOf(PermissionNodes.MOD_VANISH) else emptyList()
        ranks[player] =
            Rank(
                PlayerProfile
                    .newBuilder()
                    .setHidden(hidden)
                    .setVersion(version)
                    .setElsewhere(elsewhere)
                    .build(),
                PermissionGroup.newBuilder().addAllPermissions(nodes).build(),
            )
    }

    @Test
    fun `only the team and they themselves see a moderator who hides`() {
        rank(moderator, team = true, hidden = true)

        listOf(player, colleague, moderator).map { visibility.sees(it, moderator) } shouldBe listOf(false, true, true)
        visibility.sees(moderator, player) shouldBe true
        // Somebody whose rank this server does not know yet is no team.
        visibility.sees(UUID.randomUUID(), moderator) shouldBe false
    }

    @Test
    fun `what a login says hides them until their profile is here, and only a newer one shows them again`() {
        visibility.hide(moderator, 5)
        visibility.isHidden(moderator) shouldBe true
        visibility.hiddenSince(moderator) shouldBe 5

        // The profile this server still held is from before.
        rank(moderator, team = true, version = 4)
        visibility.isHidden(moderator) shouldBe true

        rank(moderator, team = true, version = 6)
        visibility.isHidden(moderator) shouldBe false
        visibility.hiddenSince(moderator) shouldBe null

        // Something older that arrives late changes nothing.
        visibility.hide(moderator, 3)
        visibility.isHidden(moderator) shouldBe false
    }

    @Test
    fun `a profile from before OgCloud saw them here takes nothing back that the login said`() {
        visibility.hide(moderator, 5)
        rank(moderator, team = true, version = 5, elsewhere = true)
        visibility.isHidden(moderator) shouldBe true

        rank(moderator, team = true, version = 6)
        visibility.isHidden(moderator) shouldBe false
    }

    @Test
    fun `whoever loses the right shows, whatever they had switched on`() {
        rank(moderator, team = false, hidden = true)
        visibility.hide(moderator, 9)

        visibility.isHidden(moderator) shouldBe false
        visibility.sees(player, moderator) shouldBe true
    }

    /** Who was hidden from whom, or shown to them, in the order it was done. */
    private inner class Recorded : Curtain<UUID> {
        val drawn = mutableListOf<Triple<UUID, UUID, Boolean>>()
        val concealed = mutableListOf<Pair<UUID, Boolean>>()

        override fun draw(
            viewer: UUID,
            player: UUID,
            seen: Boolean,
        ) {
            drawn += Triple(viewer, player, seen)
        }

        override fun conceal(
            player: UUID,
            hidden: Boolean,
        ) {
            concealed += player to hidden
        }

        fun take() = drawn.toList().also { drawn.clear() }
    }

    @Test
    fun `a server hides moderators from whoever may not see them, and shows only those it hid`() {
        val curtain = Recorded()
        val sight = Sight({ listOf(moderator, colleague, player) }, { it }, { visibility }, curtain)
        rank(moderator, team = true)

        sight.refresh(moderator)
        curtain.take() shouldBe emptyList()

        rank(moderator, team = true, hidden = true, version = 2)
        repeat(2) { sight.refresh(moderator) }
        curtain.take() shouldBe listOf(Triple(player, moderator, false))
        // Whoever joins the team sees them at once.
        rank(player, team = true)
        sight.refresh(player)
        curtain.take() shouldBe listOf(Triple(player, moderator, true))
        rank(player, team = false)
        sight.refresh(player)
        curtain.take() shouldBe listOf(Triple(player, moderator, false))

        rank(moderator, team = true, version = 3)
        sight.refresh(moderator)
        curtain.take() shouldBe listOf(Triple(player, moderator, true))
        curtain.concealed shouldBe listOf(moderator to true, moderator to false)
    }

    @Test
    fun `what a new connection forgets, and what somebody else undid, is done again`() {
        val curtain = Recorded()
        val sight = Sight({ listOf(moderator, player) }, { it }, { visibility }, curtain)
        rank(moderator, team = true, hidden = true)
        sight.joined(moderator)
        val hides = listOf(Triple(player, moderator, false))
        curtain.take() shouldBe hides

        sight.joined(player)
        curtain.take() shouldBe hides
        sight.repair { _, _ -> false }
        curtain.take() shouldBe emptyList()
        sight.repair { _, _ -> true }
        curtain.take() shouldBe hides
        sight.forget(player)
        sight.repair { _, _ -> true }
        curtain.take() shouldBe emptyList()
    }

    @Test
    fun `a client hears nothing of a hidden player but that somebody it knew is gone`() {
        val clients = TablistClients(visibility)

        fun hears(
            of: UUID,
            vararg news: News,
        ) = news.map { clients.hears("connection", player, of, it) }
        rank(moderator, team = true, hidden = true)

        hears(moderator, News.ADDED, News.CHANGED, News.REMOVED) shouldBe listOf(false, false, false)
        hears(colleague, News.CHANGED, News.ADDED, News.REMOVED) shouldBe listOf(true, true, true)

        // Whom it knew before they hid has to leave its tablist, once.
        rank(moderator, team = true, version = 2)
        hears(moderator, News.ADDED) shouldBe listOf(true)
        rank(moderator, team = true, hidden = true, version = 3)
        hears(moderator, News.CHANGED, News.REMOVED, News.REMOVED) shouldBe listOf(true, true, false)
    }

    @Test
    fun `the marks of a login are read as they were written`() {
        val hidden = HiddenLogin(12, player)

        HiddenLogin.of(hidden.toProperties()) shouldBe hidden
        HiddenLogin.of(HiddenLogin(12).toProperties()) shouldBe HiddenLogin(12)
        HiddenLogin.of(emptyMap()) shouldBe null
        // Better hidden for a moment than shown by a mark nobody can read.
        HiddenLogin.of(hidden.toProperties().mapValues { "?" }) shouldBe HiddenLogin(0)
    }
}
