package io.ogwars.cloud.api.audit

import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** What differs between two versions of a record, by the API's names for its fields (D-0330). */
@Component
class AuditChanges(
    private val json: JsonMapper,
) {
    /** One entry per changed field; the values of [unshown] fields, such as personal ones, and of long ones stay out. */
    fun between(
        before: Any,
        after: Any,
        unshown: Set<String> = emptySet(),
    ): Map<String, String> {
        val old = fields(json.valueToTree(before))
        val new = fields(json.valueToTree(after))
        return (old.keys + new.keys)
            .filter { old[it] != new[it] }
            .associateWith { if (it in unshown) CHANGED else describe(old[it], new[it]) }
    }

    private fun fields(
        node: JsonNode,
        path: String = "",
    ): Map<String, JsonNode> =
        when {
            node.isNull -> {
                emptyMap()
            }

            node.isObject -> {
                node
                    .properties()
                    .filterNot { (name, _) -> path.isEmpty() && name == VERSION }
                    .flatMap { (name, value) -> fields(value, if (path.isEmpty()) name else "$path.$name").entries }
                    .associate { it.toPair() }
            }

            else -> {
                mapOf(path to node)
            }
        }

    private fun describe(
        old: JsonNode?,
        new: JsonNode?,
    ): String {
        if (old?.isArray == true && new?.isArray == true) {
            val before = old.values().map { it.asString() }.toSet()
            val after = new.values().map { it.asString() }.toSet()
            return ((after - before).map { "+$it" } + (before - after).map { "-$it" }).joinToString()
        }
        val values = listOf(shown(old), shown(new))
        return if (values.any { it.length > MAX_SHOWN }) CHANGED else values.joinToString(" \u2192 ")
    }

    private fun shown(value: JsonNode?) = value?.asString()?.ifEmpty { "\"\"" } ?: NOTHING

    private companion object {
        /** Counts the changes itself. */
        const val VERSION = "version"
        const val CHANGED = "changed"
        const val NOTHING = "nothing"
        const val MAX_SHOWN = 100
    }
}

/** Lets an endpoint say what its audit entry cannot tell from the path: what it created, ran or changed (D-0330). */
@Component
class AuditNotes(
    private val request: HttpServletRequest,
    private val changes: AuditChanges,
) {
    /** What the request created or reached, where the path does not name it; [type] unless it is the path's own. */
    fun target(
        id: Any,
        type: String? = null,
    ) {
        request.setAttribute(TARGET, id.toString())
        type?.let { request.setAttribute(TYPE, it) }
    }

    fun details(details: Map<String, String>) = request.setAttribute(DETAILS, detailsOf(request) + details)

    /** The name of a record that was created or deleted, with its [id] where the path does not hold it yet. */
    fun named(
        name: String,
        id: Any? = null,
    ) {
        id?.let { target(it) }
        details(mapOf("name" to name))
    }

    fun changed(
        before: Any,
        after: Any,
        personal: Set<String> = emptySet(),
    ) = details(changes.between(before, after, personal))

    companion object {
        private val TARGET = "${AuditNotes::class.java.name}.target"
        private val TYPE = "${AuditNotes::class.java.name}.type"
        private val DETAILS = "${AuditNotes::class.java.name}.details"

        internal fun targetOf(request: HttpServletRequest): String? = request.getAttribute(TARGET) as? String

        internal fun typeOf(request: HttpServletRequest): String? = request.getAttribute(TYPE) as? String

        @Suppress("UNCHECKED_CAST") // Only [details] sets it.
        internal fun detailsOf(request: HttpServletRequest): Map<String, String> =
            request.getAttribute(DETAILS) as? Map<String, String> ?: emptyMap()
    }
}
