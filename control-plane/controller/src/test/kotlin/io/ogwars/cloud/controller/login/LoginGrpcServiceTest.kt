package io.ogwars.cloud.controller.login

import io.ogwars.cloud.contracts.internal.v1.ResolveLoginRequest
import io.ogwars.cloud.contracts.internal.v1.ResolveLoginResponse
import io.ogwars.cloud.controller.config.AddressProperties
import io.ogwars.cloud.domain.privacy.AddressFingerprints
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.store.AddressStore
import com.google.protobuf.ByteString
import io.grpc.Status
import io.grpc.stub.StreamObserver
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.dao.DataIntegrityViolationException
import java.net.InetAddress
import java.time.Clock
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import io.ogwars.cloud.contracts.node.v1.ResolveLoginResponse as LoginResult

class LoginGrpcServiceTest {
    private val resolver = mockk<LoginResolver>()
    private val response = mockk<StreamObserver<ResolveLoginResponse>>(relaxed = true)
    private val addresses = mockk<AddressStore>(relaxed = true)
    private val key = Base64.getEncoder().encodeToString(ByteArray(32))
    private val service = service(key)

    private fun service(key: String?) =
        LoginGrpcService(resolver, LoginAddresses(addresses, AddressProperties(key), Clock.fixed(T0, ZoneOffset.UTC)))

    @ParameterizedTest
    @ValueSource(strings = ["Steve", "a", "Sixteen_Letters1", ".Steve", ".Fifteen_Letter1"])
    fun `Java names and Bedrock names behind Floodgate's dot are resolved`(name: String) {
        every { resolver.resolve(any(), name, any()) } returns LoginResult.getDefaultInstance()

        service.resolveLogin(login(name), response)

        verify { response.onNext(any()) }
        verify { response.onCompleted() }
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["", ".", "..Steve", "Ste.ve", "Ste ve", "Seventeen_Letters", ".Sixteen_Letters1", "§cSteve"],
    )
    fun `anything else is refused before it is looked up`(name: String) {
        service.resolveLogin(login(name), response)

        verify { response.onError(match { Status.fromThrowable(it).code == Status.Code.INVALID_ARGUMENT }) }
        verify(exactly = 0) { resolver.resolve(any(), any(), any()) }
    }

    @Test
    fun `a login without a player's uuid is refused`() {
        service.resolveLogin(login("Steve", player = "nobody"), response)

        verify { response.onError(match { Status.fromThrowable(it).code == Status.Code.INVALID_ARGUMENT }) }
    }

    @Test
    fun `a player's address is noted as a fingerprint, once they were resolved`() {
        every { resolver.resolve(any(), any(), any()) } returns LoginResult.getDefaultInstance()
        val player = UUID.randomUUID()

        service.resolveLogin(login("Steve", player.toString(), HOME), response)

        val expected = AddressFingerprints(ByteArray(32)).of(InetAddress.getByAddress(HOME))
        verifyOrder {
            resolver.resolve(player, any(), any())
            addresses.record(player, match { it.contentEquals(expected) }, T0)
        }
    }

    @Test
    fun `no address is noted from an older proxy, or without a key`() {
        every { resolver.resolve(any(), any(), any()) } returns LoginResult.getDefaultInstance()

        service.resolveLogin(login("Steve"), response)
        listOf(null, "").forEach { service(key = it).resolveLogin(login("Steve", address = HOME), response) }

        verify(exactly = 3) { response.onCompleted() }
        verify(exactly = 0) { addresses.record(any(), any(), any()) }
    }

    @Test
    fun `a player gets in although their address cannot be noted`() {
        every { resolver.resolve(any(), any(), any()) } returns LoginResult.getDefaultInstance()
        every { addresses.record(any(), any(), any()) } throws DataIntegrityViolationException("Erased meanwhile")

        service.resolveLogin(login("Steve", address = HOME), response)

        verify { response.onCompleted() }
    }

    @Test
    fun `an address of another length is refused`() {
        service.resolveLogin(login("Steve", address = ByteArray(5)), response)

        verify { response.onError(match { Status.fromThrowable(it).code == Status.Code.INVALID_ARGUMENT }) }
    }

    private fun login(
        name: String,
        player: String = UUID.randomUUID().toString(),
        address: ByteArray = byteArrayOf(),
    ): ResolveLoginRequest =
        ResolveLoginRequest
            .newBuilder()
            .setProxyServerId(UUID.randomUUID().toString())
            .apply {
                loginBuilder.setPlayerUuid(player).setPlayerName(name).setClientAddress(ByteString.copyFrom(address))
            }.build()

    private companion object {
        val HOME = byteArrayOf(10, 0, 0, 7)
    }
}
