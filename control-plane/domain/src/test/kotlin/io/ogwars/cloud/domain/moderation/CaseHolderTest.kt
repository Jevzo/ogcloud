package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.punishment.Moderator
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.UUID

class CaseHolderTest {
    private val account = UUID.randomUUID()
    private val atTheDashboard = holder(ActorType.USER, UUID.randomUUID(), account)
    private val inGame = holder(ActorType.PLAYER, account, account)

    @Test
    fun `a linked account makes them the same person in game and at the dashboard`() {
        atTheDashboard.isSameAs(inGame) shouldBe true
        inGame.isSameAs(atTheDashboard) shouldBe true
    }

    @Test
    fun `without a link only the account itself counts`() {
        val unlinked = atTheDashboard.copy(player = null)

        unlinked.isSameAs(unlinked.copy()) shouldBe true
        unlinked.isSameAs(inGame) shouldBe false
        unlinked.isSameAs(holder(ActorType.USER, UUID.randomUUID(), null)) shouldBe false
    }

    private fun holder(
        type: ActorType,
        id: UUID,
        player: UUID?,
    ) = CaseHolder(Moderator(Actor(type, id.toString()), "Alex"), player)
}
