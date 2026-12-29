package io.ogwars.cloud.api.privacy

import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.api.auth.ActiveLogin
import io.ogwars.cloud.api.auth.Logins
import io.ogwars.cloud.api.auth.Owners
import io.ogwars.cloud.api.auth.mfa.PasskeyView
import io.ogwars.cloud.api.auth.mfa.Passkeys
import io.ogwars.cloud.api.auth.mfa.TotpService
import io.ogwars.cloud.api.auth.users.UserView
import io.ogwars.cloud.api.auth.users.toView
import io.ogwars.cloud.api.cases.CaseChatLineView
import io.ogwars.cloud.api.cases.CaseCommentView
import io.ogwars.cloud.api.cases.CaseFileView
import io.ogwars.cloud.api.cases.CaseFiles
import io.ogwars.cloud.api.cases.CaseReportView
import io.ogwars.cloud.api.cases.CaseView
import io.ogwars.cloud.api.cases.toView
import io.ogwars.cloud.api.link.MinecraftLinks
import io.ogwars.cloud.api.live.PlayerView
import io.ogwars.cloud.api.live.toView
import io.ogwars.cloud.api.logs.AuditEntryView
import io.ogwars.cloud.api.logs.toView
import io.ogwars.cloud.api.moderation.PlayerNoteView
import io.ogwars.cloud.api.moderation.toView
import io.ogwars.cloud.api.punishments.PunishmentView
import io.ogwars.cloud.api.punishments.toView
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.privacy.FormerName
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.privacy.Pseudonymizer
import io.ogwars.cloud.domain.privacy.UsedName
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.MentionPlace
import io.ogwars.cloud.domain.store.PlayerNoteStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PseudonymStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.WebUser
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class PlayerExport(
    /** Null once they were erased, which a running mute or ban outlives (D-0365). */
    val player: PlayerView?,
    val formerNames: List<FormerNameView>,
    /** Where they joined from lately. */
    val addresses: List<JoinedAddressView>,
    val linkedUserId: UUID?,
    /** As a moderator, whether new reports show in their chat. */
    val reportNotices: Boolean,
    /** As a moderator, since when they are hidden in game. */
    val hiddenSince: Instant?,
    /** Every mute, kick and ban they got, the newest first. */
    val punishments: List<PunishmentView>,
    /** What moderators wrote about them for each other. */
    val notes: List<PlayerNoteView>,
    /** Those about them, without who reported them. */
    val cases: List<CaseView>,
    /** The pictures and videos on those; they are on the cases themselves. */
    val caseFiles: List<CaseFileView>,
    /** What the team wrote on those. */
    val caseComments: List<CaseCommentView>,
    /** Those they sent. */
    val reports: List<CaseReportView>,
    /** What they tried to write when a chat rule punished them for it. */
    val heldBack: List<CaseReportView>,
    /** What cases hold of what they wrote, or read in private; those about them do not say with whom. */
    val chat: List<CaseChatLineView>,
    val moderation: ModerationExport,
    /** Where people named them in what is not listed above. */
    val mentions: List<MentionView>,
    val auditEntries: List<AuditEntryView>,
)

data class UserExport(
    val user: UserView,
    val formerNames: List<FormerNameView>,
    val totpEnabled: Boolean,
    val passkeys: List<PasskeyView>,
    val logins: List<ActiveLogin>,
    val moderation: ModerationExport,
    /** Where the team named them. */
    val mentions: List<MentionView>,
    val auditEntries: List<AuditEntryView>,
)

/** What somebody did as a moderator. */
data class ModerationExport(
    /** Those that they gave or lifted. */
    val punishmentsGiven: List<PunishmentView>,
    /** What they wrote about players. */
    val notesWritten: List<PlayerNoteView>,
    /** Those that they work on or closed. */
    val cases: List<CaseView>,
    val caseCommentsWritten: List<CaseCommentView>,
    val caseFilesAdded: List<CaseFileView>,
)

data class FormerNameView(
    val name: String,
    val usedUntil: Instant,
)

data class JoinedAddressView(
    /** A keyed hash of the address, which itself is not stored (D-0365). */
    val fingerprint: String,
    /** The last time from there. */
    val joinedAt: Instant,
)

/** Leaves out who wrote it, since that is somebody else's. */
data class MentionView(
    val place: MentionPlace,
    val text: String,
    val writtenAt: Instant,
)

/**
 * Exports everything stored about a player or web user, and erases it (D-0049, D-0107). Records that must stay,
 * such as audit entries, keep a pseudonym instead of the person's id; every export and erasure is audited.
 */
@Service
class Privacy(
    private val players: PlayerStore,
    private val sessions: SessionStore,
    private val addresses: AddressStore,
    private val punishments: PunishmentStore,
    private val notes: PlayerNoteStore,
    private val cases: CaseStore,
    private val files: CaseFiles,
    private val users: WebUserStore,
    private val audit: AuditLogStore,
    private val pseudonyms: PseudonymStore,
    private val readModels: ReadModelStore,
    private val links: MinecraftLinks,
    private val totp: TotpService,
    private val passkeys: Passkeys,
    private val logins: Logins,
    private val owners: Owners,
    private val pseudonymizer: Pseudonymizer,
    private val trail: AuditTrail,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    fun exportPlayer(
        actor: Actor,
        uuid: UUID,
    ): PlayerExport {
        val player = players.find(uuid)
        val punished = punishments(PunishmentFilter(playerUuid = uuid))
        if (player == null && punished.isEmpty()) {
            throw NoSuchElementException("Nothing is stored about player $uuid")
        }
        val person = playerAs(uuid, player)
        val written = notes.list(uuid)
        val chat = cases.chatOf(uuid)
        val comments = cases.commentsAbout(uuid)
        val listed = listOf(punished.map { it.id }, written.map { it.id }, chat.map { it.id }, comments.map { it.id })
        val export =
            PlayerExport(
                player = player?.toView(sessions.get(uuid)?.value),
                formerNames = players.formerNames(uuid).map { it.toView() },
                addresses = addresses.of(uuid).map { JoinedAddressView(it.fingerprint, it.joinedAt) },
                linkedUserId = users.findByLinkedPlayer(uuid)?.value?.id,
                reportNotices = player?.reportNotices ?: false,
                hiddenSince = player?.hiddenSince,
                punishments = punished,
                notes = written.map { it.toView() },
                cases = cases(CaseFilter(playerUuid = uuid)),
                caseFiles = files.about(uuid).map { it.toView() },
                caseComments = comments.map { it.toView() },
                reports = cases.reportsBy(uuid).map { it.toView() },
                heldBack = cases.heldBackOf(uuid).map { it.toView() },
                chat = chat.map { it.toView() },
                moderation = moderationBy(Actor(ActorType.PLAYER, uuid.toString()), uuid),
                mentions = mentionsOf(person, listed.flatten().toSet()),
                auditEntries = audit.about(person).map { it.toView() },
            )
        trail.record(actor, "GET $PRIVACY$PLAYER", TARGET_TYPE, uuid.toString())
        return export
    }

    private fun playerAs(
        uuid: UUID,
        player: Player?,
    ) = Person(
        uuid.toString(),
        player?.let { UsedName.inTurn(it.firstSeenAt, players.formerNames(uuid), it.name) }.orEmpty(),
    )

    /** [player] is the account they play with. */
    private fun moderationBy(
        moderator: Actor,
        player: UUID?,
    ): ModerationExport {
        val held = cases(CaseFilter(heldBy = CaseHolder(Moderator(moderator, null), player)))
        return ModerationExport(
            punishmentsGiven = punishments(PunishmentFilter(moderator = moderator)),
            notesWritten = notes.writtenBy(moderator).map { it.toView() },
            cases = held + cases(CaseFilter(closedBy = moderator)),
            caseCommentsWritten = cases.commentsBy(moderator).map { it.toView() },
            caseFilesAdded = files.addedBy(moderator).map { it.toView() },
        )
    }

    /** But for those in what is [listed] already. */
    private fun mentionsOf(
        person: Person,
        listed: Set<UUID> = emptySet(),
    ) = pseudonyms
        .mentions(person)
        .filter { it.id !in listed }
        .map { MentionView(it.place, it.text, it.writtenAt) }

    private fun cases(filter: CaseFilter) =
        cases.list(filter, before = null, limit = Int.MAX_VALUE).map { it.toView(viewer = null) }

    private fun punishments(filter: PunishmentFilter): List<PunishmentView> {
        val now = clock.instant()
        return punishments.list(filter, now, before = null, limit = Int.MAX_VALUE).map { it.toView(now, viewer = null) }
    }

    /**
     * Refused while the player is online, since the next heartbeat would store them again. A mute or ban that still runs
     * outlives this, without their name, until it ends (D-0365).
     */
    fun erasePlayer(
        actor: Actor,
        uuid: UUID,
    ) {
        if (sessions.get(uuid) != null) throw ConflictException("Player $uuid is online; erase them once they leave")
        val pseudonym = pseudonymizer.pseudonym(uuid.toString())
        val person = playerAs(uuid, players.find(uuid))
        val pictures = files.about(uuid).map(CaseFile::objectKey)
        val stored =
            transactions.execute {
                // First, since it waits for whoever punishes them right now, which has to be found next.
                val known = players.delete(uuid)
                val deleted = punishments.erase(uuid, clock.instant()) > 0 || known
                val pseudonymised = pseudonyms.pseudonymise(person, pseudonym)
                (deleted || pseudonymised > 0).also {
                    if (it) recordErasure(actor, "POST $PRIVACY$PLAYER$ERASURE", uuid.toString(), pseudonym)
                }
            }
        if (stored == true) files.discard(pictures)
        // Last, since the controller writes it from the database; also when an attempt before got no further.
        readModels.delete(ReadModelKind.PLAYER_PROFILE, uuid.toString())
        if (stored != true) throw NoSuchElementException("Nothing is stored about player $uuid")
    }

    fun exportUser(
        actor: Actor,
        id: UUID,
    ): UserExport {
        val user = users.find(id) ?: throw NoSuchElementException("User $id does not exist")
        val person = user.value.asPerson()
        val export =
            UserExport(
                user = user.toView(links.linkedNames(listOf(user.value)).values.firstOrNull()),
                formerNames = users.formerNames(id).map { it.toView() },
                totpEnabled = totp.isEnrolled(id),
                passkeys = passkeys.list(id).map(PasskeyView::of),
                logins = logins.stored(id),
                moderation = moderationBy(Actor(ActorType.USER, id.toString()), user.value.linkedPlayerUuid),
                mentions = mentionsOf(person),
                auditEntries = audit.about(person).map { it.toView() },
            )
        trail.record(actor, "GET $PRIVACY$USER", TARGET_TYPE, id.toString())
        return export
    }

    /** Deletes the account with its passkeys, TOTP and logins; non-owners never erase owners (D-0094). */
    fun eraseUser(
        actor: Actor,
        id: UUID,
    ) {
        val user = users.find(id) ?: throw NoSuchElementException("User $id does not exist")
        owners.requireMayManage(actor, user.value)
        val pseudonym = pseudonymizer.pseudonym(id.toString())
        val person = user.value.asPerson()
        transactions.executeWithoutResult {
            users.delete(id)
            passkeys.deleteAll(id)
            logins.revokeUser(id)
            pseudonyms.pseudonymise(person, pseudonym)
            recordErasure(actor, "POST $PRIVACY$USER$ERASURE", id.toString(), pseudonym)
        }
    }

    private fun WebUser.asPerson(): Person {
        // Only an email holds an @, and the two change apart.
        val (emails, usernames) = users.formerNames(id).partition { '@' in it.name }
        val names = UsedName.inTurn(createdAt, usernames, username) + UsedName.inTurn(createdAt, emails, email)
        return Person(id.toString(), names, plays = false)
    }

    private fun FormerName.toView() = FormerNameView(name, usedUntil)

    // The entry itself must not name the erased person, even when they erased themselves.
    private fun recordErasure(
        actor: Actor,
        action: String,
        identifier: String,
        pseudonym: String,
    ) = trail.record(if (actor.id == identifier) actor.copy(id = pseudonym) else actor, action, TARGET_TYPE, pseudonym)

    companion object {
        const val PRIVACY = "/api/v1/privacy"
        const val PLAYER = "/players/{uuid}"
        const val USER = "/users/{id}"
        const val ERASURE = "/erasure"
        private const val TARGET_TYPE = "privacy"
    }
}
