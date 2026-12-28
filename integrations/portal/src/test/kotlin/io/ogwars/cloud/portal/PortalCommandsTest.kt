package io.ogwars.cloud.portal

import io.ogwars.cloud.contracts.events.v1.GroupType
import io.ogwars.cloud.contracts.events.v1.RoutingStrategy
import io.ogwars.cloud.contracts.node.v1.GroupInfo
import io.ogwars.cloud.contracts.node.v1.Portal
import io.ogwars.cloud.contracts.node.v1.PortalChangeRequest
import io.ogwars.cloud.node.core.command.CommandSender
import io.ogwars.cloud.node.core.command.CommandTree
import io.ogwars.cloud.node.core.command.prefixed
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.world.PlayerPlaces
import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.RichText
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.CompletableFuture.failedFuture

/** An admin stands before a wall at z 10, paints on it with the wand and names what they painted. */
class PortalCommandsTest {
    private val messages = Messages.load()
    private val blocks = NotedBlocks()
    private val later = Later()
    private val stored = mutableListOf<Portal>()
    private var groups: CompletableFuture<List<GroupInfo>> =
        completedFuture(
            listOf("bedwars" to GroupType.GROUP_TYPE_DYNAMIC, "proxy" to GroupType.GROUP_TYPE_PROXY).map { (id, type) ->
                GroupInfo
                    .newBuilder()
                    .setGroupId(id)
                    .setGroupType(type)
                    .build()
            },
        )
    private val queries: NodeQueries =
        mockk<NodeQueries> {
            every { portals("lobby") } answers { completedFuture(stored.toList()) }
            every { groups() } answers { this@PortalCommandsTest.groups }
        }
    private var here = Position(WORLD, 1.5, 64.0, 0.5, 0f, 0f)
    private val teleports = mutableListOf<Position>()
    private val places =
        object : PlayerPlaces {
            override fun position(player: UUID) = here

            override fun teleport(
                player: UUID,
                to: Position,
            ) = (to.world == WORLD).also { if (it) teleports += to }
        }
    private val hub: PortalHub<String> =
        PortalHub(blocks, queries, "lobby", places, { _, _, _ -> }, later.scheduler, later.clock)
    private val wands = PortalWands(hub, blocks, later.scheduler, later.clock)
    private val given = mutableListOf<UUID>()
    private val sent = mutableListOf<PortalChangeRequest>()
    private var connected = true
    private val commands =
        PortalCommands(hub, wands, messages, "lobby", places, queries, given::add) {
            sent += it.build()
            connected
        }
    private val tree = CommandTree(messages, commands.subcommands, Message.INFO)
    private val player = UUID.randomUUID()
    private val admin = Admin(player)

    private class Admin(
        override val player: UUID?,
    ) : CommandSender {
        val replies = mutableListOf<RichText>()

        override fun hasPermission(node: String) = true

        override fun reply(text: RichText) {
            replies += text
        }
    }

    init {
        hub.moved(PortalViewer(player, here, onGround = true, "admin"))
    }

    private fun run(line: String) = tree.execute(admin, line.split(" "))

    private fun prefixed(
        message: Message,
        vararg values: Pair<String, Any?>,
    ) = messages.prefixed(message, *values)

    private fun failed(why: Message) = prefixed(Message.FAILED, "error" to messages.text(why))

    private fun click(
        yaw: Float = 0f,
        rightClick: Boolean = true,
    ) = wands.clicked(player, "admin", here.eyes().copy(yaw = yaw), rightClick) {
        if (it.z >= 10 || it.y < 64) BlockKind.Solid else BlockKind.Open
    }

    private fun keep(vararg portals: Portal) {
        stored.clear()
        stored += portals
        hub.reload().join()
    }

    @Test
    fun `what is painted becomes a portal of this group`() {
        run("portal wand nether")
        click().shouldBeNull()
        run("portal create Arena bedwars least_filled")

        given.shouldContainExactly(player)
        val portal = sent.single().create
        sent.single().actingPlayerUuid shouldBe player.toString()
        portal.groupId shouldBe "lobby"
        portal.name shouldBe "Arena"
        portal.place.rowsList.shouldContainExactly("#")
        portal.place.z shouldBe 9
        portal.target.groupId shouldBe "bedwars"
        portal.target.routingStrategy shouldBe RoutingStrategy.ROUTING_STRATEGY_LEAST_FILLED
        admin.replies.last() shouldBe prefixed(Message.PORTAL_CHANGE_SENT)
        wands.draws(player) shouldBe false
    }

    @Test
    fun `the painted blocks stay in view until the portal had its time to come`() {
        run("portal wand nether")
        click()
        run("portal create arena bedwars")
        blocks.sent.clear()

        keep(
            sent
                .single()
                .create
                .toBuilder()
                .setPortalId("new")
                .build(),
        )
        later.runOnce()

        // Drawn as a portal of the group, and nothing of it is given back when the drawing ends.
        blocks.sent.shouldContainExactly("admin sees NETHER_X 1", "admin sees NETHER_X 1")
    }

    @Test
    fun `what the API did not save comes back onto the wand, and the admin is told`() {
        run("portal wand nether")
        click()
        run("portal create arena bedwars")
        repeat(4) { later.runOnce() }
        wands.draws(player) shouldBe false

        later.runOnce()

        admin.replies.last() shouldBe prefixed(Message.PORTAL_DRAWING_KEPT)
        run("portal create arena2 bedwars")
        sent.map { it.create.place }.distinct().size shouldBe 1
    }

    @Test
    fun `an edit that was not saved comes back too, and one that was does not`() {
        keep(gate())
        run("portal edit gate")
        click(rightClick = false)
        run("portal save")
        val changed = sent.single().update.place
        repeat(5) { later.runOnce() }
        admin.replies.last() shouldBe prefixed(Message.PORTAL_DRAWING_KEPT)

        run("portal save")
        keep(gate().toBuilder().setPlace(changed).build())
        repeat(5) { later.runOnce() }
        admin.replies.last() shouldBe prefixed(Message.PORTAL_CHANGE_SENT)
        wands.draws(player) shouldBe false
    }

    @Test
    fun `whoever paints something new or left meanwhile gets nothing back`() {
        run("portal wand nether")
        click()
        run("portal create arena bedwars")
        run("portal wand end")
        repeat(5) { later.runOnce() }
        admin.replies.last() shouldBe prefixed(Message.PORTAL_DRAWING_STARTED)
        wands.place(player).shouldBeNull()
    }

    @Test
    fun `a name that is taken or none, an unknown group and a proxy group are refused before anything is sent`() {
        keep(gate(z = 9))
        run("portal wand nether")
        click()

        run("portal create GATE bedwars")
        run("portal create great,gate bedwars")
        run("portal create arena skywars")
        run("portal create arena proxy")
        run("portal create arena bedwars sideways")

        sent.shouldBeEmpty()
        admin.replies.takeLast(5).shouldContainExactly(
            prefixed(Message.PORTAL_NAME_TAKEN, "portal" to "gate"),
            prefixed(Message.PORTAL_NAME_INVALID),
            failed(Message.ERROR_UNKNOWN_GROUP),
            failed(Message.ERROR_UNKNOWN_GROUP),
            prefixed(Message.STRATEGY_INVALID, "strategy" to "sideways"),
        )
    }

    @Test
    fun `without the gateway the drawing stays for another try`() {
        run("portal wand nether")
        click()
        groups = failedFuture(IllegalStateException("away"))
        run("portal create arena bedwars")
        admin.replies.last() shouldBe failed(Message.ERROR_UNAVAILABLE)

        groups = completedFuture(listOf(GroupInfo.newBuilder().setGroupId("bedwars").build()))
        connected = false
        run("portal create arena bedwars")

        admin.replies.last() shouldBe failed(Message.ERROR_NOT_CONNECTED)
        wands.draws(player) shouldBe true
    }

    @Test
    fun `there has to be something painted`() {
        run("portal create arena bedwars")
        run("portal wand end")
        run("portal create arena bedwars")
        run("portal wand sideways")
        run("portal cancel")
        run("portal cancel")

        admin.replies.shouldContainExactly(
            prefixed(Message.PORTAL_DRAWING_NONE),
            prefixed(Message.PORTAL_DRAWING_STARTED),
            prefixed(Message.PORTAL_DRAWING_EMPTY),
            prefixed(Message.PORTAL_KIND_INVALID),
            prefixed(Message.PORTAL_DRAWING_ENDED),
            prefixed(Message.PORTAL_DRAWING_NONE),
        )
    }

    @Test
    fun `an edit sends the blocks alone, and no new portal comes of it`() {
        keep(gate())
        run("portal edit")
        click(rightClick = false)

        run("portal create other bedwars")
        admin.replies.last() shouldBe prefixed(Message.PORTAL_DRAWING_OTHER, "portal" to "gate")
        run("portal save")

        val patch = sent.single().update
        patch.portalId shouldBe "gate-id"
        patch.place.rowsList.shouldContainExactly("###", "#.#", "###")
        patch.hasName() shouldBe false
        patch.hasTarget() shouldBe false
    }

    @Test
    fun `a cancelled edit shows the portal as it was`() {
        keep(gate())
        run("portal edit gate")
        click(rightClick = false)
        blocks.sent.clear()

        run("portal cancel")

        blocks.sent.shouldContainExactly("admin sees NETHER_X 9")
    }

    @Test
    fun `target, rename and delete name the portal, and a new spelling of its own name is no taken one`() {
        keep(gate(), gate(id = "door-id", name = "door", z = 30))

        run("portal target gate bedwars")
        run("portal rename gate GATE")
        run("portal rename gate door")
        run("portal delete")

        sent[0].update.target.groupId shouldBe "bedwars"
        sent[1].update.name shouldBe "GATE"
        sent[2].deletePortalId shouldBe "gate-id"
        admin.replies shouldContain prefixed(Message.PORTAL_NAME_TAKEN, "portal" to "door")
    }

    @Test
    fun `list and info say where portals stand and lead`() {
        run("portal list")
        keep(gate())
        run("portal list")
        run("portal info")
        here = here.copy(yaw = 180f)
        run("portal info")
        run("portal info nowhere")

        admin.replies.shouldContainExactly(
            prefixed(Message.PORTAL_LIST_EMPTY),
            prefixed(Message.PORTAL_LIST_HEADER, "count" to 1),
            prefixed(
                Message.PORTAL_LIST_ENTRY,
                "portal" to "gate",
                "group" to "bedwars",
                "world" to WORLD,
                "x" to 0,
                "y" to 64,
                "z" to 10,
            ),
            prefixed(Message.PORTAL_INFO_HEADER, "portal" to "gate"),
            prefixed(Message.PORTAL_INFO_KIND, "kind" to messages.text(Message.PORTAL_KIND_NETHER), "blocks" to 9),
            prefixed(Message.PORTAL_INFO_LOCATION, "world" to WORLD, "x" to 0, "y" to 64, "z" to 10),
            prefixed(Message.PORTAL_INFO_TARGET, "group" to "bedwars", "strategy" to "unspecified"),
            prefixed(Message.PORTAL_NOT_LOOKING),
            prefixed(Message.PORTAL_NOT_FOUND, "portal" to "nowhere"),
        )
    }

    @Test
    fun `teleport puts the admin before the portal, facing it`() {
        keep(
            gate(),
            gate(id = "far", name = "far").let {
                it.toBuilder().setPlace(it.place.toBuilder().setWorld("void")).build()
            },
        )

        run("portal teleport gate")
        here = here.copy(z = 20.0)
        run("portal teleport gate")

        // On the side they are on, so they pass through nothing.
        teleports.shouldContainExactly(
            Position(WORLD, 1.5, 64.0, 8.5, 0f, 0f),
            Position(WORLD, 1.5, 64.0, 12.5, 180f, 0f),
        )
        run("portal teleport far")
        admin.replies.last() shouldBe prefixed(Message.WORLD_MISSING, "world" to "void")
    }

    @Test
    fun `a held button draws a line and keeps quiet about what is in the way, a single click says it`() {
        run("portal wand nether")
        click()
        later.now += Duration.ofMillis(200)
        click(yaw = -20f).shouldBeNull()
        later.now += Duration.ofMillis(200)
        click(yaw = 180f).shouldBeNull()

        later.now += Duration.ofSeconds(1)
        click(yaw = 180f) shouldBe Stroke.OutOfReach
        wands.place(player)?.rowsList?.single() shouldBe "####"
    }

    @Test
    fun `a left click that comes twice is answered once`() {
        run("portal wand nether")
        click()

        later.now += Duration.ofSeconds(1)
        click(yaw = 180f, rightClick = false) shouldBe Stroke.OutOfReach
        click(yaw = 180f, rightClick = false).shouldBeNull()
        wands.place(player)?.rowsList?.single() shouldBe "#"
    }
}
