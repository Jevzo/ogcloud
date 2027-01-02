package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.api.Party
import io.ogwars.cloud.examples.core.TestNetwork.Companion.PROXY
import io.ogwars.cloud.examples.core.data.Database
import io.ogwars.cloud.examples.core.party.MAX_MEMBERS
import io.ogwars.cloud.examples.core.party.PartyBook
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

class PartyBookTest {
    private val network = TestNetwork()
    private val parties = network.parties
    private val owner = network.joined("Owner")
    private val alex = network.joined("Alex")
    private val rita = network.joined("Rita")

    init {
        network.befriend(owner, alex, rita)
    }

    private fun partyOf(player: UUID): Party? = network.run { parties.of(it, player) }

    private fun names(party: Party?) = party?.members?.map { it.name }

    private fun join(vararg guests: UUID) =
        guests.forEach { guest ->
            network.run { parties.invite(it, owner, guest) }
            network.clock.pass(Duration.ofSeconds(1))
            network.run { parties.accept(it, guest, owner) }
        }

    @Test
    fun `friends join by invitation, which lasts five minutes`() {
        network.run { parties.invite(it, owner, alex) }
        network.refused(Reason.ALREADY_INVITED) { parties.invite(it, owner, alex) }
        names(partyOf(owner)) shouldBe listOf("Owner")

        network.clock.pass(PartyBook.INVITATIONS_LAST + Duration.ofSeconds(1))
        network.refused(Reason.NO_INVITATION) { parties.accept(it, alex, owner) }
        network.run { parties.invite(it, owner, alex) }
        names(network.run { parties.accept(it, alex, owner) }) shouldBe listOf("Owner", "Alex")
        network.refused(Reason.NO_INVITATION) { parties.accept(it, alex, owner) }
    }

    @Test
    fun `only the owner invites, and only friends`() {
        join(alex)
        network.befriend(alex, rita)
        network.refused(Reason.NOT_PARTY_OWNER) { parties.invite(it, alex, rita) }
        network.refused(Reason.NOT_FRIENDS) { parties.invite(it, owner, network.joined("Stranger")) }
        network.refused(Reason.THEY_ARE_IN_YOUR_PARTY) { parties.invite(it, owner, alex) }
        network.refused(Reason.YOURSELF) { parties.invite(it, owner, owner) }
    }

    @Test
    fun `an invitation can be denied`() {
        network.run { parties.invite(it, owner, alex) }
        network.run { parties.deny(it, alex, owner) }
        network.refused(Reason.NO_INVITATION) { parties.deny(it, alex, owner) }
    }

    @Test
    fun `nobody is in two parties, but leaves one of their own where they were alone`() {
        join(alex)
        network.befriend(rita, alex)
        network.run { parties.invite(it, rita, alex) }
        network.refused(Reason.ALREADY_IN_PARTY) { parties.accept(it, alex, rita) }

        join(rita)
        names(partyOf(rita)) shouldBe listOf("Owner", "Alex", "Rita")
    }

    @Test
    fun `a public party is joined by its code until it is private again`() {
        val code = network.run { parties.open(it, owner) }.code.get()
        code shouldMatch "[A-Z2-9]{5}"
        network.run { parties.open(it, owner) }.code shouldBe Optional.of(code)

        val stranger = network.joined("Stranger")
        names(network.run { parties.joinByCode(it, stranger, code.lowercase()) }) shouldBe listOf("Owner", "Stranger")
        network.refused(Reason.WRONG_CODE) { parties.joinByCode(it, alex, "WRONG") }
        network.run { parties.close(it, owner) }
        network.refused(Reason.WRONG_CODE) { parties.joinByCode(it, alex, code) }
    }

    @Test
    fun `whoever was kicked comes back by an invitation only`() {
        val code = network.run { parties.open(it, owner) }.code.get()
        network.run { parties.joinByCode(it, alex, code) }
        network.refused(Reason.NOT_PARTY_OWNER) { parties.kick(it, alex, owner) }

        names(network.run { parties.kick(it, owner, alex) }.after) shouldBe listOf("Owner")
        network.refused(Reason.KICKED_FROM_PARTY) { parties.joinByCode(it, alex, code) }
        network.refused(Reason.NOT_IN_YOUR_PARTY) { parties.kick(it, owner, alex) }
        join(alex)
        network.run { parties.kick(it, owner, alex) }.gone.name shouldBe "Alex"
    }

    @Test
    fun `64 are the most, also when many join at once`() {
        val code = network.run { parties.open(it, owner) }.code.get()
        val guests = List(MAX_MEMBERS + 2) { network.joined("Guest$it") }
        guests.take(MAX_MEMBERS - 2).forEach { guest -> network.run { parties.joinByCode(it, guest, code) } }

        val late = guests.drop(MAX_MEMBERS - 2)
        Executors.newFixedThreadPool(late.size).use { threads ->
            val proxies = Database(network.database.source, threads)
            val answers = late.map { guest -> proxies.run { parties.joinByCode(it, guest, code) } }
            CompletableFuture.allOf(*answers.toTypedArray()).handle { _, _ -> }.join()
            answers.count { !it.isCompletedExceptionally } shouldBe 1
        }
        partyOf(owner)?.members?.size shouldBe MAX_MEMBERS
        network.refused(Reason.PARTY_FULL) { parties.invite(it, owner, alex) }
    }

    @Test
    fun `when the owner leaves, whoever has been there the longest and is online takes over`() {
        join(alex, rita)
        network.run { network.players.left(it, alex, PROXY) }
        val parting = network.run { parties.leave(it, owner) }
        parting.before.owner shouldBe owner
        parting.after?.owner shouldBe rita
        names(parting.after) shouldBe listOf("Alex", "Rita")
        network.refused(Reason.NO_PARTY) { parties.leave(it, owner) }

        network.run { parties.leave(it, rita) }.after?.owner shouldBe alex
        network.run { parties.leave(it, alex) }.after shouldBe null
        partyOf(alex) shouldBe null
    }

    @Test
    fun `the owner passes the party on, or ends it`() {
        join(alex, rita)
        network.run { parties.promote(it, owner, rita) }.owner shouldBe rita
        network.refused(Reason.NOT_PARTY_OWNER) { parties.disband(it, owner) }
        names(network.run { parties.disband(it, rita) }) shouldBe listOf("Owner", "Alex", "Rita")
        partyOf(alex) shouldBe null
    }

    @Test
    fun `whoever lost the connection keeps their place for five minutes`() {
        join(alex, rita)
        network.run { network.players.left(it, owner, PROXY) }
        network.clock.pass(Duration.ofMinutes(4))
        online(alex, rita)
        network.run(parties::dropLost) shouldBe emptyList()
        network.clock.pass(Duration.ofMinutes(2))
        online(alex, rita)

        val lost = network.run(parties::dropLost)
        lost.map { it.gone.name } shouldContainExactly listOf("Owner")
        lost.single().after?.owner shouldBe alex
        network.run(parties::dropLost) shouldBe emptyList()
    }

    @Test
    fun `a party ends once nobody of it is left online`() {
        join(alex)
        network.clock.pass(Duration.ofMinutes(6))
        network.run(parties::dropLost).map { it.after?.members?.size } shouldContainExactly listOf(1, null)
        partyOf(owner) shouldBe null
    }

    @Test
    fun `everybody's mates are found at once`() {
        join(alex, rita)
        val mates = network.run { parties.mates(it, listOf(owner, alex, network.joined("Alone"))) }
        mates.mapValues { (_, others) -> others.map { it.name }.sorted() } shouldBe
            mapOf(owner to listOf("Alex", "Rita"), alex to listOf("Owner", "Rita"))
    }

    private fun online(vararg players: UUID) =
        network.run {
            network.players.stillHere(it, players.associateWith { null }, PROXY)
        }
}
