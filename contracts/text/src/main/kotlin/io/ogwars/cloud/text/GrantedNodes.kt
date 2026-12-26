package io.ogwars.cloud.text

/**
 * The permission nodes a rank holds, matched alike in game, in the gateway and in the API (D-0326): capitals do not
 * matter, `*` grants every node and `plugin.*` every node below `plugin`.
 */
class GrantedNodes(
    nodes: Iterable<String>,
) {
    private val granted = nodes.mapTo(HashSet()) { it.lowercase() }

    fun grants(node: String): Boolean {
        if (ALL in granted) return true
        val asked = node.lowercase()
        return asked in granted || parents(asked).any { "$it.$ALL" in granted }
    }

    /** For `a.b.c`: `a` and `a.b`. */
    private fun parents(node: String) =
        node.indices
            .asSequence()
            .filter { node[it] == '.' }
            .map { node.substring(0, it) }

    companion object {
        private const val ALL = "*"

        /** Refuses a node whose `*` would match nothing, such as `plugin*` or `*.fly`. */
        fun require(node: String) {
            require(node.isNotBlank()) { "A permission node must not be blank" }
            require(ALL !in node.removeSuffix(".$ALL") || node == ALL) {
                "'$node': '*' stands alone or ends a node after a dot, as in 'essentials.*'"
            }
        }
    }
}
