package io.ogwars.cloud.text

/** Every text the API stores or sends in the tag format, with the placeholders it offers and sample values for previews. */
enum class TextField(
    /** The placeholders this text may use, each with the sample value a preview fills in. */
    val samples: Map<String, String> = emptyMap(),
    /** Placeholders a non-empty text must use. */
    val required: Set<String> = emptySet(),
    /** 1.8 caps its length, so its gradients and rainbows take their first colour there (D-0204). */
    val collapsesOnLegacy: Boolean = false,
    /** The legacy characters 1.8 shows of it, codes included. */
    val legacyMaxLength: Int = Int.MAX_VALUE,
    /** Every client sees it as legacy text, as maintenance's version name in the server list, a plain string. */
    val legacyOnly: Boolean = false,
    /** The most characters it may take as chat-component JSON, where every colour change adds some 40. */
    private val maxJsonLength: Int = Int.MAX_VALUE,
) {
    CHAT_PREFIX,
    CHAT_SUFFIX,

    /** Cut before the name colour's code, which a 1.8 team prefix keeps (see [legacyTeamPrefix]). */
    TAB_PREFIX(
        collapsesOnLegacy = true,
        legacyMaxLength = LEGACY_TEAM_PREFIX_LENGTH - LEGACY_CODE_LENGTH,
    ),
    NAME_FORMAT(mapOf(Placeholders.NAME to "Steve"), required = setOf(Placeholders.NAME)),
    MOTD(maxJsonLength = SERVER_LIST_JSON),
    MAINTENANCE_MOTD(maxJsonLength = SERVER_LIST_JSON),
    MAINTENANCE_VERSION_NAME(legacyOnly = true),
    TABLIST_HEADER(TABLIST_SAMPLES),
    TABLIST_FOOTER(TABLIST_SAMPLES),
    MAINTENANCE_KICK_MESSAGE,

    /** What players see when everybody on their server is kicked (D-0206). */
    KICK_MESSAGE,

    /** What a muted player reads who tries to write, and the next two what others punished read (D-0364). */
    MUTE_MESSAGE(PUNISHMENT_SAMPLES + ENDING_SAMPLES),
    PUNISHMENT_KICK_MESSAGE(PUNISHMENT_SAMPLES),
    BAN_MESSAGE(PUNISHMENT_SAMPLES + ENDING_SAMPLES),

    /** Stands for the end of a punishment that never ends. */
    PERMANENT_TEXT,
    NPC_TITLE(NPC_SAMPLES),
    NPC_SUBTITLE(NPC_SAMPLES),
    ;

    init {
        require(samples.keys.containsAll(required)) { "$name must offer the placeholders it requires" }
    }

    /**
     * [source] parsed, or what keeps it from being stored in this field: tag errors first, placeholder errors once
     * the tags parse. An empty text is always allowed.
     */
    fun parse(source: String): ParseResult {
        if (source.isEmpty()) return ParseResult.Valid(RichText.plain(source))
        if (source.length > MAX_LENGTH) return ParseResult.Invalid(listOf(tooLong(source)))
        val characters = characterErrors(source)
        return when (val result = RichText.parse(source)) {
            is ParseResult.Invalid -> {
                invalid(result.errors + characters)
            }

            is ParseResult.Valid -> {
                val errors = characters + placeholderErrors(result.text, source)
                when {
                    errors.isNotEmpty() -> invalid(errors)
                    result.text.toJson().length > maxJsonLength -> invalid(listOf(tooManyColours(source)))
                    else -> result
                }
            }
        }
    }

    private fun characterErrors(source: String): List<TextError> =
        source.indices.mapNotNull { at ->
            val char = source[at]
            when {
                char == SECTION_SIGN -> {
                    TextError(TextErrorCode.SECTION_SIGN, at, 1, "'$SECTION_SIGN' is a legacy code; write tags instead")
                }

                char.isISOControl() && char != '\n' -> {
                    TextError(TextErrorCode.CONTROL_CHARACTER, at, 1, "control character U+%04X".format(char.code))
                }

                else -> {
                    null
                }
            }
        }

    private fun tooManyColours(source: String) =
        TextError(TextErrorCode.TOO_LONG, 0, source.length, "too many colour changes for the server list")

    /** What keeps [source] from being stored in this field; empty when it may be. */
    fun validate(source: String): List<TextError> = (parse(source) as? ParseResult.Invalid)?.errors.orEmpty()

    /** Refuses [source] with an IllegalArgumentException naming [label] and each error. */
    fun require(
        label: String,
        source: String,
    ) {
        val errors = validate(source)
        require(errors.isEmpty()) { "$label: ${errors.describe()}" }
    }

    private fun invalid(errors: List<TextError>) = ParseResult.Invalid(errors.sortedBy(TextError::offset))

    private fun placeholderErrors(
        text: RichText,
        source: String,
    ): List<TextError> {
        val used = text.placeholderNodes()
        val offered = if (samples.isEmpty()) "none" else samples.keys.joinToString { "{$it}" }
        val unknown =
            used.filter { it.name !in samples }.map {
                TextError(
                    TextErrorCode.UNKNOWN_PLACEHOLDER,
                    it.offset,
                    it.name.length + BRACES,
                    "{${it.name}} is no placeholder here; this text offers $offered",
                )
            }
        val missing =
            (required - used.mapTo(mutableSetOf()) { it.name }).map {
                TextError(TextErrorCode.MISSING_PLACEHOLDER, source.length, 0, "this text must show {$it}")
            }
        return unknown + missing
    }

    companion object {
        /** The most characters a stored text or a preview may have (D-0205). */
        const val MAX_LENGTH = 2048

        private const val BRACES = 2
    }
}

/** Clients read 32,767 characters of a server-list answer; the rest leaves room for its version name and counts. */
private const val SERVER_LIST_JSON = 24_000

private val TABLIST_SAMPLES =
    mapOf(
        Placeholders.SERVER to "lobby-1",
        Placeholders.GROUP to "lobby",
        Placeholders.PROXY to "proxy-1",
        Placeholders.ONLINE_PLAYERS to "42",
        Placeholders.MAX_PLAYERS to "500",
        Placeholders.PING to "23",
        Placeholders.PERMISSION_GROUP to "VIP",
    )

private val PUNISHMENT_SAMPLES =
    mapOf(
        Placeholders.NAME to "Steve",
        Placeholders.REASON to "Cheating",
        Placeholders.ID to "1042",
        Placeholders.MODERATOR to "Alex",
    )

private val ENDING_SAMPLES =
    mapOf(Placeholders.UNTIL to "2027-01-31 18:00", Placeholders.LEFT to "6 days 23 hours")

private val NPC_SAMPLES = mapOf(Placeholders.PLAYERS to "42", Placeholders.SERVERS to "3")

/** The placeholder names the stored texts are shown with; node-core and the npc module fill them, so they live here. */
object Placeholders {
    /** The player's name, in a permission group's name format and in what punished players read. */
    const val NAME = "name"

    /** Why a player was punished. */
    const val REASON = "reason"

    /** The number people call a punishment by. */
    const val ID = "id"

    /** Who punished them. */
    const val MODERATOR = "moderator"

    /** Date and time at which a mute or ban ends, in the network's time zone. */
    const val UNTIL = "until"

    /** The time until then. */
    const val LEFT = "left"
    const val SERVER = "server"
    const val GROUP = "group"
    const val PROXY = "proxy"
    const val ONLINE_PLAYERS = "onlinePlayers"
    const val MAX_PLAYERS = "maxPlayers"
    const val PING = "ping"
    const val PERMISSION_GROUP = "permissionGroup"

    /** The live player count of an NPC's target group. */
    const val PLAYERS = "players"

    /** The live server count of an NPC's target group. */
    const val SERVERS = "servers"
}
