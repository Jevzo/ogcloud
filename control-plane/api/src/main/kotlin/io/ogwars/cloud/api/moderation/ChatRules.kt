package io.ogwars.cloud.api.moderation

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.audit.NotAudited
import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.REPLACES_ALL
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.moderation.ChatCheck
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.moderation.RulePunishment
import io.ogwars.cloud.domain.punishment.ModerationSettings
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.text.ChatFilter
import io.ogwars.cloud.text.Written
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.util.UUID

enum class ChatRuleKind { WORDS, LINKS, REPEATS, CAPITALS }

data class RulePunishmentSettings(
    val templateId: UUID,
    @field:Schema(description = "After how many messages", minimum = "1", maximum = "${RulePunishment.MAX_HITS}")
    val hits: Int,
    @field:Schema(description = "Within how long they count", minimum = "1", maximum = "${RulePunishment.MAX_MINUTES}")
    val withinMinutes: Int,
)

/** Which of these a rule needs hangs on its kind; the others are ignored. */
data class ChatRuleSettings(
    /** One per network, whatever its case; also what the cases it opens are about. */
    @field:Schema(minLength = 1, maxLength = ModerationSettings.MAX_REPORT_REASON)
    val name: String,
    val enabled: Boolean,
    val kind: ChatRuleKind,
    @field:ArraySchema(
        arraySchema =
            Schema(
                description =
                    "For `WORDS`: words or phrases, found also where their letters are drawn out, replaced by " +
                        "look-alikes or set apart. A `*` at the start or the end stands for anything",
            ),
        schema = Schema(maxLength = ChatFilter.Words.MAX_LENGTH, pattern = ChatFilter.Words.PATTERN),
        maxItems = ChatCheck.MAX_WORDS,
    )
    val words: List<String>,
    @field:ArraySchema(
        arraySchema = Schema(description = "For `LINKS`: addresses that may be written, with whatever is below them"),
        schema = Schema(pattern = ChatCheck.ADDRESS_PATTERN),
        maxItems = ChatCheck.MAX_ADDRESSES,
    )
    val allowedAddresses: List<String>,
    @field:Schema(
        description = "For `REPEATS`: how long a player may not say the same again on a server",
        minimum = "1",
        maximum = "${ChatCheck.MAX_REPEAT_SECONDS}",
    )
    val repeatSeconds: Int?,
    @field:Schema(
        description = "For `CAPITALS`: from which share of the letters on, in percent",
        minimum = "1",
        maximum = "${ChatCheck.ALL}",
    )
    val capitalPercent: Int?,
    @field:Schema(
        description = "For `CAPITALS`: messages with fewer letters pass",
        minimum = "1",
        maximum = "${ChatCheck.MAX_LETTERS}",
    )
    val capitalLetters: Int?,
    @field:Schema(description = "What whoever keeps trying gets; `null` only holds the messages back")
    val punishment: RulePunishmentSettings?,
) {
    fun toDomain(id: UUID) =
        ChatRule(
            id,
            name.trim(),
            enabled,
            check(),
            punishment?.let { RulePunishment(it.templateId, it.hits, Duration.ofMinutes(it.withinMinutes.toLong())) },
        )

    fun check(): ChatCheck =
        when (kind) {
            ChatRuleKind.WORDS -> {
                ChatCheck.Words(words.map(String::trim))
            }

            ChatRuleKind.LINKS -> {
                ChatCheck.Links(allowedAddresses.map { it.trim().lowercase() })
            }

            ChatRuleKind.REPEATS -> {
                ChatCheck.Repeats(Duration.ofSeconds(needed(repeatSeconds, "repeatSeconds").toLong()))
            }

            ChatRuleKind.CAPITALS -> {
                ChatCheck.Capitals(
                    needed(capitalPercent, "capitalPercent"),
                    needed(capitalLetters, "capitalLetters"),
                )
            }
        }

    private fun needed(
        value: Int?,
        field: String,
    ) = requireNotNull(value) { "A rule of the kind $kind needs $field" }

    companion object {
        fun of(rule: ChatRule): ChatRuleSettings {
            val check = rule.check
            val capitals = check as? ChatCheck.Capitals
            return ChatRuleSettings(
                rule.name,
                rule.enabled,
                check.kind,
                (check as? ChatCheck.Words)?.words.orEmpty(),
                (check as? ChatCheck.Links)?.allowed.orEmpty(),
                (check as? ChatCheck.Repeats)?.within?.toSeconds()?.toInt(),
                capitals?.percent,
                capitals?.letters,
                rule.punishment?.let { RulePunishmentSettings(it.templateId, it.hits, it.within.toMinutes().toInt()) },
            )
        }

        private val ChatCheck.kind get() =
            when (this) {
                is ChatCheck.Words -> ChatRuleKind.WORDS
                is ChatCheck.Links -> ChatRuleKind.LINKS
                is ChatCheck.Repeats -> ChatRuleKind.REPEATS
                is ChatCheck.Capitals -> ChatRuleKind.CAPITALS
            }
    }
}

data class ChatRuleView(
    val id: UUID,
    val settings: ChatRuleSettings,
    val version: Long,
)

data class TryChatRuleRequest(
    val settings: ChatRuleSettings,
    @field:Schema(maxLength = ChatFilter.MAX_TEXT)
    val text: String,
)

data class TryChatRuleView(
    @field:Schema(description = "Whether the rule holds the message back; for `REPEATS`, when it is said again")
    val held: Boolean,
    @field:Schema(description = "The listed word or the address it is held back for; `null` for the message as a whole")
    val part: String?,
)

data class CreateChatRuleRequest(
    val settings: ChatRuleSettings,
)

data class UpdateChatRuleRequest(
    val settings: ChatRuleSettings,
    /** The version read; a stale one is refused with 409 (D-0069). */
    val version: Long,
)

private fun ChatCheck.find(text: String): ChatFilter.Found? =
    when (this) {
        is ChatCheck.Words -> ChatFilter.Words(words).find(text)
        is ChatCheck.Links -> ChatFilter.Links(allowed).find(text)
        is ChatCheck.Repeats -> ChatFilter.gist(Written(text))?.let { ChatFilter.Found() }
        is ChatCheck.Capitals -> ChatFilter.Capitals(percent, letters).find(text)
    }

private fun Revisioned<ChatRule>.toView() = ChatRuleView(value.id, ChatRuleSettings.of(value), revision)

/** What nobody may write; every change reaches the servers, which hold it back (D-0366). */
@Service
class ChatRules(
    private val rules: ChatRuleStore,
    private val templates: PunishmentTemplateStore,
    private val announcements: Announcements,
    private val ids: IdGenerator,
) {
    fun list(): List<Revisioned<ChatRule>> = rules.findAll()

    fun get(id: UUID): Revisioned<ChatRule> =
        rules.find(id) ?: throw NoSuchElementException("Chat rule $id does not exist")

    fun create(
        actor: Actor,
        rule: (UUID) -> ChatRule,
    ): Revisioned<ChatRule> {
        val created = validated(rule(ids.next()))
        require(rules.findAll().size < ChatRule.MAX_RULES) { "At most ${ChatRule.MAX_RULES} chat rules" }
        rules.create(created)
        announcements.chatRule(actor, created.id)
        return get(created.id)
    }

    fun update(
        actor: Actor,
        expectedVersion: Long,
        rule: ChatRule,
    ): Revisioned<ChatRule> {
        get(rule.id)
        rules.update(expectedVersion, validated(rule))
        announcements.chatRule(actor, rule.id)
        return get(rule.id)
    }

    fun delete(
        actor: Actor,
        id: UUID,
    ) {
        get(id)
        rules.delete(id)
        announcements.chatRule(actor, id, deleted = true)
    }

    private fun validated(rule: ChatRule) =
        rule.apply {
            requireValid()
            punishment?.let {
                require(templates.find(it.templateId) != null) {
                    "Punishment template ${it.templateId} does not exist"
                }
            }
        }
}

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping("/api/v1/chat-rules")
class ChatRuleController(
    private val rules: ChatRules,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List the chat rules", description = "What servers hold back of what players write.")
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping
    fun list(): List<ChatRuleView> = rules.list().map { it.toView() }

    @Operation(summary = "Get a chat rule")
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): ChatRuleView = rules.get(id).toView()

    @Operation(summary = "Create a chat rule")
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody request: CreateChatRuleRequest,
    ): ChatRuleView {
        val created = rules.create(actors.current(), request.settings::toDomain)
        notes.named(created.value.name, created.value.id)
        return created.toView()
    }

    @Operation(summary = "Change a chat rule", description = REPLACES_ALL)
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @PutMapping("/{id}")
    fun update(
        @PathVariable id: UUID,
        @RequestBody request: UpdateChatRuleRequest,
    ): ChatRuleView {
        val before = rules.get(id).value
        val after = rules.update(actors.current(), request.version, request.settings.toDomain(id))
        notes.changed(ChatRuleSettings.of(before), ChatRuleSettings.of(after.value))
        return after.toView()
    }

    @Operation(summary = "Delete a chat rule", description = "Its cases and punishments stay.")
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) {
        notes.named(rules.get(id).value.name)
        rules.delete(actors.current(), id)
    }

    @Operation(
        summary = "Try a message on a chat rule",
        description = "The rule need not be saved, and its name and punishment do not matter.",
    )
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @NotAudited
    @PostMapping("/try")
    fun attempt(
        @RequestBody request: TryChatRuleRequest,
    ): TryChatRuleView {
        require(request.text.length <= ChatFilter.MAX_TEXT) { "At most ${ChatFilter.MAX_TEXT} characters" }
        val found =
            request.settings
                .check()
                .also(ChatCheck::requireValid)
                .find(request.text)
        return TryChatRuleView(found != null, found?.part)
    }
}
