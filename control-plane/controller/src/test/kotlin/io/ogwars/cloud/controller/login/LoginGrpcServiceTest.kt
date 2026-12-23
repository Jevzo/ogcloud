package io.ogwars.cloud.controller.login

import io.ogwars.cloud.contracts.internal.v1.ResolveLoginRequest
import io.ogwars.cloud.contracts.internal.v1.ResolveLoginResponse
import io.grpc.Status
import io.grpc.stub.StreamObserver
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.UUID
import io.ogwars.cloud.contracts.node.v1.ResolveLoginResponse as LoginResult

class LoginGrpcServiceTest {
    private val resolver = mockk<LoginResolver>()
    private val response = mockk<StreamObserver<ResolveLoginResponse>>(relaxed = true)
    private val service = LoginGrpcService(resolver)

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

    private fun login(
        name: String,
        player: String = UUID.randomUUID().toString(),
    ): ResolveLoginRequest =
        ResolveLoginRequest
            .newBuilder()
            .setProxyServerId(UUID.randomUUID().toString())
            .apply { loginBuilder.setPlayerUuid(player).setPlayerName(name) }
            .build()
}
