package io.ogwars.cloud.velocity

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.GroupType
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.node.core.command.ReportCommand
import io.ogwars.cloud.node.core.moderation.ChatWatch
import io.ogwars.cloud.node.core.permission.Decision
import io.ogwars.cloud.node.core.routing.Route
import io.ogwars.cloud.node.core.runtime.LoginDecision
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.runtime.ProxyRuntime
import io.ogwars.cloud.node.core.state.Backend
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.HiddenLogin
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toPlain
import com.velocitypowered.api.event.ResultedEvent
import com.velocitypowered.api.event.command.CommandExecuteEvent
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.connection.LoginEvent
import com.velocitypowered.api.event.connection.PostLoginEvent
import com.velocitypowered.api.event.permission.PermissionsSetupEvent
import com.velocitypowered.api.event.player.KickedFromServerEvent
import com.velocitypowered.api.event.player.PlayerChatEvent
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent
import com.velocitypowered.api.event.player.ServerConnectedEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.network.ProtocolVersion
import com.velocitypowered.api.permission.PermissionFunction
import com.velocitypowered.api.permission.PermissionProvider
import com.velocitypowered.api.permission.Tristate
import com.velocitypowered.api.proxy.ConnectionRequestBuilder
import com.velocitypowered.api.proxy.ConsoleCommandSource
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.proxy.server.ServerInfo
import com.velocitypowered.api.util.GameProfile
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture

class VelocityAdapterTest {
    private val steve = UUID.randomUUID()
    private val home = InetSocketAddress("10.0.0.7", 25565)
    private val backend =
        Backend(
            "0192d2c1-1a2b-7c3d-8e4f-123456789abc",
            "staff-lobby-789abc",
            "staff-lobby",
            "10.0.0.7",
            25565,
            50,
            47,
            false,
        )

    @Test
    fun `players report their backend by its id, whatever dashes the group has (v1 bug 2)`() {
        val connection =
            mockk<ServerConnection> {
                every { serverInfo } returns
                    ServerInfo(backend.id, InetSocketAddress(0))
            }
        val player = player(currentServer = connection)
        val proxy = mockk<ProxyServer> { every { allPlayers } returns listOf(player) }

        VelocityPlatform(proxy, via = null).onlinePlayers() shouldContainExactly
            listOf(OnlinePlayer(steve, "Steve", backend.id))
    }

    @Test
    fun `a backend at a new address replaces its registration`() {
        val old =
            mockk<RegisteredServer> {
                every { serverInfo } returns
                    ServerInfo(backend.id, InetSocketAddress("10.0.0.1", 25565))
            }
        val proxy =
            mockk<ProxyServer>(relaxed = true) {
                every { getServer(backend.id) } returns Optional.of(old)
            }

        VelocityPlatform(proxy, via = null).registered(backend)

        verifyOrder {
            proxy.unregisterServer(ServerInfo(backend.id, InetSocketAddress("10.0.0.1", 25565)))
            proxy.registerServer(ServerInfo(backend.id, InetSocketAddress("10.0.0.7", 25565)))
        }
    }

    @Test
    fun `ViaVersion keeps a stopping backend's protocol for players still connecting to it`() {
        val via = mockk<ViaProtocols>(relaxed = true)
        val proxy =
            mockk<ProxyServer>(relaxed = true) {
                every { getServer(backend.id) } returns Optional.empty()
            }
        val platform = VelocityPlatform(proxy, via)

        platform.registered(backend)
        platform.unregistered(backend)

        verify { via.register(backend.id, backend.protocol) }
        confirmVerified(via)
    }

    @Test
    fun `players are sent to registered backends`() {
        val request = mockk<ConnectionRequestBuilder>(relaxed = true)
        val registered = mockk<RegisteredServer>()
        val player =
            player(currentServer = null).also {
                every { it.createConnectionRequest(registered) } returns
                    request
            }
        val proxy =
            mockk<ProxyServer> {
                every { getPlayer(steve) } returns Optional.of(player)
                every { getServer(backend.id) } returns Optional.of(registered)
            }

        VelocityPlatform(proxy, via = null).connect(steve, backend)

        verify { request.connectWithIndication() }
    }

    @Test
    fun `the hub command moves the player who types it, and the console is told it cannot`() {
        val runtime = mockk<ProxyRuntime>(relaxed = true)
        val command = HubCommand(runtime, Messages.load())
        val console = mockk<ConsoleCommandSource>(relaxed = true)

        command.execute(mockk { every { source() } returns player(currentServer = null) })
        command.execute(mockk { every { source() } returns console })

        verify(exactly = 1) { runtime.toDefaultGroup(steve) }
        verify {
            console.sendMessage(
                match<Component> {
                    plain(it) ==
                        words(Message.PLAYERS_ONLY)
                },
            )
        }
    }

    @Test
    fun `report is OgCloud's while it has reasons, and else the server's`() {
        val reports = mockk<ReportCommand>(relaxed = true)
        val command = ReportSlashCommand(reports)
        every { reports.isOffered } returnsMany listOf(true, false)

        List(2) { command.hasPermission(mockk()) } shouldContainExactly listOf(true, false)
        command.execute(
            mockk {
                every { source() } returns player(currentServer = null)
                every { arguments() } returns arrayOf("Steve", "Cheating")
            },
        )

        verify { reports.execute(match { it.player == steve }, listOf("Steve", "Cheating")) }
    }

    @Test
    fun `a line's parts run their command when clicked, or only fill it in`() {
        val actions =
            listOf(
                ChatAction(RichText.plain(" [Take]"), "/ogcloud reports take 12"),
                ChatAction(RichText.plain(" [Close]"), "/ogcloud reports close 12 ", runs = false),
            )

        val line = RichText.plain("Case #12").toComponent(actions)

        plain(line) shouldBe "Case #12 [Take] [Close]"
        line.children().mapNotNull { it.clickEvent() } shouldContainExactly
            listOf(
                ClickEvent.runCommand("/ogcloud reports take 12"),
                ClickEvent.suggestCommand("/ogcloud reports close 12 "),
            )
    }

    @Test
    fun `what players write is read as it goes on to their server, unless another plugin held it back`() {
        val watch = mockk<ChatWatch>(relaxed = true)
        val listeners = VelocityListeners(mockk(), mockk { every { chat } returns watch })
        val player = player(currentServer = null)
        val written = OnlinePlayer(steve, "Steve", null)

        // Deprecated since signed chat, though plugins still do it.
        @Suppress("DEPRECATION")
        fun chat(result: PlayerChatEvent.ChatResult) =
            listeners.onChat(PlayerChatEvent(player, "Hi").apply { this.result = result })

        fun command(result: CommandExecuteEvent.CommandResult) =
            listeners.afterCommand(CommandExecuteEvent(player, "msg Alex hi").apply { this.result = result })
        chat(PlayerChatEvent.ChatResult.denied())
        chat(PlayerChatEvent.ChatResult.allowed())
        chat(PlayerChatEvent.ChatResult.message("Hello"))
        command(CommandExecuteEvent.CommandResult.denied())
        command(CommandExecuteEvent.CommandResult.allowed())
        command(CommandExecuteEvent.CommandResult.forwardToServer())
        command(CommandExecuteEvent.CommandResult.command("tell Alex hi"))

        verify(exactly = 2) { watch.said(any(), any()) }
        verify { watch.said(written, "Hi") }
        verify { watch.said(written, "Hello") }
        verify(exactly = 2) { watch.ran(written, "msg Alex hi") }
        verify(exactly = 1) { watch.ran(written, "tell Alex hi") }
    }

    @Test
    fun `OgCloud decides permissions while its system is on, the previous provider otherwise`() {
        val runtime = mockk<ProxyRuntime>()
        every { runtime.network.settings.permissionSystemEnabled } returns true
        every { runtime.permissions.decide(steve, "allowed", true) } returns Decision.ALLOW
        every { runtime.permissions.decide(steve, "unset", true) } returns Decision.DEFAULT
        val player = player(currentServer = null)
        val previous = PermissionProvider { PermissionFunction { Tristate.UNDEFINED } }
        val event = PermissionsSetupEvent(player, previous)

        VelocityListeners(mockk(), runtime).onPermissionsSetup(event)
        val permissions = event.provider.createFunction(player)

        permissions.getPermissionValue("allowed") shouldBe Tristate.TRUE
        permissions.getPermissionValue("unset") shouldBe Tristate.UNDEFINED
    }

    @Test
    fun `a player counts as gone once the connection that holds their session ends`() {
        val runtime = mockk<ProxyRuntime>(relaxed = true)
        every { runtime.login(steve, any(), any(), any()) } returns
            CompletableFuture.completedFuture(LoginDecision.Allowed)
        var online: Player? = null
        val proxy = mockk<ProxyServer> { every { getPlayer(steve) } answers { Optional.ofNullable(online) } }
        val listeners = VelocityListeners(proxy, runtime)

        fun ended(player: Player) =
            listeners.onDisconnect(DisconnectEvent(player, DisconnectEvent.LoginStatus.PRE_SERVER_JOIN))
        val (first, second, third) = List(3) { player(currentServer = null) }

        listeners.onLogin(LoginEvent(first, ""))
        online = first
        // A login refused while the player is still here leaves them their session.
        listeners.onLogin(LoginEvent(second, ""))
        ended(second)
        // Velocity replaces the older connection with the newer one, and tells of its end afterwards.
        listeners.onLogin(LoginEvent(third, ""))
        online = third
        ended(first)
        verify(exactly = 0) { runtime.left(steve) }

        online = null
        ended(third)
        verify(exactly = 1) { runtime.left(steve) }
    }

    // Velocity tells of it twice: when the connection ends, and again once the login is through.
    @Test
    fun `a player who quits while their login is checked leaves nothing behind`() {
        val runtime = mockk<ProxyRuntime>(relaxed = true)
        val verdict = CompletableFuture<LoginDecision>()
        every { runtime.login(steve, any(), any(), any()) } returns verdict
        val proxy = mockk<ProxyServer> { every { getPlayer(steve) } returns Optional.empty() }
        val listeners = VelocityListeners(proxy, runtime)
        val player = player(currentServer = null)

        listeners.onLogin(LoginEvent(player, ""))
        listeners.onDisconnect(DisconnectEvent(player, DisconnectEvent.LoginStatus.CANCELLED_BY_USER))
        verdict.complete(LoginDecision.Allowed)
        listeners.onDisconnect(
            DisconnectEvent(player, DisconnectEvent.LoginStatus.CANCELLED_BY_USER_BEFORE_COMPLETE),
        )

        verify(exactly = 2) { runtime.left(steve) }
    }

    @Test
    fun `no way into a group in maintenance goes past the bypass (D-0325)`() {
        val runtime = mockk<ProxyRuntime> { every { messages } returns Messages.load() }
        every { runtime.mayEnter(steve, "closed") } returns false
        every { runtime.mayEnter(steve, "open") } returns true
        val listeners = VelocityListeners(mockk(), runtime)
        val playing = player(currentServer = mockk { every { server } returns registered("lobby") })
        val joining = player(currentServer = null)

        fun entered(
            player: Player,
            server: String,
        ) = ServerPreConnectEvent(player, registered(server)).also(listeners::onServerPreConnect).result.isAllowed

        entered(playing, "open") shouldBe true
        entered(playing, "closed") shouldBe false
        entered(joining, "closed") shouldBe false

        verify { playing.sendMessage(match<Component> { plain(it) == words(Message.SWITCH_GROUP_MAINTENANCE) }) }
        verify(exactly = 0) { playing.disconnect(any()) }
        verify { joining.disconnect(match { plain(it) == words(Message.KICK_GROUP_MAINTENANCE) }) }
    }

    @Test
    fun `a server reads in the login whether the player hides, and the next one nothing older`() {
        val skin = GameProfile.Property("textures", "abc", "sig")
        val player = player(currentServer = null)
        var properties = listOf(skin)
        every { player.gameProfileProperties } answers { properties }
        every { player.setGameProfileProperties(any()) } answers { properties = firstArg() }
        val runtime = mockk<ProxyRuntime>()
        val listeners = VelocityListeners(mockk(), runtime)

        fun forwarded(hidden: HiddenLogin?): List<GameProfile.Property> {
            every { runtime.hiddenLogin(steve, "bedwars") } returns hidden
            listeners.afterPreConnect(ServerPreConnectEvent(player, registered("bedwars")))
            return properties
        }

        val target = UUID.randomUUID()
        forwarded(HiddenLogin(7, target)).drop(1).associate { it.name to it.value } shouldBe
            HiddenLogin(7, target).toProperties()
        forwarded(HiddenLogin(7)).map { it.value } shouldContainExactly listOf("abc", "7")
        forwarded(null) shouldContainExactly listOf(skin)
        forwarded(null)
        verify(exactly = 3) { player.setGameProfileProperties(any()) }
    }

    @Test
    fun `a joined player goes to the server the network picked, or reads why there is none`() {
        val runtime = mockk<ProxyRuntime>(relaxed = true) { every { messages } returns Messages.load() }
        val lobby = registered(backend.id)
        val proxy = mockk<ProxyServer> { every { getServer(backend.id) } returns Optional.of(lobby) }
        val listeners = VelocityListeners(proxy, runtime)

        fun chosen(
            route: Route,
            player: Player,
        ): RegisteredServer? {
            every { runtime.initialServer(steve) } returns route
            val event = PlayerChooseInitialServerEvent(player, null)
            listeners.onChooseInitialServer(event)
            return event.initialServer.orElse(null)
        }

        val welcome = player(currentServer = null)
        listeners.onPostLogin(PostLoginEvent(welcome))
        verify { runtime.joined(steve, "Steve") }
        chosen(Route.To(backend), welcome) shouldBe lobby
        verify(exactly = 0) { welcome.disconnect(any()) }

        fun told(
            route: Route,
            message: Message,
        ) {
            val player = player(currentServer = null)
            chosen(route, player) shouldBe null
            verify { player.disconnect(match { plain(it) == words(message) }) }
        }
        told(Route.Kick(Message.KICK_GROUP_MAINTENANCE), Message.KICK_GROUP_MAINTENANCE)
        told(Route.NoRoom, Message.KICK_NO_SERVERS)
    }

    @Test
    fun `a switch is reported with the server left, if any, and the one reached`() {
        val runtime = mockk<ProxyRuntime>(relaxed = true)
        val listeners = VelocityListeners(mockk(), runtime)
        val player = player(currentServer = null)

        listeners.onServerConnected(ServerConnectedEvent(player, registered("lobby"), null))
        listeners.onServerConnected(ServerConnectedEvent(player, registered("bedwars"), registered("lobby")))

        verifyOrder {
            runtime.switched(steve, null, "lobby")
            runtime.switched(steve, "lobby", "bedwars")
        }
    }

    @Test
    fun `the tablist counts the whole network's players, as its maximum does`() {
        val player = player(currentServer = null)
        val runtime = mockk<ProxyRuntime>(relaxed = true)
        every { runtime.networkPlayers } returns 1_000
        every { runtime.displayName } returns "proxy-1"
        every { runtime.texts } returns StoredTexts()
        every { runtime.permissions.rank(steve) } returns null
        every { runtime.network.settings } returns
            NetworkSettingsUpdated
                .newBuilder()
                .setTablistEnabled(true)
                .setTablistHeader("{proxy} {onlinePlayers}/{maxPlayers}")
                .setMaxPlayers(2_000)
                .build()
        val proxy = mockk<ProxyServer> { every { allPlayers } returns listOf(player) }

        TablistUpdater(proxy, runtime).refresh()

        verify { player.sendPlayerListHeaderAndFooter(match { plain(it) == "proxy-1 1000/2000" }, any()) }
    }

    @Test
    fun `a denied login is refused with the controller's text, and one refused already is left alone`() {
        val runtime = mockk<ProxyRuntime>()
        val bypass = slot<() -> Boolean>()
        every { runtime.login(steve, "Steve", home.address, capture(bypass)) } returns
            CompletableFuture.completedFuture(LoginDecision.Denied(RichText.parseValid("<red>Maintenance")))
        val listeners = VelocityListeners(mockk(), runtime)
        val player = player(currentServer = null)
        val event = LoginEvent(player, "")

        listeners.onLogin(event)
        every { player.hasPermission(PermissionNodes.MAINTENANCE_BYPASS) } returns true

        event.result.isAllowed shouldBe false
        event.result.reasonComponent.map { plain(it) } shouldBe Optional.of("Maintenance")
        bypass.captured() shouldBe true
        val refused =
            LoginEvent(
                player,
                "",
            ).apply { result = ResultedEvent.ComponentResult.denied(Component.text("x")) }
        listeners.onLogin(refused) shouldBe null
        verify(exactly = 1) { runtime.login(any(), any(), any(), any()) }
    }

    @Test
    fun `a player whose server goes down goes on to another one, and one on another server stays there`() {
        val runtime = mockk<ProxyRuntime> { every { messages } returns Messages.load() }
        every { runtime.isMoving(steve) } returns false
        val down = registered(backend.id)
        val other = registered("other")
        val proxy = mockk<ProxyServer> { every { getServer("other") } returns Optional.of(other) }
        val listeners = VelocityListeners(proxy, runtime)
        // A server that breaks off, as 1.8 ones do when they stop, gives no reason, or Velocity fills in its own.
        // One that closes says so: Fabric and NeoForge with vanilla's reason, Bukkit's servers in plain text.
        val reasons =
            listOf(
                null,
                Component.translatable("velocity.error.internal-server-connection-error"),
                Component.translatable("multiplayer.disconnect.server_shutdown"),
                Component.text("Server closed"),
            )
        val joining = player(currentServer = null)
        // Velocity still names the server that went down as the player's current one.
        val playing = player(currentServer = mockk())

        fun kicked(
            player: Player,
            reason: Component?,
            duringSwitch: Boolean = false,
        ) = KickedFromServerEvent(
            player,
            down,
            reason,
            Component.text("Velocity's"),
            duringSwitch,
            KickedFromServerEvent.DisconnectPlayer.create(Component.text("Velocity's")),
        ).also(listeners::onKickedFromServer)

        every { runtime.failed(steve, backend.id) } returns Route.To(backend.copy(id = "other"))
        val joinersSentOn = reasons.map { kicked(joining, it) }
        val playersSentOn = reasons.map { kicked(playing, it) }
        val stayed = reasons.map { kicked(playing, it, duringSwitch = true) }
        val banned = listOf(joining, playing).map { kicked(it, Component.text("banned")) }
        every { runtime.failed(steve, backend.id) } returns Route.Kick(Message.KICK_GROUP_MAINTENANCE)
        val inMaintenance = listOf(joining, playing).map { kicked(it, null) }
        every { runtime.failed(steve, backend.id) } returns Route.NoRoom
        val joinersStranded = reasons.map { kicked(joining, it) }
        val playersStranded = reasons.map { kicked(playing, it) }

        fun redirect(event: KickedFromServerEvent) =
            event.result.shouldBeInstanceOf<KickedFromServerEvent.RedirectPlayer>().also { it.server shouldBe other }

        fun disconnect(event: KickedFromServerEvent) =
            plain(event.result.shouldBeInstanceOf<KickedFromServerEvent.DisconnectPlayer>().reasonComponent)

        val serverDown = words(Message.KICK_SERVER_DOWN)
        // Without a message of its own Velocity tells a rescued player that it could not connect them.
        joinersSentOn.forEach { redirect(it).messageComponent shouldBe Component.empty() }
        playersSentOn.forEach { plain(redirect(it).messageComponent!!) shouldBe serverDown }
        stayed.forEach {
            plain((it.result as KickedFromServerEvent.Notify).messageComponent) shouldBe
                words(Message.SWITCH_SERVER_DOWN)
        }
        inMaintenance.forEach { disconnect(it) shouldBe words(Message.KICK_GROUP_MAINTENANCE) }
        banned.forEach { disconnect(it) shouldBe "Velocity's" }
        joinersStranded.forEach { disconnect(it) shouldBe words(Message.KICK_NO_SERVERS) }
        playersStranded.forEach { disconnect(it) shouldBe serverDown }
    }

    // Paper checks its limit only at the end of a switch, when the player can no longer go back (D-0142).
    @Test
    fun `a player whom a backend turns away mid-switch stays on the network (D-0325)`() {
        val runtime = mockk<ProxyRuntime> { every { messages } returns Messages.load() }
        every { runtime.isMoving(steve) } returns false
        every { runtime.directory[backend.id] } returns backend
        val full = registered(backend.id)
        val other = registered("other")
        val proxy = mockk<ProxyServer> { every { getServer("other") } returns Optional.of(other) }
        val listeners = VelocityListeners(proxy, runtime)
        // Mid-switch the player has no server, so Velocity counts the refusal as a kick from the current one.
        val switching = player(currentServer = null)
        val serverFull = Component.translatable("multiplayer.disconnect.server_full")
        // PandaSpigot 1.8 refuses in plain text; OgCloud's plugin there with the catalog's legacy text.
        val legacyFull = Component.text("The server is full!")
        val ogcloudFull = Component.text("§cThis server is full.")
        val banned = Component.text("banned")

        fun turnedAway(reason: Component) =
            KickedFromServerEvent(
                switching,
                full,
                reason,
                reason,
                false,
                KickedFromServerEvent.DisconnectPlayer.create(reason),
            ).also(listeners::onKickedFromServer)
        every { runtime.refused(steve, backend.id) } returns Route.To(backend.copy(id = "other"))
        val redirected = turnedAway(serverFull)
        val legacyRedirected = turnedAway(legacyFull)
        val ogcloudRedirected = turnedAway(ogcloudFull)
        val bannedThere = turnedAway(banned)
        every { runtime.refused(steve, backend.id) } returns Route.To(backend.copy(id = "other", groupId = "lobby"))
        val toLobby = turnedAway(serverFull)
        every { runtime.refused(steve, backend.id) } returns Route.NoRoom
        val stranded = turnedAway(serverFull)
        // One who had played on a server before was only moving.
        every { runtime.isMoving(steve) } returns true
        every { runtime.failed(steve, backend.id) } returns Route.To(backend.copy(id = "other"))
        val sentBack = turnedAway(banned)
        every { runtime.failed(steve, backend.id) } returns Route.NoRoom
        val nowhereToGo = turnedAway(banned)

        fun redirect(event: KickedFromServerEvent) =
            event.result.shouldBeInstanceOf<KickedFromServerEvent.RedirectPlayer>().also { it.server shouldBe other }

        listOf(redirected, legacyRedirected, ogcloudRedirected).forEach {
            redirect(it).messageComponent shouldBe Component.empty()
        }
        plain(redirect(toLobby).messageComponent!!) shouldBe words(Message.KICK_SERVER_FULL)
        redirect(sentBack).messageComponent shouldBe banned
        (nowhereToGo.result as KickedFromServerEvent.DisconnectPlayer).reasonComponent shouldBe banned
        (bannedThere.result as KickedFromServerEvent.DisconnectPlayer).reasonComponent shouldBe banned
        plain((stranded.result as KickedFromServerEvent.DisconnectPlayer).reasonComponent) shouldBe
            words(Message.KICK_NO_SERVERS)
        verify(exactly = 5) { runtime.refused(steve, backend.id) }
    }

    @Test
    fun `only the backends' commands pass through the proxy (v1 bug 4)`() {
        VelocityListeners.isBackendCommand("ogcloud npc list") shouldBe true
        VelocityListeners.isBackendCommand("OC npc") shouldBe true
        VelocityListeners.isBackendCommand("ogcloud portal wand nether") shouldBe true
        VelocityListeners.isBackendCommand("ogcloud server list") shouldBe false
        VelocityListeners.isBackendCommand("ogcloud npcs") shouldBe false
    }

    @Test
    fun `a bare command completes from an empty word`() {
        OgCloudCommand.words(emptyArray()) shouldContainExactly listOf("")
        OgCloudCommand.words(arrayOf("group", "")) shouldContainExactly listOf("group", "")
    }

    private fun player(currentServer: ServerConnection?) =
        mockk<Player>(relaxed = true) {
            every { uniqueId } returns steve
            every { username } returns "Steve"
            every { remoteAddress } returns home
            every { protocolVersion } returns ProtocolVersion.MINECRAFT_1_8
            every { this@mockk.currentServer } returns Optional.ofNullable(currentServer)
        }

    private fun registered(name: String) =
        mockk<RegisteredServer> { every { serverInfo } returns ServerInfo(name, InetSocketAddress(0)) }

    private fun words(message: Message) = Messages.load().text(message).toPlain()

    private fun plain(text: Component) = PlainTextComponentSerializer.plainText().serialize(text)
}
