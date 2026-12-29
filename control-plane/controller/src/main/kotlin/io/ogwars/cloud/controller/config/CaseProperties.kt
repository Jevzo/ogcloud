package io.ogwars.cloud.controller.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** `ogcloud.controller.cases.*` */
@ConfigurationProperties("ogcloud.controller.cases")
data class CaseProperties(
    /** A moderator away from the network and the dashboard for this long gives their cases back (D-0363). */
    val holderAwayAfter: Duration = Duration.ofMinutes(15),
) {
    init {
        require(holderAwayAfter.isPositive) { "holderAwayAfter must be positive" }
    }
}
