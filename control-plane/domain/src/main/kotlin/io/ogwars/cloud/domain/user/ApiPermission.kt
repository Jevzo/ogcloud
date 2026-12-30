package io.ogwars.cloud.domain.user

/** What a web user or machine client may do through the API; [scope] is also the OAuth scope (D-0092). */
enum class ApiPermission(
    val scope: String,
) {
    OVERVIEW_READ("overview:read"),
    SERVERS_READ("servers:read"),
    SERVERS_COMMAND("servers:command"),
    GROUPS_READ("groups:read"),
    GROUPS_WRITE("groups:write"),
    PLAYERS_READ("players:read"),
    PLAYERS_WRITE("players:write"),
    MODERATION_READ("moderation:read"),

    /** Work on cases, and what moderators write for each other (D-0363). */
    MODERATION_WRITE("moderation:write"),

    /** Punishment templates and how players are told (D-0364). */
    MODERATION_CONFIGURE("moderation:configure"),
    PUNISHMENTS_MUTE("punishments:mute"),
    PUNISHMENTS_KICK("punishments:kick"),
    PUNISHMENTS_BAN("punishments:ban"),

    /** Beside one of the three above: a reason and a length of one's own. */
    PUNISHMENTS_CUSTOM("punishments:custom"),
    PUNISHMENTS_LIFT("punishments:lift"),

    /** Punishing even those who are protected from it. */
    PUNISHMENTS_OVERRIDE("punishments:override"),
    NETWORK_READ("network:read"),
    NETWORK_WRITE("network:write"),
    PERMISSIONS_READ("permissions:read"),
    PERMISSIONS_WRITE("permissions:write"),
    TEMPLATES_READ("templates:read"),
    TEMPLATES_WRITE("templates:write"),
    NPCS_READ("npcs:read"),
    NPCS_WRITE("npcs:write"),
    PORTALS_READ("portals:read"),
    PORTALS_WRITE("portals:write"),
    LOGS_READ("logs:read"),
    USERS_READ("users:read"),
    USERS_WRITE("users:write"),
    ROLES_READ("roles:read"),
    ROLES_WRITE("roles:write"),
    OAUTH_CLIENTS_READ("oauth-clients:read"),
    OAUTH_CLIENTS_WRITE("oauth-clients:write"),
    PRIVACY_EXPORT("privacy:export"),
    PRIVACY_ERASE("privacy:erase"),
    ;

    val area: String get() = scope.substringBefore(':')

    val readOnly: Boolean get() = scope.endsWith(":read")

    companion object {
        private val byScope = entries.associateBy(ApiPermission::scope)

        /** Null for scopes that are not permissions, such as `openid`. */
        fun fromScope(scope: String): ApiPermission? = byScope[scope]

        /** Parses permissions given by a caller; unknown ones are an error, not ignored. */
        fun parse(scopes: Collection<String>): Set<ApiPermission> =
            scopes.map { fromScope(it) ?: throw IllegalArgumentException("Unknown permission '$it'") }.toSet()
    }
}

/** Areas the built-in admin role lacks (D-0089); custom roles may still grant them. */
private val OWNER_ONLY_AREAS = setOf("users", "roles", "oauth-clients", "privacy")

/** Roles whose permissions are defined here rather than in the database (D-0089); V2 seeds their ids. */
enum class BuiltInRole(
    val id: String,
    val permissions: Set<ApiPermission>,
) {
    OWNER("owner", ApiPermission.entries.toSet()),
    ADMIN("admin", ApiPermission.entries.filterNot { it.area in OWNER_ONLY_AREAS }.toSet()),
    MODERATOR(
        "moderator",
        setOf(
            ApiPermission.OVERVIEW_READ,
            ApiPermission.SERVERS_READ,
            ApiPermission.SERVERS_COMMAND,
            ApiPermission.PLAYERS_READ,
            ApiPermission.PLAYERS_WRITE,
            ApiPermission.MODERATION_READ,
            ApiPermission.MODERATION_WRITE,
            ApiPermission.PUNISHMENTS_MUTE,
            ApiPermission.PUNISHMENTS_KICK,
            ApiPermission.PUNISHMENTS_BAN,
            ApiPermission.PUNISHMENTS_CUSTOM,
            ApiPermission.PUNISHMENTS_LIFT,
            ApiPermission.GROUPS_READ,
            ApiPermission.PERMISSIONS_READ,
            ApiPermission.LOGS_READ,
        ),
    ),
    VIEWER("viewer", ApiPermission.entries.filter(ApiPermission::readOnly).toSet()),
    ;

    companion object {
        fun find(id: String): BuiltInRole? = entries.firstOrNull { it.id == id }
    }
}
