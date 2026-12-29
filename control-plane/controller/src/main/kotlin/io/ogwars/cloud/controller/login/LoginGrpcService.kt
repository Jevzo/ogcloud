package io.ogwars.cloud.controller.login

import io.ogwars.cloud.contracts.internal.v1.LoginServiceGrpc
import io.ogwars.cloud.contracts.internal.v1.ResolveLoginRequest
import io.ogwars.cloud.contracts.internal.v1.ResolveLoginResponse
import io.ogwars.cloud.contracts.isPlayerName
import io.grpc.Status
import io.grpc.stub.StreamObserver
import org.springframework.stereotype.Service
import java.net.InetAddress
import java.util.UUID

/** The gateway's login resolution (internal gRPC, gateway only). */
@Service
class LoginGrpcService(
    private val resolver: LoginResolver,
    private val addresses: LoginAddresses,
) : LoginServiceGrpc.LoginServiceImplBase() {
    override fun resolveLogin(
        request: ResolveLoginRequest,
        response: StreamObserver<ResolveLoginResponse>,
    ) {
        val player = request.login.playerUuid.toUuidOrNull()
        val proxy = request.proxyServerId.toUuidOrNull()
        val name = request.login.playerName
        val address = request.login.clientAddress.toByteArray()
        if (player == null || proxy == null || !isPlayerName(name) || address.size !in ADDRESS_SIZES) {
            response.onError(
                Status.INVALID_ARGUMENT
                    .withDescription("Invalid player uuid, name, address or proxy id")
                    .asRuntimeException(),
            )
            return
        }
        val result = resolver.resolve(player, name, proxy)
        // Also of a banned player, who may be back under another name.
        if (address.isNotEmpty()) addresses.record(player, InetAddress.getByAddress(address))
        response.onNext(ResolveLoginResponse.newBuilder().setResult(result).build())
        response.onCompleted()
    }

    private fun String.toUuidOrNull(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()

    private companion object {
        /** None from a proxy of 2.0.0-alpha.16 or older. */
        val ADDRESS_SIZES = setOf(0, 4, 16)
    }
}
