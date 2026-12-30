package io.ogwars.cloud.domain.store

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.AuditEntry
import io.ogwars.cloud.domain.audit.AuditFilter
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseClosing
import io.ogwars.cloud.domain.moderation.CaseComment
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.moderation.CaseOutcome
import io.ogwars.cloud.domain.moderation.CaseReport
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.moderation.PlayerNote
import io.ogwars.cloud.domain.network.NetworkSettings
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.permission.PermissionGroup
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.privacy.FormerName
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.retention.RetentionKind
import io.ogwars.cloud.domain.runtime.RuntimeArtifact
import io.ogwars.cloud.domain.scaling.ScalingLogEntry
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.domain.user.Role
import io.ogwars.cloud.domain.user.WebUser
import java.time.Instant
import java.util.UUID

// Ports for persistent state (D-0009); the persistence module implements them.

/** A soft-deleted group, restorable until its purge (D-0043). */
data class DeletedGroup(
    val group: Revisioned<Group>,
    val deletedAt: Instant,
)

interface GroupStore {
    /** Groups that are not soft-deleted, with the version to present when updating them. */
    fun findAll(): List<Revisioned<Group>>

    fun find(id: GroupId): Revisioned<Group>?

    /** Throws [ConflictException] if the id is taken, also by a deleted group awaiting its purge. */
    fun create(group: Group)

    /**
     * Replaces the group, all but its active template, if it still has [expectedVersion]; otherwise throws
     * [StaleUpdateException].
     */
    fun update(
        expectedVersion: Long,
        group: Group,
    )

    /**
     * Makes [versionId] the group's active template (D-0042), also a deleted group's, whose server saves once more as it
     * stops; throws [NoSuchElementException] if there is no such group. Its version stays, since the next save of a running
     * world must not refuse what somebody changes on the group's page.
     */
    fun promoteTemplate(
        id: GroupId,
        versionId: UUID,
    )

    /** False if no active group has [id]; throws [ConflictException] for the network's default group. */
    fun softDelete(
        id: GroupId,
        at: Instant,
    ): Boolean

    /** False if no deleted group has [id]. */
    fun restore(id: GroupId): Boolean

    /** As [promoteTemplate] if the group starts from [from]; false if it does not. */
    fun replaceTemplate(
        id: GroupId,
        from: UUID,
        to: UUID,
    ): Boolean

    /** The ids of all groups at one moment, soft-deleted ones included: whatever may still own objects or a volume. */
    fun allIds(): Set<GroupId>

    /** Every soft-deleted group, whatever its deletion time, oldest deletion first. */
    fun findDeleted(): List<DeletedGroup>

    fun deletedBefore(cutoff: Instant): List<GroupId>

    /**
     * Removes a group soft-deleted before [deletedBefore], with its template versions, NPCs and portals.
     * Returns false if it was restored meanwhile.
     */
    fun purge(
        id: GroupId,
        deletedBefore: Instant,
    ): Boolean
}

/** Refuses a group that does not exist, or one of proxies, where nobody can stand. */
fun GroupStore.requireBackend(id: GroupId) {
    val group = requireNotNull(find(id)) { "Group $id does not exist" }
    group.value.requireBackend()
}

interface NetworkSettingsStore {
    fun load(): Revisioned<NetworkSettings>

    /**
     * Saves if the settings still have [expectedVersion]; otherwise throws [StaleUpdateException]. A new default
     * group must exist, else [IllegalArgumentException].
     */
    fun save(
        expectedVersion: Long,
        settings: NetworkSettings,
    )
}

/** Reads carry the row version, which read models and broadcasts use so nodes can drop stale updates. */
interface PermissionGroupStore {
    fun findAll(): List<Revisioned<PermissionGroup>>

    fun find(id: String): Revisioned<PermissionGroup>?

    fun findDefault(): Revisioned<PermissionGroup>

    /** A new default group takes the flag from the old one. Throws [ConflictException] if the id is taken. */
    fun create(group: PermissionGroup)

    /**
     * As [GroupStore.update]. A group becomes the default by setting [PermissionGroup.isDefault]; the default
     * cannot drop the flag itself ([ConflictException]), another group takes it over.
     */
    fun update(
        expectedVersion: Long,
        group: PermissionGroup,
    )

    /**
     * Moves the group's holders to the default group, permanently, and deletes the group in one transaction
     * (D-0102). Returns the moved players; throws [ConflictException] for the default group.
     */
    fun delete(id: String): List<UUID>
}

interface PlayerStore {
    fun find(uuid: UUID): Player?

    fun findByName(name: String): Player?

    /** The current names of those of [uuids] that were seen. */
    fun names(uuids: Collection<UUID>): Map<UUID, String>

    /** Forgets the player (D-0049); a linked web user keeps the account but loses the link. */
    fun delete(uuid: UUID): Boolean

    /** Every player seen, ordered by uuid after [after]; [namePrefix], ignoring case, and [rank]'s id narrow them. */
    fun list(
        namePrefix: String?,
        after: UUID?,
        limit: Int,
        rank: String? = null,
    ): List<Player>

    /** Players whose name starts with [namePrefix], ignoring case: the one called just that first, then who came last. */
    fun search(
        namePrefix: String,
        limit: Int,
    ): List<Player>

    /** What they were called before, the latest first. */
    fun formerNames(uuid: UUID): List<FormerName>

    /** Creates the player on first sight with [defaultRank], otherwise refreshes name and last-seen. */
    fun recordSeen(
        uuid: UUID,
        name: String,
        at: Instant,
        defaultRank: PlayerRank,
    ): Player

    /** Notes when somebody left, unless they were seen after that. */
    fun recordLeft(
        uuid: UUID,
        at: Instant,
    )

    /** Whether new reports show in a moderator's chat (D-0363); raises the rank version, as their profile tells the nodes. */
    fun setReportNotices(
        uuid: UUID,
        shown: Boolean,
    )

    /** Hides a moderator in game from [at] on or shows them again (D-0363); returns the rank version that says so. */
    fun setHidden(
        uuid: UUID,
        hidden: Boolean,
        at: Instant,
    ): Long

    /** Stores the rank and returns the new rank version. */
    fun updateRank(rank: PlayerRank): Long

    fun withExpiredRanks(
        now: Instant,
        limit: Int,
    ): List<Player>

    /**
     * Moves the player to [defaultGroupId] only if their rank is still expired at [now]; returns the new rank version,
     * or null when an admin changed the rank meanwhile.
     */
    fun resetExpiredRank(
        playerUuid: UUID,
        defaultGroupId: String,
        now: Instant,
    ): Long?
}

interface TemplateVersionStore {
    fun add(version: TemplateVersion)

    fun findByGroup(groupId: GroupId): List<TemplateVersion>

    fun find(id: UUID): TemplateVersion?

    /** Throws [ConflictException] while the version is its group's active one (D-0042). */
    fun delete(id: UUID)

    /**
     * Runs [work] while nobody else, on no replica, does so for that group: parts that a new version counts on must not
     * be cleaned up in the same moment (D-0323). What [work] adds here counts once it returned.
     */
    fun <T> exclusively(
        groupId: GroupId,
        work: () -> T,
    ): T
}

interface NpcStore {
    fun findAll(): List<Revisioned<Npc>>

    fun findByGroup(groupId: GroupId): List<Revisioned<Npc>>

    fun find(id: UUID): Revisioned<Npc>?

    /** Adds [npc] unless its id is taken, as when an in-game create is delivered again. */
    fun create(npc: Npc)

    /** Saves if the stored NPC still has [expectedVersion]; throws [StaleUpdateException] otherwise. */
    fun update(
        expectedVersion: Long,
        npc: Npc,
    )

    fun delete(id: UUID)
}

interface PortalStore {
    fun findAll(): List<Revisioned<Portal>>

    fun findByGroup(groupId: GroupId): List<Revisioned<Portal>>

    fun find(id: UUID): Revisioned<Portal>?

    /**
     * Adds [portal] unless its id is taken, as when an in-game create is delivered again. Throws [ConflictException]
     * when its group has another one of that name.
     */
    fun create(portal: Portal)

    /**
     * Saves if the stored portal still has [expectedVersion]; throws [StaleUpdateException] otherwise, and
     * [ConflictException] when its group has another one of that name.
     */
    fun update(
        expectedVersion: Long,
        portal: Portal,
    )

    fun delete(id: UUID)
}

interface PunishmentTemplateStore {
    /** By name. */
    fun findAll(): List<Revisioned<PunishmentTemplate>>

    fun find(id: UUID): Revisioned<PunishmentTemplate>?

    /** Whatever the case it is written in. */
    fun findByName(name: String): Revisioned<PunishmentTemplate>?

    /** Throws [NameTakenException] when there is another one of that name. */
    fun create(template: PunishmentTemplate)

    /** Saves if it still has [expectedVersion]; throws [StaleUpdateException] otherwise, and [NameTakenException] as [create]. */
    fun update(
        expectedVersion: Long,
        template: PunishmentTemplate,
    )

    /** Punishments by it stay, with the network's text; chat rules that used it only hold back from then on. */
    fun delete(id: UUID)
}

interface ChatRuleStore {
    /** By name. */
    fun findAll(): List<Revisioned<ChatRule>>

    fun find(id: UUID): Revisioned<ChatRule>?

    /** Throws [NameTakenException] when there is another one of that name. */
    fun create(rule: ChatRule)

    /** Saves if it still has [expectedVersion]; throws [StaleUpdateException] otherwise, and [NameTakenException] as [create]. */
    fun update(
        expectedVersion: Long,
        rule: ChatRule,
    )

    fun delete(id: UUID)
}

/** Whoever is muted or banned gets a new rank version with every change, since their profile tells the nodes (D-0364). */
interface PunishmentStore {
    /**
     * Punishes a player for what [sentence] makes of their earlier punishments by [templateId], lifted ones included, and
     * returns it; what [sentence] throws refuses it. One whose [id] is there already stays as it is, as when an in-game
     * order is delivered again. Throws [NoSuchElementException] for a player who was never seen.
     */
    fun add(
        id: UUID,
        playerUuid: UUID,
        by: Moderator,
        at: Instant,
        templateId: UUID?,
        caseId: UUID? = null,
        sentence: (earlier: List<Punishment>) -> Sentence,
    ): Punishment

    fun find(id: UUID): Punishment?

    /** The player's mutes and bans that still run at [now]. */
    fun running(
        playerUuid: UUID,
        now: Instant,
    ): List<Punishment>

    /**
     * Ends every one of [kind] that ran at [at] already; returns how many. The same call again counts those it ended
     * before, so an in-game order that is delivered twice, or late, ends nothing newer.
     */
    fun lift(
        playerUuid: UUID,
        kind: PunishmentKind,
        by: Moderator,
        at: Instant,
    ): Int

    /** Lets a running one end at [endsAt]; throws [ConflictException] when it is over at [now] or would end before that anyway. */
    fun shorten(
        id: UUID,
        endsAt: Instant,
        now: Instant,
    ): Punishment

    /** Newest first, below [before]; ids are UUIDv7, so this is the order in which they were given (D-0064). */
    fun list(
        filter: PunishmentFilter,
        now: Instant,
        before: UUID?,
        limit: Int,
    ): List<Punishment>

    /**
     * Forgets the player's punishments, but keeps what runs at [now]: it goes once it is over
     * ([io.ogwars.cloud.domain.retention.RetentionKind.ERASED_PUNISHMENT], D-0365). Returns how many it found.
     */
    fun erase(
        playerUuid: UUID,
        now: Instant,
    ): Int
}

/** Who joined from where, as fingerprints alone; they go with the player's record when that is erased (D-0365). */
interface AddressStore {
    /** Does nothing for a player without a record. */
    fun record(
        playerUuid: UUID,
        fingerprint: ByteArray,
        at: Instant,
    )

    /** Where a player joined from, the latest first. */
    fun of(playerUuid: UUID): List<JoinedAddress>

    /** Others who joined from there as well, the latest first; addresses of more than [maxAccounts] do not count. */
    fun sharing(
        playerUuid: UUID,
        maxAccounts: Int,
    ): List<Sharing>
}

data class JoinedAddress(
    /** In hexadecimal digits. */
    val fingerprint: String,
    val joinedAt: Instant,
)

data class Sharing(
    val playerUuid: UUID,
    val playerName: String,
    val joinedAt: Instant,
)

/** They go with the player's record when that is erased. */
interface PlayerNoteStore {
    /** Returns it as it is stored; throws [NoSuchElementException] for a player who was never seen. */
    fun add(note: PlayerNote): PlayerNote

    /** Newest first. */
    fun list(
        playerUuid: UUID,
        limit: Int = Int.MAX_VALUE,
    ): List<PlayerNote>

    /** Those about others that somebody wrote, newest first. */
    fun writtenBy(author: Actor): List<PlayerNote>

    /** False when the player has no such note. */
    fun delete(
        playerUuid: UUID,
        id: UUID,
    ): Boolean
}

/** Which pictures and videos the cases have; [CaseFile.objectKey] is where they are. */
interface CaseFileStore {
    /**
     * Throws [NoSuchElementException] without such a case, and [ConflictException] for one that has [most] already.
     */
    fun add(
        file: CaseFile,
        most: Int,
    )

    fun find(id: UUID): CaseFile?

    /** The first one first. */
    fun list(caseId: UUID): List<CaseFile>

    /** Those on every case about somebody. */
    fun about(playerUuid: UUID): List<CaseFile>

    /** Those that somebody added, on any case. */
    fun addedBy(author: Actor): List<CaseFile>

    /** Which of these there are. */
    fun known(ids: Collection<UUID>): Set<UUID>

    fun delete(id: UUID): Boolean
}

/** They go with the player's record when that is erased, as do the lines they wrote in other cases (D-0365). */
interface CaseStore {
    /**
     * Adds the report to the case about [playerUuid] that is not closed yet, or opens one of the id [caseId]. A [report] of
     * an id that is there already changes nothing, as when an in-game one is delivered again. Throws
     * [AlreadyReportedException] when that case has the same one, and [NoSuchElementException] for a player who was never seen.
     */
    fun report(
        caseId: UUID,
        playerUuid: UUID,
        report: NewReport,
    ): Case

    /** How often somebody reported others since [since]. */
    fun countReports(
        reporter: UUID,
        since: Instant,
    ): Int

    fun find(id: UUID): Case?

    fun findByNumber(number: Long): Case?

    /** The one the report of this id became part of. */
    fun findByReport(reportId: UUID): Case?

    /** The one about the player that is not closed yet. */
    fun openAbout(playerUuid: UUID): Case?

    /** Newest first, below [before]; ids are UUIDv7 (D-0064). */
    fun list(
        filter: CaseFilter,
        before: UUID?,
        limit: Int,
    ): List<Case>

    fun count(filter: CaseFilter): Int

    /** Gives it to [holder], or back when null, if it still has [expectedVersion]; throws [StaleUpdateException] otherwise. */
    fun hold(
        id: UUID,
        expectedVersion: Long,
        holder: CaseHolder?,
        at: Instant,
    ): Case

    /** As [hold], for good. */
    fun close(
        id: UUID,
        expectedVersion: Long,
        closing: CaseClosing,
    ): Case

    fun delete(id: UUID): Boolean

    /** The first one first, as with everything below. */
    fun reports(caseId: UUID): List<CaseReport>

    /** Those that somebody sent. */
    fun reportsBy(reporter: UUID): List<CaseReport>

    /** Those with what the player tried to write when a chat rule punished them (D-0366). */
    fun heldBackOf(playerUuid: UUID): List<CaseReport>

    /** Returns it as it is stored; throws [NoSuchElementException] without such a case. */
    fun addComment(comment: CaseComment): CaseComment

    fun comments(caseId: UUID): List<CaseComment>

    /** Those on cases about the player. */
    fun commentsAbout(playerUuid: UUID): List<CaseComment>

    /** Those that somebody wrote, on any case. */
    fun commentsBy(author: Actor): List<CaseComment>

    fun deleteComment(
        caseId: UUID,
        id: UUID,
    ): Boolean

    fun chat(caseId: UUID): List<ChatLine>

    /**
     * What somebody wrote, or read in private, as far as any case holds it. Of a case about them it leaves out whom they
     * wrote with in private, since only whoever reported them comes into question.
     */
    fun chatOf(playerUuid: UUID): List<ChatLine>

    /**
     * Reports from before [before] whose chat nobody added yet, and those from a minute before it once more, since some
     * lines take longer than the report. Those of players come first, whatever plugins send.
     */
    fun reportsWithoutChat(before: Instant): List<ChatWanted>

    /** Adds what of [lines] is not there yet, but nothing of players who were erased. */
    fun addChat(
        report: ChatWanted,
        lines: Collection<ChatLine>,
        at: Instant,
    )

    /** Those somebody works on, with when that person was last around. */
    fun held(): List<Held>

    /** Notes that the holders of these are around. */
    fun holdersSeen(
        ids: Collection<UUID>,
        at: Instant,
    )

    /** What became of somebody's reports that they were not told yet. */
    fun untold(reporter: UUID): List<ReportOutcome>

    fun told(
        reports: Collection<UUID>,
        at: Instant,
    )
}

data class NewReport(
    val id: UUID,
    /** Null when a chat rule punished for [heldBack], and for a plugin's of [pluginGroup]. */
    val reporter: UUID?,
    val reason: String,
    val at: Instant,
    /** Where the reported player was. */
    val serverId: UUID? = null,
    /** What they tried to write (D-0366). */
    val heldBack: String? = null,
    /** Whose server the plugin runs on that reported them (D-0364). */
    val pluginGroup: String? = null,
)

/** A report whose case still lacks what was written before it. */
data class ChatWanted(
    val reportId: UUID,
    val caseId: UUID,
    val reportedAt: Instant,
    val playerUuid: UUID,
    val playerName: String,
    /** Where they were then. */
    val serverId: UUID?,
    /** Null once they were erased, and where a chat rule punished. */
    val reporterName: String?,
)

data class Held(
    val case: Case,
    val seenAt: Instant,
)

data class ReportOutcome(
    val reportId: UUID,
    val playerName: String,
    val outcome: CaseOutcome,
)

/** The same player or plugin reported the same person for the same reason, or a plugin too often, while the case is open. */
class AlreadyReportedException(
    message: String,
) : ConflictException(message)

interface JobStore {
    fun create(job: Job)

    fun find(id: UUID): Job?

    /** Saves if the stored job still has [Job.version]; returns it with the new version or throws [StaleUpdateException]. */
    fun update(job: Job): Job

    /** Queued and running jobs, oldest first, for a new leader to resume. */
    fun findActive(): List<Job>

    /** Those of [kinds], newest first, starting below [before]; ids are UUIDv7, so this is creation order (D-0064). */
    fun list(
        kinds: Set<String>,
        before: UUID?,
        limit: Int,
    ): List<Job>
}

interface AuditLogStore {
    /** An entry whose id is there already stays as it is, so what Kafka tells twice stands once. */
    fun append(entry: AuditEntry)

    /** Entries matching [filter], newest first, below [before]; ids are UUIDv7 (D-0064). */
    fun list(
        filter: AuditFilter,
        before: UUID?,
        limit: Int,
    ): List<AuditEntry>

    /** Every entry a user or player caused, was the target of or is mentioned in, newest first (D-0049, D-0330). */
    fun about(person: Person): List<AuditEntry>
}

/** Records that outlive an erasure: audit entries, job and template authors, what moderators wrote (D-0049). */
interface PseudonymStore {
    /** Replaces a user or player with [pseudonym], also in what audit entries and people say (D-0330); returns how often. */
    fun pseudonymise(
        person: Person,
        pseudonym: String,
    ): Int

    /** Takes the name off what somebody decided and wrote, which keeps their id; nobody works on their cases any more. */
    fun forgetName(actor: Actor)

    /** Where people's own words name a user or player, the oldest first, but for private messages. */
    fun mentions(person: Person): List<Mention>
}

/** What somebody wrote about somebody else, or named them in. */
data class Mention(
    /** Of what holds it. */
    val id: UUID,
    val place: MentionPlace,
    val text: String,
    val writtenAt: Instant,
)

enum class MentionPlace { PUNISHMENT, NOTE, CASE_COMMENT, CASE_FILE, CASE_CHAT, HELD_BACK, PLUGIN_REPORT }

interface ScalingLogStore {
    fun append(entry: ScalingLogEntry)

    /** Newest first, below [before], optionally for one group. */
    fun list(
        groupId: GroupId?,
        before: UUID?,
        limit: Int,
    ): List<ScalingLogEntry>
}

interface RuntimeArtifactStore {
    fun findByProfile(profileId: String): List<RuntimeArtifact>

    /** The profiles that have artifacts, also ones OgCloud no longer has. */
    fun profileIds(): Set<String>

    fun save(artifact: RuntimeArtifact)

    fun delete(
        profileId: String,
        path: String,
    )
}

/** Batched deletes for the cleanup loop (D-0043). */
interface RetentionStore {
    /** For dry runs: how many records of [kind] are older than [cutoff]. */
    fun countOlderThan(
        kind: RetentionKind,
        cutoff: Instant,
    ): Long

    /** Deletes up to [limit] records of [kind] older than [cutoff]; returns how many. */
    fun deleteOlderThan(
        kind: RetentionKind,
        cutoff: Instant,
        limit: Int,
    ): Int
}

/** The record changed since it was read; reload and decide again. */
class StaleUpdateException(
    message: String,
) : RuntimeException(message)

/**
 * Runs [attempt] again after a [StaleUpdateException], so it rereads the record and applies its change on top
 * (D-0069). Null when the record kept changing for [attempts] tries.
 */
inline fun <T : Any> retryOnStale(
    attempts: Int,
    attempt: () -> T,
): T? {
    repeat(attempts) {
        try {
            return attempt()
        } catch (_: StaleUpdateException) {
            // Changed meanwhile; the next attempt rereads it.
        }
    }
    return null
}

/** The change conflicts with current state, e.g. it would leave the network without an owner. */
open class ConflictException(
    message: String,
) : RuntimeException(message)

/** Something else has the name already. */
class NameTakenException(
    message: String,
) : ConflictException(message)

interface WebUserStore {
    fun find(id: UUID): Revisioned<WebUser>?

    /** By username or email, ignoring case. */
    fun findByLogin(login: String): WebUser?

    /** The user linked to the Minecraft account [playerUuid], if any (D-0106). */
    fun findByLinkedPlayer(playerUuid: UUID): Revisioned<WebUser>?

    /** Ordered by id, i.e. by creation (D-0064), starting after [after]. */
    fun list(
        after: UUID?,
        limit: Int,
    ): List<Revisioned<WebUser>>

    /** Throws [ConflictException] if the username or email is taken. */
    fun create(user: WebUser)

    /** Creates [owner] unless an owner exists, atomically across API replicas; false if one does (D-0094). */
    fun createFirstOwner(owner: WebUser): Boolean

    fun ownerExists(): Boolean

    /** Holds the user's row until the caller's transaction ends, so changes to their sign-in factors take turns. */
    fun lockForUpdate(id: UUID)

    /** What they and their email were called before, the newest first; [update] keeps them. */
    fun formerNames(id: UUID): List<FormerName>

    /**
     * Replaces the user if it still has [expectedVersion], else throws [StaleUpdateException]. Throws
     * [ConflictException] if the change would leave no enabled owner or reuse a taken username or email.
     */
    fun update(
        expectedVersion: Long,
        user: WebUser,
    )

    fun setPasswordHash(
        id: UUID,
        passwordHash: String,
    )

    /** Notes when the user last signed in, which is no change to the account's version. */
    fun recordSignIn(
        id: UUID,
        at: Instant,
    )

    /** Throws [ConflictException] for the last enabled owner. */
    fun delete(id: UUID)
}

interface RoleStore {
    /** Built-in roles first, with the permissions defined in code (D-0089). */
    fun findAll(): List<Revisioned<Role>>

    fun find(id: String): Revisioned<Role>?

    /** Throws [ConflictException] if the id is taken. */
    fun create(role: Role)

    /** As [GroupStore.update]; built-in roles cannot change ([ConflictException]). */
    fun update(
        expectedVersion: Long,
        role: Role,
    )

    /** Throws [ConflictException] for built-in roles and roles still assigned to users. */
    fun delete(id: String)
}

/** A user's TOTP secret, encrypted by the API under [keyId] (D-0097). */
data class StoredTotp(
    val userId: UUID,
    val keyId: String,
    val encryptedSecret: ByteArray,
    val confirmedAt: Instant? = null,
    val lastUsedStep: Long? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is StoredTotp &&
            userId == other.userId &&
            keyId == other.keyId &&
            encryptedSecret.contentEquals(other.encryptedSecret) &&
            confirmedAt == other.confirmedAt &&
            lastUsedStep == other.lastUsedStep

    override fun hashCode(): Int = userId.hashCode()
}

interface TotpStore {
    fun find(userId: UUID): StoredTotp?

    /** Starts an enrollment, replacing an unconfirmed one; false while a confirmed one exists. */
    fun startEnrollment(totp: StoredTotp): Boolean

    /** Confirms the enrollment with the step its first code used; false if there is none. */
    fun confirm(
        userId: UUID,
        at: Instant,
        step: Long,
    ): Boolean

    /** The keys stored secrets are encrypted under. */
    fun keyIds(): Set<String>

    /** Every enrollment whose secret is encrypted under another key than [keyId]. */
    fun notUnder(keyId: String): List<StoredTotp>

    /** Replaces the encrypted secret of [stored]; false when the enrollment was removed or started anew meanwhile. */
    fun reseal(
        stored: StoredTotp,
        keyId: String,
        encryptedSecret: ByteArray,
    ): Boolean

    /** Records [step] as used if it is newer than the last one; false for a replayed code. */
    fun markUsed(
        userId: UUID,
        step: Long,
    ): Boolean

    fun delete(userId: UUID)
}
