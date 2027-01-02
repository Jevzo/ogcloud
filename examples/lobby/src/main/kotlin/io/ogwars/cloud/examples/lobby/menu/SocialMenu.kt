package io.ogwars.cloud.examples.lobby.menu

import io.ogwars.cloud.examples.api.Party
import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.player.Players
import io.ogwars.cloud.examples.core.player.Switch
import io.ogwars.cloud.examples.lobby.Lobby
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.SkullMeta
import java.util.UUID
import java.util.concurrent.CompletableFuture

/**
 * Friends and the party, to see and to manage. Everything it does is one of the commands players could type, so the
 * proxy checks it and answers in the chat.
 */
internal class SocialMenu(
    private val lobby: Lobby,
) {
    private val players = Players(lobby.clock)

    private enum class Tab(
        val icon: Material,
    ) {
        FRIENDS(Material.PLAYER_HEAD),
        REQUESTS(Material.WRITABLE_BOOK),
        PARTY(Material.CAKE),
        SWITCHES(Material.COMPARATOR),
    }

    fun open(player: Player) = friends(player, 0)

    private fun friends(
        player: Player,
        page: Int,
    ): Unit =
        people(player, lobby.network.friends.of(player.uniqueId)) { friends, names, serverOf ->
            val menu = frame(player, Tab.FRIENDS)
            menu.pages(friends, page, { friends(player, it) }) { friend ->
                val key = if (friend.online) "friends.online" else "friends.offline"
                val name = names.getValue(friend.id)
                val head = head(friend.id, friend.name, key, "friend" to name, "server" to serverOf(friend))
                head to { friend(player, friend, name) }
            }
            if (friends.isEmpty()) menu.put(MIDDLE, lobby.item(Material.SNOWBALL, "friends.empty"))
            menu.put(ACTION, lobby.item(Material.NAME_TAG, "friends.add")) {
                player.closeInventory()
                player.sendMessage(
                    lobby.texts.line("friends.add.how").clickEvent(ClickEvent.suggestCommand("/friend add ")),
                )
            }
            menu.openFor(player)
        }

    /** What to do with one friend. */
    private fun friend(
        player: Player,
        friend: Person,
        name: Component,
    ) {
        val menu = Menu(lobby, lobby.texts.of("friend", "friend" to name), SMALL)
        val back = { friends(player, 0) }
        if (friend.online) {
            menu.command(player, ROW + 1, Material.ENDER_PEARL, "friend.jump", "friend jump ${friend.name}")
            menu.command(player, ROW + 3, Material.CAKE, "friend.invite", "party invite ${friend.name}")
        }
        menu.command(player, ROW + 5, Material.BARRIER, "friend.remove", "friend remove ${friend.name}", back, true)
        menu.put(ROW + 7, lobby.item(Material.ARROW, "back")) { back() }
        menu.openFor(player)
    }

    private fun requests(
        player: Player,
        page: Int,
    ): Unit =
        people(player, lobby.network.friends.requests(player.uniqueId)) { requests, names, _ ->
            val menu = frame(player, Tab.REQUESTS)
            menu.pages(requests, page, { requests(player, it) }) { asking ->
                head(asking.id, asking.name, "requests.one", "player" to names.getValue(asking.id)) to { click ->
                    val answer = if (click.sure) "deny" else "accept"
                    menu.run(player, "friend $answer ${asking.name}") { requests(player, page) }
                }
            }
            if (requests.isEmpty()) menu.put(MIDDLE, lobby.item(Material.SNOWBALL, "requests.empty"))
            menu.openFor(player)
        }

    private fun party(
        player: Player,
        page: Int,
    ): Unit =
        lobby.then(player, lobby.network.parties.of(player.uniqueId)) { found ->
            val party = found.orElse(null)
            if (party == null) {
                val menu = frame(player, Tab.PARTY)
                menu.put(MIDDLE, lobby.item(Material.SNOWBALL, "party.empty"))
                menu.openFor(player)
            } else {
                party(player, party, page)
            }
        }

    private fun party(
        player: Player,
        party: Party,
        page: Int,
    ): Unit =
        people(player, CompletableFuture.completedFuture(party.members)) { members, names, serverOf ->
            val menu = frame(player, Tab.PARTY)
            val again = { party(player, page) }
            val mine = party.owner == player.uniqueId
            menu.pages(members, page, { party(player, it) }) { member ->
                val key =
                    when {
                        member.id == party.owner -> "party.owner"
                        member.online -> "party.member"
                        else -> "party.away"
                    }
                val name = names.getValue(member.id)
                val head = head(member.id, member.name, key, "player" to name, "server" to serverOf(member))
                val manage = { _: Click -> member(player, member, name) }
                head to manage.takeIf { mine && member.id != player.uniqueId }
            }
            if (mine) {
                val isPublic = party.code.isPresent
                if (isPublic) {
                    menu.command(player, LAST + 2, Material.ENDER_EYE, "party.make-private", "party private", again)
                    menu.command(player, LAST + 3, Material.BELL, "party.announce", "party announce", again)
                } else {
                    menu.command(player, LAST + 2, Material.ENDER_PEARL, "party.make-public", "party public", again)
                }
                menu.command(player, LAST + 6, Material.TNT, "party.disband", "party disband", again, true)
            } else {
                menu.command(player, LAST + 2, Material.ENDER_PEARL, "party.follow", "party follow", again)
            }
            menu.command(player, LAST + 5, Material.OAK_DOOR, "party.leave", "party leave", again, true)
            menu.openFor(player)
        }

    /** What its owner may do with one member of a party. */
    private fun member(
        player: Player,
        member: Person,
        name: Component,
    ) {
        val menu = Menu(lobby, lobby.texts.of("member", "player" to name), SMALL)
        val back = { party(player, 0) }
        val promote = "party promote ${member.name}"
        menu.command(player, ROW + 2, Material.GOLDEN_HELMET, "member.promote", promote, back, true)
        menu.command(player, ROW + 4, Material.BARRIER, "member.kick", "party kick ${member.name}", back, true)
        menu.put(ROW + 6, lobby.item(Material.ARROW, "back")) { back() }
        menu.openFor(player)
    }

    private fun switches(player: Player): Unit =
        lobby.then(player, lobby.database.run { players.switches(it, player.uniqueId) }) { switches ->
            val menu = frame(player, Tab.SWITCHES)
            switches.entries.forEachIndexed { index, (switch, on) ->
                val name = switch.name.lowercase()
                val icon = if (on) Material.LIME_DYE else Material.GRAY_DYE
                val key = "switches.$name.${if (on) "on" else "off"}"
                menu.command(player, MIDDLE - 2 + index * 2, icon, key, "friend toggle $name", { switches(player) })
            }
            menu.openFor(player)
        }

    private fun frame(
        player: Player,
        open: Tab,
    ): Menu {
        val menu = Menu(lobby, lobby.texts.of("social"), ROWS)
        Tab.entries.forEachIndexed { index, tab ->
            val item = lobby.item(tab.icon, "social.${tab.name.lowercase()}").glint(tab == open)
            menu.put(1 + index * 2, item) {
                when (tab) {
                    Tab.FRIENDS -> friends(player, 0)
                    Tab.REQUESTS -> requests(player, 0)
                    Tab.PARTY -> party(player, 0)
                    Tab.SWITCHES -> switches(player)
                }
            }
        }
        return menu
    }

    /** Goes on once [people] are there, with their names in colour and the names of the servers they are on. */
    private fun people(
        player: Player,
        people: CompletableFuture<List<Person>>,
        next: (List<Person>, Map<UUID, Component>, (Person) -> String) -> Unit,
    ) {
        val all =
            people.thenCompose { found ->
                lobby.names.of(found).thenCombine(lobby.places.names()) { names, servers ->
                    Triple(found, names, servers)
                }
            }
        lobby.then(player, all) { (found, names, servers) ->
            next(found, names) { person -> servers[person.serverId.orElse(null)].orEmpty() }
        }
    }

    /** As many of [all] as fit on page [page], with arrows to the others. */
    private fun Menu.pages(
        all: List<Person>,
        page: Int,
        turn: (Int) -> Unit,
        item: (Person) -> Pair<ItemStack, ((Click) -> Unit)?>,
    ) {
        all.drop(page * PAGE).take(PAGE).forEachIndexed { index, person ->
            val (look, onClick) = item(person)
            put(ROW + index, look, onClick)
        }
        if (page > 0) put(LAST, lobby.item(Material.ARROW, "page.back")) { turn(page - 1) }
        if (all.size >
            (page + 1) * PAGE
        ) {
            put(LAST + ROW - 1, lobby.item(Material.ARROW, "page.next")) { turn(page + 1) }
        }
    }

    /** A button for a command, after which the menu shows what came of it; one that is hard to undo wants Shift. */
    private fun Menu.command(
        player: Player,
        slot: Int,
        icon: Material,
        key: String,
        command: String,
        then: (() -> Unit)? = null,
        careful: Boolean = false,
    ) = put(slot, lobby.item(icon, key)) { click ->
        if (!careful || click.sure) run(player, command, then)
    }

    private fun Menu.run(
        player: Player,
        command: String,
        then: (() -> Unit)?,
    ) {
        lobby.network.run(player.uniqueId, command)
        if (then == null) {
            player.closeInventory()
            return
        }
        // The proxy needs a moment to do it, and does not say when it is done.
        lobby.server.scheduler.runTaskLater(lobby.plugin, Runnable { if (isOpenFor(player)) then() }, MOMENT)
    }

    private fun head(
        player: UUID,
        name: String,
        key: String,
        vararg values: Pair<String, Any>,
    ): ItemStack {
        val head = ItemStack(Material.PLAYER_HEAD)
        head.editMeta(SkullMeta::class.java) { it.playerProfile = lobby.server.createProfile(player, name) }
        return lobby.item(head, key, *values)
    }

    private companion object {
        const val ROWS = 6
        const val SMALL = 3
        const val PAGE = 4 * ROW
        const val LAST = 5 * ROW
        const val ACTION = LAST + 4
        const val MIDDLE = 2 * ROW + 4
        const val MOMENT = 10L
    }
}
