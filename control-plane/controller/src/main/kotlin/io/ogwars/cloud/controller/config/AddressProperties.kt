package io.ogwars.cloud.controller.config

import org.springframework.boot.context.properties.ConfigurationProperties

/** `ogcloud.controller.addresses.*` */
@ConfigurationProperties("ogcloud.controller.addresses")
data class AddressProperties(
    /** 32 bytes in base64, under which the fingerprints of players' addresses are made (D-0365); none are without it. */
    val key: String? = null,
) {
    override fun toString() = "AddressProperties(key=${if (key == null) "none" else "***"})"
}
