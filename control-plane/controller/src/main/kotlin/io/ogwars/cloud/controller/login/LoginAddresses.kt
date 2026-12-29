package io.ogwars.cloud.controller.login

import io.ogwars.cloud.controller.config.AddressProperties
import io.ogwars.cloud.domain.privacy.AddressFingerprints
import io.ogwars.cloud.domain.store.AddressStore
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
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
    private val log = LoggerFactory.getLogger(javaClass)

    // Blank while Infisical has no key yet, as in the first minutes after an upgrade.
    private val fingerprints =
        properties.key?.takeIf(String::isNotBlank)?.let { AddressFingerprints(Base64.getDecoder().decode(it)) }

    /** The login is decided already, so nothing that goes wrong here may refuse it. */
    fun record(
        playerUuid: UUID,
        address: InetAddress,
    ) {
        if (fingerprints == null) return
        try {
            addresses.record(playerUuid, fingerprints.of(address), clock.instant())
        } catch (e: DataAccessException) {
            log.warn("Not noted where {} joined from", playerUuid, e)
        }
    }
}
