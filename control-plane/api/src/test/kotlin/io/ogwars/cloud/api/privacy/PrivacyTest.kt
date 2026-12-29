package io.ogwars.cloud.api.privacy

import io.ogwars.cloud.api.auth.FirstPartyClients
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TEST_ISSUER
import io.ogwars.cloud.apitest.TestAuthenticators
import io.ogwars.cloud.apitest.TestPasskeys
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.audit.AuditEntry
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.moderation.CaseComment
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFileType
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.moderation.CaseState
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.moderation.PlayerNote
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.privacy.Pseudonymizer
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.CaseFileStore
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.JobStore
import io.ogwars.cloud.domain.store.NewReport
import io.ogwars.cloud.domain.store.PlayerNoteStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.Base32
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.domain.user.Totp
import io.ogwars.cloud.domain.user.WebUser
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository
import org.springframework.security.web.webauthn.management.UserCredentialRepository
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.Session
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Export and erasure leave nothing that names the person (D-0049, D-0107). */
@ApiTest
class PrivacyTest(
    @LocalServerPort port: Int,
    @Autowired private val users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val players: PlayerStore,
    @Autowired private val sessions: SessionStore,
    @Autowired private val punishments: PunishmentStore,
    @Autowired private val notes: PlayerNoteStore,
    @Autowired private val cases: CaseStore,
    @Autowired private val files: CaseFileStore,
    @Autowired private val addresses: AddressStore,
    @Autowired private val readModels: ReadModelStore,
    @Autowired private val audit: AuditLogStore,
    @Autowired private val jobs: JobStore,
    @Autowired private val pseudonymizer: Pseudonymizer,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val loginSessions: FindByIndexNameSessionRepository<out Session>,
    @Autowired entities: PublicKeyCredentialUserEntityRepository,
    @Autowired credentials: UserCredentialRepository,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val authenticators = TestAuthenticators(oauth, testUsers)
    private val passkeys = TestPasskeys(entities, credentials)
    private val owner = testUsers.token(testUsers.create(BuiltInRole.OWNER.id))

    @Test
    fun `a player's export shows what is stored, and the erasure leaves no trace`() {
        val uuid = UUID.randomUUID()
        val name = "mc${uuid.toString().take(SUFFIX)}"
        players.recordSeen(uuid, name, T0, PlayerRank(uuid, DEFAULT_GROUP, null))
        val linked = testUsers.create()
        users.update(users.find(linked.id)?.revision ?: error("User vanished"), linked.copy(linkedPlayerUuid = uuid))
        audit.append(
            AuditEntry(UUID.randomUUID(), T0, Actor.system("test"), "PUT /x", "players", uuid.toString()),
        )
        // A command that named them, which the erasure covers too (D-0330).
        val command = mapOf("command" to "op $name")
        audit.append(
            AuditEntry(UUID.randomUUID(), T0, Actor.system("test"), "POST /x", "commands", "all", command),
        )
        punishments.kick(uuid, "Rude")
        notes.write(uuid, "Says sorry", Actor.system("test"))
        readModels.put(ReadModelKind.PLAYER_PROFILE, uuid.toString(), byteArrayOf(1))

        val export = oauth.json(oauth.call("GET", "$PLAYERS/$uuid", owner))
        (export["player"] as Map<*, *>)["name"] shouldBe name
        export["linkedUserId"] shouldBe linked.id.toString()
        (export["auditEntries"] as List<*>).size shouldBe 2
        (export["punishments"] as List<*>).map { (it as Map<*, *>)["reason"] } shouldBe listOf("Rude")
        (export["notes"] as List<*>).map { (it as Map<*, *>)["text"] } shouldBe listOf("Says sorry")

        oauth.call("POST", "$PLAYERS/$uuid/erasure", owner).statusCode() shouldBe NO_CONTENT

        players.find(uuid) shouldBe null
        readModels.get(ReadModelKind.PLAYER_PROFILE, uuid.toString()) shouldBe null
        users.find(linked.id)?.value?.linkedPlayerUuid shouldBe null
        traces(uuid) shouldBe emptyMap()
        audit.about(Person("nobody", setOf(name))).shouldBeEmpty()
        audit.about(Person(pseudonymizer.pseudonym(uuid.toString()))).map { it.action } shouldContain
            "POST /api/v1/privacy/players/{uuid}/erasure"
        // A second try also removes a profile that the first one no longer reached.
        readModels.put(ReadModelKind.PLAYER_PROFILE, uuid.toString(), byteArrayOf(1))
        oauth.call("POST", "$PLAYERS/$uuid/erasure", owner).statusCode() shouldBe NOT_FOUND
        readModels.get(ReadModelKind.PLAYER_PROFILE, uuid.toString()) shouldBe null
    }

    @Test
    fun `a ban that still runs outlives its player's erasure, but neither their name nor what is over does`() {
        val (banned, moderator) = List(2) { UUID.randomUUID() }
        for (uuid in listOf(banned, moderator)) {
            players.recordSeen(uuid, "p${uuid.toString().take(SUFFIX)}", T0, PlayerRank(uuid, DEFAULT_GROUP, null))
        }
        val by = Moderator(Actor(ActorType.PLAYER, moderator.toString()), "p${moderator.toString().take(SUFFIX)}")
        punishments.kick(banned, "Rude")
        val ban =
            punishments.add(UUID.randomUUID(), banned, by, T0, null) { Sentence(PunishmentKind.BAN, "Cheats", null) }

        notes.write(banned, "Cheats with friends", by.actor)

        val byModerator = oauth.json(oauth.call("GET", "$PLAYERS/$moderator", owner))
        byModerator.moderation("punishmentsGiven").map { it["id"] } shouldContain ban.id.toString()
        byModerator.moderation("notesWritten").map { it["playerUuid"] } shouldBe listOf(banned.toString())

        for (uuid in listOf(banned, moderator)) {
            oauth.call("POST", "$PLAYERS/$uuid/erasure", owner).statusCode() shouldBe NO_CONTENT
        }

        val left = punishments.list(PunishmentFilter(banned), Instant.now(), before = null, limit = 10).single()
        left.id shouldBe ban.id
        left.playerName shouldBe null
        left.issuedBy shouldBe
            Moderator(Actor(ActorType.PLAYER, pseudonymizer.pseudonym(moderator.toString())), null)
        traces(moderator) shouldBe emptyMap()

        val export = oauth.json(oauth.call("GET", "$PLAYERS/$banned", owner))
        export["player"] shouldBe null
        (export["punishments"] as List<*>).map { (it as Map<*, *>)["id"] } shouldBe listOf(ban.id.toString())
        val lift = "/api/v1/players/$banned/punishments/lift"
        oauth.call("POST", lift, owner, mapOf("kind" to "BAN")).statusCode() shouldBe NO_CONTENT
        punishments.running(banned, Instant.now()).shouldBeEmpty()
        audit.about(Person(pseudonymizer.pseudonym(banned.toString()))).map { it.action } shouldContain
            "POST /api/v1/players/{uuid}/punishments/lift"
    }

    @Test
    fun `a case holds what was said and reported only as long as whoever it was may be known`() {
        val (reported, reporter, moderator) =
            List(3) { UUID.randomUUID() }.onEach {
                players.recordSeen(it, "p${it.toString().take(SUFFIX)}", T0, PlayerRank(it, DEFAULT_GROUP, null))
            }
        val by = Moderator(Actor(ActorType.PLAYER, moderator.toString()), "p${moderator.toString().take(SUFFIX)}")
        val report = NewReport(UUID.randomUUID(), reporter, "Insults", T0)
        val case = cases.report(UUID.randomUUID(), reported, report)
        cases.hold(case.id, case.version, CaseHolder(by, moderator), T0)
        cases.addComment(CaseComment(UUID.randomUUID(), case.id, "Asked them", by, T0))
        val whisper =
            ChatLine(UUID.randomUUID(), reporter, "", "lobby-1", "p${reported.toString().take(SUFFIX)}", "Hi", T0)
        cases.addChat(cases.reportsWithoutChat(Instant.now()).single { it.caseId == case.id }, listOf(whisper), T0)
        val filtered = NewReport(UUID.randomUUID(), reporter = null, "Swearing", T0.plusSeconds(1), heldBack = "Idiot")
        cases.report(UUID.randomUUID(), reported, filtered)

        val (ofReported, ofReporter, ofModerator) =
            listOf(reported, reporter, moderator).map { oauth.json(oauth.call("GET", "$PLAYERS/$it", owner)) }

        ofReported.ids("cases") shouldBe listOf(case.id.toString())
        ofReported.ids("caseComments") shouldBe cases.comments(case.id).map { it.id.toString() }
        ofReported["mentions"] shouldBe emptyList<Any>()
        ofReported.ids("reports").shouldBeEmpty()
        ofReported.ids("heldBack") shouldBe listOf(filtered.id.toString())
        ofReported.ids("chat").shouldBeEmpty()
        val told = oauth.call("GET", "$PLAYERS/$reported", owner).body()
        listOf(reporter.toString(), "p${reporter.toString().take(SUFFIX)}").forEach { told shouldNotContain it }
        ofReporter.ids("reports") shouldBe listOf(report.id.toString())
        ofReporter.ids("cases").shouldBeEmpty()
        ofModerator.moderation("caseCommentsWritten").map { it["text"] } shouldBe listOf("Asked them")
        ofModerator.moderation("cases").map { it["id"] } shouldBe listOf(case.id.toString())

        for (uuid in listOf(moderator, reporter)) {
            oauth.call("POST", "$PLAYERS/$uuid/erasure", owner).statusCode() shouldBe NO_CONTENT
            traces(uuid) shouldBe emptyMap()
        }
        val left = cases.find(case.id).shouldNotBeNull()
        left.state shouldBe CaseState.OPEN
        cases.reports(case.id).map { it.reporterUuid to it.reason } shouldBe
            listOf(null to "Insults", null to "Swearing")
        cases.chat(case.id).shouldBeEmpty()
        cases.comments(case.id).map { it.writtenBy.name } shouldBe listOf(null)

        oauth.call("POST", "$PLAYERS/$reported/erasure", owner).statusCode() shouldBe NO_CONTENT
        cases.find(case.id) shouldBe null
        traces(reported) shouldBe emptyMap()
    }

    @Test
    fun `what others wrote under any of their names is exported and erased, and so is where they joined from`() {
        val (rita, steve) = List(2) { UUID.randomUUID() }
        val (before, now) = List(2) { "r${UUID.randomUUID().toString().take(SUFFIX)}" }
        val today = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        players.recordSeen(steve, "s${steve.toString().take(SUFFIX)}", T0, PlayerRank(steve, DEFAULT_GROUP, null))
        players.recordSeen(rita, before, T0, PlayerRank(rita, DEFAULT_GROUP, null))
        notes.write(steve, "Griefs with $before", Actor.system("test"))
        players.recordSeen(rita, now, today, PlayerRank(rita, DEFAULT_GROUP, null))
        players.setHidden(rita, true, today)
        addresses.record(rita, byteArrayOf(1, 2), today)
        val case = cases.report(UUID.randomUUID(), steve, NewReport(UUID.randomUUID(), rita, "Spam", T0)).id
        val adder = Moderator(Actor(ActorType.PLAYER, rita.toString()), now)
        val name = "${now}_and_a_friend.png"
        files.add(CaseFile(UUID.randomUUID(), case, name, CaseFileType.PNG, 1, adder, today), most = 1)

        val export = oauth.json(oauth.call("GET", "$PLAYERS/$rita", owner))

        export["formerNames"] shouldBe listOf(mapOf("name" to before, "usedUntil" to today.toString()))
        export["addresses"] shouldBe listOf(mapOf("fingerprint" to "0102", "joinedAt" to today.toString()))
        export["hiddenSince"] shouldBe today.toString()
        (export["mentions"] as List<*>).map { (it as Map<*, *>)["place"] to it["text"] } shouldBe
            listOf("NOTE" to "Griefs with $before", "CASE_FILE" to name)
        export.moderation("caseFilesAdded").map { it["name"] } shouldBe listOf(name)
        val ofSteve = oauth.json(oauth.call("GET", "$PLAYERS/$steve", owner))
        (ofSteve["caseFiles"] as List<*>).map { (it as Map<*, *>)["name"] } shouldBe listOf(name)
        ofSteve["mentions"] shouldBe emptyList<Any>()

        traces(rita, before, now).keys shouldContainAll
            listOf("players", "player_former_names", "player_addresses", "player_notes", "case_reports", "case_files")

        oauth.call("POST", "$PLAYERS/$rita/erasure", owner).statusCode() shouldBe NO_CONTENT

        traces(rita, before, now) shouldBe emptyMap()
        val pseudonym = pseudonymizer.pseudonym(rita.toString())
        notes.list(steve).map { it.text } shouldBe listOf("Griefs with $pseudonym")
        files.list(case).map { it.name } shouldBe listOf("${pseudonym}_and_a_friend.png")
    }

    @Test
    fun `online players are not erased`() {
        val uuid = UUID.randomUUID()
        players.recordSeen(uuid, "online", T0, PlayerRank(uuid, DEFAULT_GROUP, null))
        sessions.put(PlayerSession(uuid, "online", UUID.randomUUID(), null, DEFAULT_GROUP, 0, T0))

        oauth.call("POST", "$PLAYERS/$uuid/erasure", owner).statusCode() shouldBe CONFLICT
        players.find(uuid)?.uuid shouldBe uuid
    }

    @Test
    fun `a user's export shows what is stored, and the erasure leaves no trace`() {
        val user = testUsers.create()
        val actor = Actor(ActorType.USER, user.id.toString())
        audit.append(AuditEntry(UUID.randomUUID(), T0, actor, "POST /x", "x", "lobby"))
        jobs.create(job(actor))
        val login = signIn(user)
        authenticators.enroll(user)
        val passkeyEntity = passkeys.register(user.id)
        val noted = UUID.randomUUID()
        players.recordSeen(noted, "noted", T0, PlayerRank(noted, DEFAULT_GROUP, null))
        notes.write(noted, "Rude", actor)

        val export = oauth.json(oauth.call("GET", "$USERS/${user.id}", owner))
        export.moderation("notesWritten").map { it["playerUuid"] } shouldBe listOf(noted.toString())
        (export["user"] as Map<*, *>)["email"] shouldBe user.email
        export["totpEnabled"] shouldBe true
        (export["passkeys"] as List<*>).size shouldBe 1
        val logins = (export["logins"] as List<*>).map { it as Map<*, *> }
        logins.single { it["clientId"] == FirstPartyClients.WEB }["address"] shouldBe "127.0.0.1"
        (export["auditEntries"] as List<*>).map { (it as Map<*, *>)["action"] } shouldContainExactlyInAnyOrder
            listOf(
                "POST /x",
                "account.signed-in",
                "POST /api/v1/me/totp",
                "POST /api/v1/me/totp/confirm",
                "account.passkey-added",
            )

        oauth.call("POST", "$USERS/${user.id}/erasure", owner).statusCode() shouldBe NO_CONTENT

        users.find(user.id) shouldBe null
        traces(user.id) shouldBe emptyMap()
        oauth.error(oauth.refresh(FirstPartyClients.WEB, login.refreshToken ?: error("no refresh token"))) shouldBe
            "invalid_grant"
        loginSessions.findByPrincipalName(user.id.toString()).keys.shouldBeEmpty()
        jdbc
            .sql("select count(*) from user_credentials where user_entity_user_id = :id")
            .param("id", passkeyEntity)
            .query(Long::class.java)
            .single() shouldBe 0
    }

    @Test
    fun `a user is found under the names they had, too`() {
        val user = testUsers.create()
        val noted = UUID.randomUUID()
        players.recordSeen(noted, "noted", T0, PlayerRank(noted, DEFAULT_GROUP, null))
        notes.write(noted, "Ask ${user.username} about it", Actor.system("test"))
        val now = "n${user.id.toString().take(SUFFIX)}"
        users.update(users.find(user.id)?.revision ?: error("User vanished"), user.copy(username = now))

        val export = oauth.json(oauth.call("GET", "$USERS/${user.id}", owner))
        (export["formerNames"] as List<*>).map { (it as Map<*, *>)["name"] } shouldBe listOf(user.username)
        (export["mentions"] as List<*>).map { (it as Map<*, *>)["place"] } shouldBe listOf("NOTE")

        oauth.call("POST", "$USERS/${user.id}/erasure", owner).statusCode() shouldBe NO_CONTENT
        traces(user.id, user.username, now) shouldBe emptyMap()
    }

    @Test
    fun `a deleted user leaves an id in place of their name, and frees their case`() {
        val user = testUsers.create()
        val by = Moderator(Actor(ActorType.USER, user.id.toString()), user.username)
        val (noted, reporter) =
            List(2) { UUID.randomUUID() }.onEach {
                players.recordSeen(it, "p${it.toString().take(SUFFIX)}", T0, PlayerRank(it, DEFAULT_GROUP, null))
            }
        notes.add(PlayerNote(UUID.randomUUID(), noted, "Rude", by, T0))
        val case = cases.report(UUID.randomUUID(), noted, NewReport(UUID.randomUUID(), reporter, "Spam", T0))
        cases.hold(case.id, case.version, CaseHolder(by, null), T0)

        oauth.call("DELETE", "/api/v1/users/${user.id}", owner).statusCode() shouldBe NO_CONTENT

        notes.list(noted).map { it.writtenBy } shouldBe listOf(by.copy(name = null))
        cases.find(case.id)?.state shouldBe CaseState.OPEN
        traces(user.id, user.username).keys shouldContainExactlyInAnyOrder listOf("audit_log", "player_notes")
        val left = "select count(*) from audit_log where metadata::text like '%' || ? || '%'"
        jdbc
            .sql(left)
            .param(user.username)
            .query(Long::class.java)
            .single() shouldBe 0
    }

    @Test
    fun `only owners erase owners, and an owner who erases themselves is not named by the entry`() {
        val first = testUsers.create(BuiltInRole.OWNER.id)
        testUsers.create(BuiltInRole.OWNER.id)
        val eraser = testUsers.token(testUsers.create(), listOf(ApiPermission.PRIVACY_ERASE))

        oauth.call("POST", "$USERS/${first.id}/erasure", eraser).statusCode() shouldBe FORBIDDEN
        oauth.call("POST", "$USERS/${first.id}/erasure", testUsers.token(first)).statusCode() shouldBe NO_CONTENT

        traces(first.id) shouldBe emptyMap()
        val pseudonym = pseudonymizer.pseudonym(first.id.toString())
        audit.about(Person(pseudonym)).single().actor shouldBe Actor(ActorType.USER, pseudonym)
    }

    private fun Map<*, *>.moderation(what: String) =
        ((this["moderation"] as Map<*, *>)[what] as List<*>).map { it as Map<*, *> }

    private fun Map<*, *>.ids(what: String) = (this[what] as List<*>).map { (it as Map<*, *>)["id"] }

    private fun signIn(user: WebUser): OAuthHttp.Tokens {
        val verifier = "verifier-${UUID.randomUUID()}-${UUID.randomUUID()}"
        val callback = oauth.authorize(FirstPartyClients.WEB, WEB_REDIRECT, user.username, TestUsers.PASSWORD, verifier)
        return oauth.exchange(FirstPartyClients.WEB, oauth.codeFrom(callback), WEB_REDIRECT, verifier)
    }

    /** How many rows of which tables still name somebody by their id or one of their [names]. */
    private fun traces(
        id: UUID,
        vararg names: String,
    ): Map<String, Long> =
        jdbc
            .sql("select table_name from information_schema.tables where table_schema = current_schema()")
            .query { rs, _ -> rs.getString("table_name") }
            .list()
            .associateWith { table ->
                jdbc
                    .sql("select count(*) from $table t where t::text ilike any (array[:terms])")
                    .param("terms", (names.toList() + id).map { "%$it%" })
                    .query(Long::class.java)
                    .single()
            }.filterValues { it > 0 }

    private fun PlayerNoteStore.write(
        about: UUID,
        text: String,
        by: Actor,
    ) = add(PlayerNote(UUID.randomUUID(), about, text, Moderator(by, null), T0))

    private fun PunishmentStore.kick(
        uuid: UUID,
        reason: String,
    ) = add(UUID.randomUUID(), uuid, Moderator(Actor.system("test"), null), T0, null) {
        Sentence(PunishmentKind.KICK, reason, null)
    }

    private fun job(actor: Actor) =
        Job(
            id = UUID.randomUUID(),
            kind = "group-restart",
            state = JobState.SUCCEEDED,
            payload = emptyMap(),
            progress = emptyMap(),
            completedSteps = 1,
            totalSteps = 1,
            message = "",
            createdBy = actor,
            createdAt = T0,
        )

    private companion object {
        const val PLAYERS = "/api/v1/privacy/players"
        const val WEB_REDIRECT = "$TEST_ISSUER/auth/callback"
        const val USERS = "/api/v1/privacy/users"
        const val DEFAULT_GROUP = "default"
        const val SUFFIX = 8
        const val NO_CONTENT = 204
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
    }
}
