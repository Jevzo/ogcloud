package io.ogwars.cloud.vanilla

/**
 * Runs OgCloud's part of a hook inside Minecraft's own loops, where an exception would end the server tick or a
 * player's login. As Bukkit does with a plugin's listener, the failure is logged and the server goes on.
 */
class HookGuard(
    private val warn: (String, Throwable) -> Unit,
) {
    fun run(
        what: String,
        hook: () -> Unit,
    ) = ask(what, Unit, hook)

    fun <T> ask(
        what: String,
        fallback: T,
        hook: () -> T,
    ): T =
        try {
            hook()
        } catch (e: Exception) {
            warn("OgCloud could not handle $what", e)
            fallback
        }
}
