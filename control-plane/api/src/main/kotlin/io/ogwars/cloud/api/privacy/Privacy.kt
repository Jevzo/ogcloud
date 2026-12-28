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
import io.ogwars.cloud.domain.privacy.Pseudonymizer
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.ConflictException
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
import java.util.UUID

data class PlayerExport(
    /** Null once they were erased, which a running mute or ban outlives (D-0365). */
    val player: PlayerView?,
    val linkedUserId: UUID?,
    /** Every mute, kick and ban they got, the newest first. */
    val punishments: List<PunishmentView>,
    /** Those of others that they gave or lifted. */
    val punishmentsGiven: List<PunishmentView>,
    /** What moderators wrote about them for each other. */
    val notes: List<PlayerNoteView>,
    /** What they wrote about others. */
    val notesWritten: List<PlayerNoteView>,
    /** Those about them, without who reported them. */
    val cases: List<CaseView>,
    /** Those they sent. */
    val reports: List<CaseReportView>,
    /** What cases hold of what they wrote, or read in private. */
    val chat: List<CaseChatLineView>,
    val caseCommentsWritten: List<CaseCommentView>,
    val auditEntries: List<AuditEntryView>,
)

data class UserExport(
    val user: UserView,
    val totpEnabled: Boolean,
    val passkeys: List<PasskeyView>,
    val logins: List<ActiveLogin>,
    /** Those that they gave or lifted. */
    val punishmentsGiven: List<PunishmentView>,
    /** What they wrote about players. */
    val notesWritten: List<PlayerNoteView>,
    val caseCommentsWritten: List<CaseCommentView>,
    val auditEntries: List<AuditEntryView>,
)

/**
 * Exports everything stored about a player or web user, and erases it (D-0049, D-0107). Records that must stay,
 * such as audit entries, keep a pseudonym instead of the person's id; every export and erasure is audited.
 */
@Service
class Privacy(
    private val players: PlayerStore,
    private val sessions: SessionStore,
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
        val export =
            PlayerExport(
                player?.toView(sessions.get(uuid)?.value),
                users.findByLinkedPlayer(uuid)?.value?.id,
                punished,
                givenBy(ActorType.PLAYER, uuid),
                notes.list(uuid).map { it.toView() },
                writtenBy(ActorType.PLAYER, uuid),
                cases
                    .list(CaseFilter(playerUuid = uuid), before = null, limit = Int.MAX_VALUE)
                    .map { it.toView(viewer = null) },
                cases.reportsBy(uuid).map { it.toView() },
                cases.chatOf(uuid).map { it.toView() },
                commentsBy(ActorType.PLAYER, uuid),
                audit.about(uuid.toString(), setOfNotNull(player?.name)).map { it.toView() },
            )
        trail.record(actor, "GET $PRIVACY$PLAYER", TARGET_TYPE, uuid.toString())
        return export
    }

    private fun givenBy(
        type: ActorType,
        id: UUID,
    ) = punishments(PunishmentFilter(moderator = Actor(type, id.toString())))

    private fun writtenBy(
        type: ActorType,
        id: UUID,
    ) = notes.writtenBy(Actor(type, id.toString())).map { it.toView() }

    private fun commentsBy(
        type: ActorType,
        id: UUID,
    ) = cases.commentsBy(Actor(type, id.toString())).map { it.toView() }

    private fun punishments(filter: PunishmentFilter): List<PunishmentView> {
        val now = clock.instant()
        return punishments.list(filter, now, before = null, limit = Int.MAX_VALUE).map { it.toView(now) }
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
        val names = setOfNotNull(players.find(uuid)?.name)
        val pictures = files.about(uuid).map(CaseFile::objectKey)
        val stored =
            transactions.execute {
                // First, since it waits for whoever punishes them right now, which has to be found next.
                val known = players.delete(uuid)
                val deleted = punishments.erase(uuid, clock.instant()) > 0 || known
                val pseudonymised = pseudonyms.pseudonymise(uuid.toString(), pseudonym, names)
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
        val export =
            UserExport(
                user.toView(links.linkedNames(listOf(user.value)).values.firstOrNull()),
                totp.isEnrolled(id),
                passkeys.list(id).map(PasskeyView::of),
                logins.stored(id),
                givenBy(ActorType.USER, id),
                writtenBy(ActorType.USER, id),
                commentsBy(ActorType.USER, id),
                audit.about(id.toString(), user.value.names()).map { it.toView() },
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
        transactions.executeWithoutResult {
            users.delete(id)
            passkeys.deleteAll(id)
            logins.revokeUser(id)
            pseudonyms.pseudonymise(id.toString(), pseudonym, user.value.names())
            recordErasure(actor, "POST $PRIVACY$USER$ERASURE", id.toString(), pseudonym)
        }
    }

    private fun WebUser.names() = setOf(username, email)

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
