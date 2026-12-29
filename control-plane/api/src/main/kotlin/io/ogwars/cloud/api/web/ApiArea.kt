package io.ogwars.cloud.api.web

/** What the API's operations are grouped by, in the contract and in the reference made from it. */
object ApiArea {
    const val OVERVIEW = "Overview"
    const val SERVERS = "Servers"
    const val GROUPS = "Groups"
    const val TEMPLATES = "Templates"
    const val PLAYERS = "Players"
    const val MODERATION = "Moderation"
    const val PERMISSION_GROUPS = "Permission groups"
    const val NPCS = "NPCs"
    const val PORTALS = "Portals"
    const val NETWORK = "Network"
    const val TEXTS = "Texts"
    const val ACTIVITY = "Activity"
    const val EVENTS = "Events"
    const val USERS = "Users"
    const val ROLES = "Roles"
    const val OAUTH_CLIENTS = "OAuth clients"
    const val PRIVACY = "Privacy"
    const val ACCOUNT = "Own account"
    const val SIGN_IN = "Sign-in pages"
}

/** What the contract says about calls that an owner's rank protects from everybody else. */
const val OWNERS_AMONG_THEMSELVES = "Only owners can do this to an owner."

/** What the contract says about changes that replace whole settings. */
const val REPLACES_ALL = "It replaces all settings: one that is left out counts as `null`."
