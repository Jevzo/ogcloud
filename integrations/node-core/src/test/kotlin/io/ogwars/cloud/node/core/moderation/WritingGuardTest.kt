package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_MUTE
import io.ogwars.cloud.contracts.node.v1.CapitalsCheck
import io.ogwars.cloud.contracts.node.v1.ChatRule
import io.ogwars.cloud.contracts.node.v1.HeldMessage
import io.ogwars.cloud.contracts.node.v1.LinkCheck
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.node.v1.RepeatCheck
import io.ogwars.cloud.contracts.node.v1.WordCheck
import io.ogwars.cloud.node.core.MutableClock
import io.ogwars.cloud.node.core.permission.PermissionCache
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.text.ChatFilter
import io.ogwars.cloud.text.toPlain
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.time.Instant
import java.util.UUID

class WritingGuardTest {
    private val clock = MutableClock(Instant.parse("2026-12-29T17:00:00Z"))
    private var nanos = 0L
    private val queries = FakeQueries()
    private val permissions = PermissionCache(queries, clock)
    private val network = NetworkState().apply { update(moderationSettings(1)) }
    private val messages = Messages.load()
    private val mutes = MuteGuard(permissions, network, PunishmentTexts(messages, StoredTexts(), network, clock), clock)
    private val told = mutableListOf<HeldMessage>()
    private val rules = ChatRules(queries, messages, { nanos }, told::add)
    private val guard = WritingGuard(mutes, rules, permissions, network)
    private val steve = UUID.randomUUID()
    private val alex = UUID.randomUUID()

    init {
        queries.permissionGroups["default"] = PermissionGroup.newBuilder().setPermissionGroupId("default").build()
        permissions.load(steve, profile("Steve").build())
        permissions.load(alex, profile("Alex").build())
    }

    private fun profile(name: String) = PlayerProfile.newBuilder().setPlayerName(name).setPermissionGroupId("default")

    private fun with(vararg rules: ChatRule) {
        queries.chatRules += rules
        this.rules.refresh()
    }

    private fun words(
        vararg listed: String,
        punishes: Boolean = false,
    ) = rule("words", punishes).setWords(WordCheck.newBuilder().addAllWords(listed.toList())).build()

    private fun rule(
        id: String,
        punishes: Boolean = false,
    ) = ChatRule.newBuilder().setRuleId(id).setPunishes(punishes)

    private fun repeats(seconds: Int) = rule("repeats").setRepeats(RepeatCheck.newBuilder().setSeconds(seconds)).build()

    private fun capitals() =
        rule("capitals").setCapitals(CapitalsCheck.newBuilder().setPercent(70).setLetters(6)).build()

    private fun links(vararg allowed: String) =
        rule("links").setLinks(LinkCheck.newBuilder().addAllAllowed(allowed.toList())).build()

    private fun pass(time: Duration) {
        nanos += time.toNanos()
    }

    @Test
    fun `whoever writes what a rule looks for reads why`() {
        with(words("idiot"), links("example.com"), capitals())

        guard.said(steve, "You 1D10T")?.toPlain() shouldBe "You cannot write 'idiot' here."
        guard.said(steve, "Join play.others.net")?.toPlain() shouldBe
            "You cannot write links here, such as play.others.net."
        guard.said(steve, "COME HERE")?.toPlain() shouldBe "That has too many capital letters."
        guard.said(steve, "See wiki.example.com") shouldBe null
        told.shouldBeEmpty()
    }

    @Test
    fun `a mute comes first, and nothing of a muted player counts`() {
        with(words("idiot", punishes = true))
        val mute = punishment(PUNISHMENT_KIND_MUTE, clock.now, Duration.ofHours(1))
        permissions.load(steve, profile("Steve").setMute(mute).build())

        val read = "Steve is muted for Spam until 29.12.2026 19:00, 1 hour left"
        guard.said(steve, "idiot")?.toPlain() shouldBe read
        guard.ran(steve, "/msg Alex idiot")?.toPlain() shouldBe read
        guard.wrote(steve, listOf("idiot"))?.toPlain() shouldBe read
        told.shouldBeEmpty()
    }

    @ParameterizedTest
    @ValueSource(strings = ["/msg Alex idiot", "r idiot", "/minecraft:me idiot", "/dm Alex idiot", "/helpop idiot"])
    fun `commands for talking are judged by what they say`(command: String) {
        with(words("idiot"))

        guard.ran(steve, command)?.toPlain() shouldBe "You cannot write 'idiot' here."
    }

    @ParameterizedTest
    @ValueSource(strings = ["/msg idiot hello", "/warp idiot", "/msg", "/r"])
    fun `names of others and other commands are not`(command: String) {
        with(words("idiot"))

        guard.ran(steve, command) shouldBe null
    }

    @Test
    fun `the same again is held back for a while, however it is spelt, and only when it got through`() {
        with(words("idiot"), repeats(30))

        guard.said(steve, "Buy at my shop!") shouldBe null
        pass(Duration.ofSeconds(20))
        guard.said(steve, "buy at my SHOP")?.toPlain() shouldBe "You wrote the same a moment ago."
        guard.said(alex, "buy at my shop") shouldBe null
        guard.said(steve, "gg") shouldBe null
        guard.said(steve, "gg") shouldBe null
        guard.ran(steve, "/msg Alex buy at my shop") shouldBe null
        (guard.ran(steve, "/tell alex buy at my shop") != null) shouldBe true
        repeat(2) { guard.ran(steve, "/r come to spawn") shouldBe null }
        guard.said(steve, "come to spawn") shouldBe null
        pass(Duration.ofSeconds(10))
        guard.said(steve, "buy at my shop") shouldBe null

        (guard.said(steve, "what an idiot") != null) shouldBe true
        guard.said(steve, "what an idiot")?.toPlain() shouldBe "You cannot write 'idiot' here."
    }

    @Test
    fun `whoever leaves starts anew`() {
        with(repeats(30))

        fun offer() = guard.said(steve, "Buy at my shop")
        offer() shouldBe null

        rules.forget(steve)
        offer() shouldBe null

        rules.upkeep(setOf(steve))
        (offer() != null) shouldBe true
        rules.upkeep(setOf(alex))
        offer() shouldBe null
    }

    @Test
    fun `signs, books and items are held against words and links alone`() {
        with(words("idiot"), capitals(), repeats(30))

        guard.wrote(steve, listOf("First page", "", "SHOP IS OPEN")) shouldBe null
        guard.wrote(steve, listOf("First page", "", "SHOP IS OPEN")) shouldBe null
        guard.wrote(steve, listOf("First page", "Rita is an idiot"))?.toPlain() shouldBe
            "You cannot write 'idiot' here."
    }

    @Test
    fun `every page counts, also behind one that is held back for something else`() {
        with(links(), words("idiot", punishes = true))

        guard.wrote(steve, listOf("example.com", "Rita is an idiot"))?.toPlain() shouldBe
            "You cannot write links here, such as example.com."
        told.map { it.text } shouldContainExactly listOf("Rita is an idiot")
    }

    @Test
    fun `whoever sends one book after the other has to wait`() {
        with(words("idiot"))
        val book = List(100) { "x".repeat(ChatFilter.MAX_TEXT) }

        repeat(2) { guard.wrote(steve, book) shouldBe null }
        guard.wrote(steve, listOf("One page"))?.toPlain() shouldBe "That is a lot at once. Try again in a moment."
        guard.wrote(alex, book) shouldBe null
        pass(Duration.ofSeconds(10))
        guard.wrote(steve, book) shouldBe null
    }

    @Test
    fun `the platform hears of no more than it counts`() {
        with(words("idiot", punishes = true))

        repeat(50) { (guard.said(steve, "idiot $it") != null) shouldBe true }
        told.size shouldBe 20
        pass(Duration.ofSeconds(1))
        repeat(5) { guard.said(steve, "idiot $it") }
        told.size shouldBe 22
    }

    @Test
    fun `the platform hears of each rule that punishes, with the text as it can be stored`() {
        with(words("idiot", punishes = true), links(), words("dumb"))

        guard.said(steve, "dumb idiot")
        guard.said(steve, "dumb idiot")
        guard.wrote(steve, listOf("an\nidiot"))
        guard.wrote(steve, listOf("an\nidiot"))
        pass(Duration.ofSeconds(10))
        guard.wrote(steve, listOf("an\nidiot"))
        guard.wrote(steve, listOf("x ".repeat(600) + "idiot"))

        told.map { it.text } shouldContainExactly
            listOf("dumb idiot", "dumb idiot", "an idiot", "an idiot", "x ".repeat(512))
        told.map { it.playerUuid to it.ruleId }.toSet() shouldBe setOf(steve.toString() to "words")
    }

    @Test
    fun `whoever may write anything does`() {
        with(words("idiot", punishes = true))
        queries.permissionGroups["team"] =
            PermissionGroup
                .newBuilder()
                .setPermissionGroupId("team")
                .addPermissions(PermissionNodes.MOD_FILTER_BYPASS)
                .build()
        permissions.load(alex, profile("Alex").setPermissionGroupId("team").build())

        guard.said(alex, "idiot") shouldBe null
        guard.wrote(alex, listOf("idiot")) shouldBe null
        told.shouldBeEmpty()
    }

    @Test
    fun `a rule nobody can judge by leaves the others standing`() {
        with(rule("new").build(), words("***"), words("idiot"))

        (guard.said(steve, "idiot") != null) shouldBe true
    }

    @Test
    fun `rules that could not be loaded are asked for again`() {
        queries.down = true
        with(words("idiot"))
        guard.said(steve, "idiot") shouldBe null

        queries.down = false
        rules.upkeep(emptySet())
        (guard.said(steve, "idiot") != null) shouldBe true

        queries.chatRules.clear()
        rules.upkeep(emptySet())
        (guard.said(steve, "idiot") != null) shouldBe true
        rules.refresh()
        guard.said(steve, "idiot") shouldBe null
    }
}
