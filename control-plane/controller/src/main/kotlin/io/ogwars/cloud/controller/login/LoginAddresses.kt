package io.ogwars.cloud.controller.login

import io.ogwars.cloud.controller.config.AddressProperties
import io.ogwars.cloud.domain.privacy.AddressFingerprints
import io.ogwars.cloud.domain.store.AddressStore
import org.springframework.stereotype.Component
import java.net.InetAddress
import java.time.Clock
import java.util.Base64
import java.util.UUID

/** Notes from where players join, which shows second accounts of banned ones (D-0365): a fingerprint, never the address. */
@Component
class LoginAddresses(
    private val addresses: AddressStore,
    properties: AddressProperties,
    private val clock: Clock,
) {
    private val fingerprints = properties.key?.let { AddressFingerprints(Base64.getDecoder().decode(it)) }

    fun record(
        playerUuid: UUID,
        address: InetAddress,
    ) {
        if (fingerprints != null) addresses.record(playerUuid, fingerprints.of(address), clock.instant())
    }
}
